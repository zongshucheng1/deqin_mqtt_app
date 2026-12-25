import test from "node:test";
import assert from "node:assert/strict";
import { effectScope, nextTick, ref, shallowRef } from "vue";
import { useUpstreamScan } from "../src/composables/upstream-scan";
import type { Warehouse } from "../src/domain/types";

const code = "RAW_WOOD|factory_id=900201|record_id=907411";
const recordNo = "RW-QA-907411";
function deferred<T>() {
  let resolve!: (value: T) => void, reject!: (reason: Error) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
async function flush() {
  await Promise.resolve();
  await nextTick();
}
function fixture() {
  const ready = ref(true),
    scope = ref("tenant:operator:900201");
  const warehouse = ref<Warehouse>("PEELING"),
    device = ref("908012");
  const draft = shallowRef({ upstream: "" });
  const request = deferred<{ recordNo: string }>();
  const calls: unknown[][] = [];
  const lifecycle = effectScope();
  const scanner = lifecycle.run(() =>
    useUpstreamScan(
      () =>
        ready.value
          ? { scope: scope.value, warehouse: warehouse.value, deviceId: device.value, draft: draft.value }
          : undefined,
      (wh, id, qr) => {
        calls.push([wh, id, qr]);
        return request.promise;
      },
      (value) => {
        draft.value.upstream = value;
      },
    ),
  )!;
  return { ready, scope, warehouse, device, draft, request, calls, lifecycle, scanner };
}

test("相机解码早于权限恢复，同一表单恢复后只查询一次并写入业务单号", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  const attempt = f.scanner.begin()!;
  assert.equal(f.scanner.begin(), undefined);
  f.ready.value = false;
  attempt.decoded(code);
  await flush();
  assert.deepEqual(f.calls, []);
  f.ready.value = true;
  await flush();
  assert.deepEqual(f.calls, [["PEELING", "908012", code]]);
  f.request.resolve({ recordNo });
  await flush();
  assert.equal(f.draft.value.upstream, recordNo);
  assert.equal(f.scanner.busy.value, false);
});
test("权限先恢复再收到解码结果，也会把来源写入同一草稿", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  const attempt = f.scanner.begin()!;
  f.ready.value = false;
  await flush();
  f.ready.value = true;
  await flush();
  attempt.decoded(code);
  await flush();
  f.request.resolve({ recordNo });
  await flush();
  assert.equal(f.draft.value.upstream, recordNo);
});
test("已发出的上游请求先返回，工厂权限刷新完成前字段保持原值", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  f.draft.value.upstream = "原单号";
  f.scanner.begin()!.decoded(code);
  await flush();
  assert.equal(f.calls.length, 1);
  f.ready.value = false;
  f.request.resolve({ recordNo });
  await flush();
  assert.equal(f.draft.value.upstream, "原单号");
  assert.equal(f.scanner.busy.value, true);
  f.ready.value = true;
  await flush();
  assert.equal(f.draft.value.upstream, recordNo);
});
for (const phase of ["查询前", "查询后"] as const) {
  const changes = {
    切厂: (f: ReturnType<typeof fixture>) => {
      f.scope.value = "tenant:operator:900202";
    },
    切设备: (f: ReturnType<typeof fixture>) => {
      f.device.value = "908013";
    },
    切工序: (f: ReturnType<typeof fixture>) => {
      f.warehouse.value = "DRYING";
    },
    更换草稿: (f: ReturnType<typeof fixture>) => {
      f.draft.value = { upstream: "" };
    },
  };
  for (const [name, change] of Object.entries(changes)) {
    test(`${phase}${name}时旧结果不进入原草稿或新草稿`, async (t) => {
      const f = fixture();
      t.after(() => f.lifecycle.stop());
      const original = f.draft.value;
      const attempt = f.scanner.begin()!;
      if (phase === "查询前") f.ready.value = false;
      attempt.decoded(code);
      await flush();
      assert.equal(f.calls.length, phase === "查询前" ? 0 : 1);
      change(f);
      f.ready.value = true;
      f.request.resolve({ recordNo });
      await flush();
      assert.equal(original.upstream, "");
      assert.equal(f.draft.value.upstream, "");
      assert.equal(f.scanner.busy.value, false);
      assert.equal(f.calls.length, phase === "查询前" ? 0 : 1);
    });
  }
}
test("页面卸载时忽略在途 HTTP 结果并清空待回填工作", async () => {
  const f = fixture();
  f.scanner.begin()!.decoded(code);
  await flush();
  assert.equal(f.calls.length, 1);
  f.lifecycle.stop();
  f.request.resolve({ recordNo });
  await flush();
  assert.equal(f.scanner.busy.value, false);
  assert.equal(f.draft.value.upstream, "");
});
test("相机取消和新一轮扫描互不干扰", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  const first = f.scanner.begin()!;
  first.fail("");
  assert.equal(f.scanner.error.value, "");
  assert.equal(f.scanner.busy.value, false);
  const second = f.scanner.begin()!;
  first.decoded(code);
  await flush();
  assert.equal(f.calls.length, 0);
  second.decoded(code);
  await flush();
  f.request.resolve({ recordNo });
  await flush();
  assert.deepEqual(f.calls, [["PEELING", "908012", code]]);
  assert.equal(f.draft.value.upstream, recordNo);
});
test("空码和上游业务拒绝均保留原单号并结束等待", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  f.draft.value.upstream = "原单号";
  f.scanner.begin()!.decoded("");
  assert.match(f.scanner.error.value, /二维码内容为空/);
  assert.equal(f.calls.length, 0);
  assert.equal(f.scanner.busy.value, false);
  f.scanner.begin()!.decoded(code);
  await flush();
  f.request.reject(new Error("批次未分配至当前设备"));
  await flush();
  assert.equal(f.scanner.error.value, "批次未分配至当前设备");
  assert.equal(f.draft.value.upstream, "原单号");
  assert.equal(f.scanner.busy.value, false);
});

test("页面在相机返回前卸载，迟到的解码无法启动查询", async () => {
  const f = fixture();
  const attempt = f.scanner.begin()!;
  f.lifecycle.stop();
  attempt.decoded(code);
  await flush();
  assert.deepEqual(f.calls, []);
  assert.equal(f.draft.value.upstream, "");
});
test("设备选项取消本次已发请求，响应不能覆盖本轮之后录入的单号", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  f.scanner.begin()!.decoded(code);
  await flush();
  assert.equal(f.calls.length, 1);
  f.scanner.cancel();
  f.draft.value.upstream = "用户新填单号";
  f.request.resolve({ recordNo });
  await flush();
  assert.equal(f.draft.value.upstream, "用户新填单号");
});
test("权限未就绪或设备未选择时，按钮请求不能开始扫码", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  f.ready.value = false;
  assert.equal(f.scanner.begin(), undefined);
  f.ready.value = true;
  f.device.value = "";
  assert.equal(f.scanner.begin(), undefined);
  assert.deepEqual(f.calls, []);
});

test("相机在外期间切换工厂再切回，旧回调也不能恢复作废的扫描", async (t) => {
  const f = fixture();
  t.after(() => f.lifecycle.stop());
  const attempt = f.scanner.begin()!;
  const first = f.scope.value;
  f.scope.value = "tenant:operator:900202";
  await flush();
  f.scope.value = first;
  await flush();
  attempt.decoded(code);
  await flush();
  assert.deepEqual(f.calls, []);
  assert.equal(f.draft.value.upstream, "");
  assert.equal(f.scanner.busy.value, false);
});
