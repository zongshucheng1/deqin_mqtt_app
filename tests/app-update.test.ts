import { test, afterEach } from "node:test";
import assert from "node:assert/strict";
import { setImmediate } from "node:timers/promises";
import {
  parseDecision, compatibleManifest, nextPolicy, validInstallWindow, type RunningApp,
  type Offer, type PackageManifest, type UpdateEvent,
} from "../src/domain/app-update";
import { UpdateController, startingUpdate, update, type UpdatePorts } from "../src/services/app-update";
import {
  activeWrites, allowNavigation, assertAllowedWrite, canContinue, finishWrite, installationLocked, mandatoryUpdate,
  registerWork, requireUpdate, dropWorkAllowance, type WorkInProgress,
} from "../src/services/update-gate";

const installed: RunningApp = {
  appId: "__UNI__4275A0F", installId: "a".repeat(64), packageName: "com.deqin.inout",
  apkCode: 1, resourceCode: 1, runtimeTag: "runtime-1", nativeFingerprint: "b".repeat(64),
};
const none = { action: "NONE", mandatory: false, minRequiredBuild: 0, revision: 4 };
function offer(action: "WGT" | "APK" = "WGT", changes: Partial<PackageManifest> = {}): Offer {
  const { appId, packageName, runtimeTag, nativeFingerprint } = installed;
  const manifest: PackageManifest = {
    appId, packageName, runtimeTag, nativeFingerprint, packageType: action,
    apkCode: action === "WGT" ? 1 : 2, resourceCode: 2, minApkCode: 1,
    maxApkCode: action === "WGT" ? 1 : 2147483647, versionName: "1.1", buildNo: 2,
    sha256: "c".repeat(64), bytes: 1024, sourceRef: "d".repeat(64), ...changes,
  };
  return {
    ...none, revision: 3, action, releaseId: "9007199254740997", targetBuild: 2, versionName: "1.1",
    url: "https://assets.invalid/update?temporary=do-not-store", manifest: JSON.stringify(manifest),
    signature: "mock-signature",
  };
}
const controllers: UpdateController[] = [];
const cleanups: (() => void)[] = [];
afterEach(() => {
  controllers.splice(0).forEach(c => c.hide());
  cleanups.splice(0).forEach(cleanup => cleanup());
  installationLocked.value = false;
  requireUpdate(false);
  activeWrites.value = 0;
});
function fixture(target = offer()) {
  let saved: ReturnType<UpdatePorts["read"]>;
  const calls: string[] = [], reports: UpdateEvent[] = [];
  const state = {
    scope: "test-scope", routes: ["pages/mine/index"], app: installed,
    target: target as Offer | typeof none, confirm: target as Offer | typeof none, permission: true,
  };
  const ports: UpdatePorts = {
    info: async () => state.app,
    read: () => structuredClone(saved),
    save: value => { saved = structuredClone(value); },
    scope: () => state.scope, routes: () => state.routes,
    ticket: async () => "fake-ticket",
    async post(op, payload) {
      calls.push(op);
      assert.equal((payload as any).installId, installed.installId);
      if (op === "report") reports.push(payload as UpdateEvent);
      if (op === "check" || op === "confirm") {
        assert.equal((payload as any).trialTicket, "fake-ticket");
        return op === "check" ? state.target : state.confirm;
      }
    },
    verify: async () => { calls.push("verify"); },
    stage: async (_, fetch) => {
      calls.push(fetch ? "download" : "verify-file");
      return { file: "file:///mock", canInstall: state.permission };
    },
    install: async () => { calls.push("install-wgt"); },
    launch: action => { calls.push(action); return action === "install" ? "STARTED" : "SETTINGS"; },
    restart: () => { calls.push("restart"); },
    confirm: async () => true,
  };
  async function start() {
    const controller = new UpdateController(ports);
    controllers.push(controller);
    await controller.start();
    await setImmediate();
    return controller;
  }
  return { ports, state, calls, reports, start };
}

test("版本与签名清单绑定当前应用、运行环境和原生范围，旧版本和不安全 URL 被拒绝", () => {
  assert.equal(compatibleManifest(offer(), installed).buildNo, 2);
  for (const patch of [
    { appId: "other" }, { packageName: "com.deqin.inout.dev" }, { runtimeTag: "other" },
    { nativeFingerprint: "e".repeat(64) }, { minApkCode: 2 }, { maxApkCode: 4 },
    { buildNo: 3 }, { resourceCode: 1 }, { sha256: "bad" }, { sourceRef: "bad" }, { bytes: 210 * 1024 * 1024 },
  ]) assert.throws(() => compatibleManifest(offer("WGT", patch), installed));
  assert.throws(() => compatibleManifest(offer(), { ...installed, resourceCode: 2 }));
  assert.throws(() => compatibleManifest(offer("APK"), { ...installed, apkCode: 126, resourceCode: 126 }));
  assert.throws(() => parseDecision({ ...offer(), url: "http://files.invalid/a" }));
  assert.throws(() => parseDecision({ ...offer(), url: "https://user@files.invalid/a" }));
  assert.throws(() => parseDecision({ ...none, revision: "4" }));
});
test("前台主动检查只下载，回到前台不安装；下一次完整启动确认同一版本后只重启一次", async () => {
  const f = fixture();
  const first = await f.start();
  assert.ok(f.ports.read()?.pending);
  assert.equal(JSON.stringify(f.ports.read()).includes("do-not-store"), false);
  first.hide(); first.show();
  await setImmediate();
  assert.equal(f.calls.filter(c => c === "download").length, 1);
  assert.ok(!f.calls.includes("install-wgt"));
  first.hide();
  f.state.routes = ["pages/login/index"];
  const second = await f.start();
  assert.deepEqual(f.calls.filter(c => ["confirm","verify-file","install-wgt","restart"].includes(c)),
    ["confirm","verify-file","install-wgt","restart"]);
  assert.equal(f.reports.some(e => e.stage === "APPLIED"), false);
  second.hide();
  installationLocked.value = false;
  f.state.app = { ...installed, resourceCode: 2 };
  f.state.target = none;
  await f.start();
  assert.equal(f.reports.filter(e => e.stage === "APPLIED").length, 1);
  assert.equal(f.calls.filter(c => c === "restart").length, 1);
});
test("前台多次恢复联网仅合并检查，退到后台停止检查，回到前台再次检查", async () => {
  const f = fixture();
  let unlock!: () => void, checks = 0;
  const post = f.ports.post;
  f.ports.post = async (op, body) => {
    if (op === "check" && ++checks === 1) await new Promise<void>(resolve => { unlock = resolve; });
    return post(op, body);
  };
  const c = await f.start();
  c.requestCheck(); c.requestCheck();
  unlock();
  await setImmediate();
  assert.equal(checks, 1);
  c.hide(); c.requestCheck();
  assert.equal(checks, 1);
  c.show();
  await setImmediate();
  assert.equal(checks, 2);
});
test("前台约五分钟检查一次，后台不轮询，切回只复核不安装", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const f = fixture();
  const c = await f.start();
  const checks = () => f.calls.filter(call => call === "check").length;
  t.mock.timers.tick(299999);
  await setImmediate();
  assert.equal(checks(), 1);
  t.mock.timers.tick(1);
  await setImmediate();
  assert.equal(checks(), 2);
  c.hide();
  t.mock.timers.tick(900000);
  await setImmediate();
  assert.equal(checks(), 2);
  c.show();
  await setImmediate();
  assert.equal(checks(), 3);
  assert.equal(f.calls.filter(call => call === "download").length, 1);
  assert.ok(!f.calls.includes("install-wgt"));
});
test("已发起的下载在退到后台后完成，保留同一尝试并在切回时复核", async () => {
  const f = fixture();
  let finish!: () => void;
  const stage = f.ports.stage;
  f.ports.stage = async (offer, download) => {
    await new Promise<void>(resolve => { finish = resolve; });
    return stage(offer, download);
  };
  const c = await f.start();
  c.hide();
  finish();
  await setImmediate();
  assert.equal(f.ports.read()?.pending?.attemptId, f.reports[0].attemptId);
  c.show();
  await setImmediate();
  assert.deepEqual(f.reports.map(e => e.stage), ["DOWNLOADING", "DOWNLOADED"]);
  assert.equal(f.reports[0].attemptId, f.reports[1].attemptId);
  assert.ok(!f.calls.includes("restart"));
});
test("读取手机信息时曾退后台，即使回到登录页也不再按冷启动自动安装", async () => {
  const f = fixture();
  (await f.start()).hide();
  f.state.routes = ["pages/login/index"];
  let finish!: () => void;
  f.ports.info = () => new Promise(resolve => { finish = () => resolve(installed); });
  const c = new UpdateController(f.ports);
  controllers.push(c);
  const boot = c.start();
  assert.ok(startingUpdate.value);
  c.hide();
  c.show();
  finish();
  await boot;
  await setImmediate();
  assert.equal(f.calls.filter(call => call === "check").length, 2);
  assert.ok(f.ports.read()?.pending);
  assert.ok(!f.calls.includes("install-wgt"));
});
test("读取手机信息失败后回到前台可恢复检查，不能把重试当成新的冷启动", async () => {
  const f = fixture();
  (await f.start()).hide();
  f.state.routes = ["pages/login/index"];
  const info = f.ports.info;
  f.ports.info = async () => { throw new Error("native bridge unavailable"); };
  const c = await f.start();
  assert.equal(startingUpdate.value, false);
  f.ports.info = info;
  c.hide();
  c.show();
  await setImmediate();
  assert.equal(f.calls.filter(call => call === "check").length, 2);
  assert.equal(f.calls.filter(call => call === "download").length, 1);
  assert.ok(!f.calls.includes("install-wgt"));
  assert.equal(startingUpdate.value, false);
});
test("冷启动复核超过五秒先放行登录，迟到的确认只能触发重新检查", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const f = fixture();
  (await f.start()).hide();
  f.state.routes = ["pages/login/index"];
  const post = f.ports.post;
  let finish!: () => void;
  f.ports.post = async (op, payload) => {
    if (op === "confirm") await new Promise<void>(resolve => { finish = resolve; });
    return post(op, payload);
  };
  const boot = f.start();
  await setImmediate();
  assert.ok(startingUpdate.value);
  t.mock.timers.tick(5000);
  await boot;
  assert.equal(startingUpdate.value, false);
  finish();
  await setImmediate();
  assert.equal(f.calls.filter(call => call === "check").length, 2);
  assert.ok(!f.calls.includes("restart"));
  assert.ok(!installationLocked.value);
});
test("复核期间切走再切回原账号或短暂提交业务，冷启动与手动均失去安装资格", async () => {
  for (const cold of [false, true]) {
    for (const reason of ["session", "write"]) {
      const f = fixture();
      let c = await f.start();
      const stage = f.ports.stage;
      f.ports.stage = async (offer, download) => {
        if (!download) {
          if (reason === "session") {
            f.state.scope = "another-account";
            c.sessionChanged();
            f.state.scope = "test-scope";
            c.sessionChanged();
          } else {
            activeWrites.value++;
            activeWrites.value--;
          }
        }
        return stage(offer, download);
      };
      if (cold) {
        c.hide();
        c = new UpdateController(f.ports);
        controllers.push(c);
        f.state.routes = ["pages/login/index"];
        await c.start();
      } else {
        await c.manual(() => true);
      }
      await setImmediate();
      assert.ok(f.calls.includes("verify-file"));
      assert.ok(!f.calls.includes("install-wgt"));
      assert.ok(!f.reports.some(e => e.stage === "INSTALLING"));
      c.hide();
    }
  }
});
test("冷启动 confirm 返回 409 时立即重查，按新修订号撤销限制并清除过时包", async () => {
  const f = fixture({ ...offer(), mandatory: true, minRequiredBuild: 2 });
  (await f.start()).hide();
  assert.ok(mandatoryUpdate.value);
  f.state.routes = ["pages/login/index"];
  f.state.target = none;
  const post = f.ports.post;
  f.ports.post = async (op, body) => {
    if (op === "confirm") throw new Error("409");
    return post(op, body);
  };
  await f.start();
  assert.equal(f.calls.filter(v => v === "check").length, 2);
  assert.ok(!mandatoryUpdate.value);
  assert.ok(!f.ports.read()?.pending);
  assert.ok(!f.calls.includes("restart"));
});
test("断网后重报保持原事件 ID 和顺序，不重复记录下载", async () => {
  const f = fixture();
  const post = f.ports.post;
  f.ports.post = async (op, body) => {
    if (op === "report") throw new Error("offline");
    return post(op, body);
  };
  const c = await f.start();
  const queue = f.ports.read()!.events;
  assert.deepEqual(queue.map(e => e.stage), ["DOWNLOADING", "DOWNLOADED"]);
  f.ports.post = post;
  c.requestCheck();
  await setImmediate();
  assert.deepEqual(f.reports.map(e => e.eventId), queue.map(e => e.eventId));
  assert.equal(f.ports.read()?.events.length, 0);
});
test("确认时已暂停或版本被替换，旧下载不安装", async () => {
  for (const replacement of [none, { ...offer(), revision: 4 }, offer("WGT", { sha256: "f".repeat(64) })]) {
    const f = fixture();
    const c = await f.start();
    f.state.confirm = replacement;
    await c.manual(() => true);
    assert.ok(!f.calls.includes("install-wgt"));
    assert.ok(!f.ports.read()?.pending);
    c.hide();
  }
});
test("安装失败和重启后版本不符不会启动循环，也不误报成功", async () => {
  for (const fail of [true, false]) {
    const f = fixture();
    if (fail) f.ports.install = async () => { throw new Error("bad file"); };
    (await f.start()).hide();
    f.state.routes = ["pages/login/index"];
    (await f.start()).hide();
    installationLocked.value = false;
    await f.start();
    assert.equal(f.calls.filter(x => x === "restart").length, fail ? 0 : 1);
    assert.equal(f.reports.some(e => e.stage === "APPLIED"), false);
    assert.equal(f.reports.some(e => e.stage === "FAILED"), true);
  }
});
test("签名失败不下载；文件校验失败不安装", async () => {
  const f = fixture();
  f.ports.verify = async () => { throw new Error("bad signature"); };
  const c = await f.start();
  assert.ok(!f.calls.includes("download"));
  f.ports.verify = async () => {};
  f.ports.stage = async () => { throw new Error("bad digest"); };
  await c.manual(() => true);
  assert.ok(!f.calls.includes("install-wgt"));
  assert.ok(!f.ports.read()?.pending);
  assert.ok(f.reports.some(e => e.errorCode === "PACKAGE_VERIFICATION_OR_DOWNLOAD"));
});
test("我的立即安装要求单页面且保持前台，确认后切换账号或发起写入会取消", async () => {
  assert.ok(!validInstallWindow(["pages/checkout/index","pages/mine/index"], false));
  assert.ok(!validInstallWindow(["pages/login/index"], false));
  for (const reason of ["nested","hidden","scope","write","unsafe"]) {
    const f = fixture();
    const c = await f.start();
    let safe = true;
    f.ports.confirm = async () => {
      if (reason === "nested") f.state.routes.unshift("pages/checkout/index");
      if (reason === "hidden") c.hide();
      if (reason === "scope") f.state.scope = "changed";
      if (reason === "write") activeWrites.value++;
      if (reason === "unsafe") safe = false;
      return true;
    };
    await c.manual(() => safe);
    activeWrites.value = 0;
    assert.ok(!f.calls.includes("restart"));
    c.hide();
  }
});
test("已确认安装过程中切到后台，不抢占前台重启", async () => {
  const f = fixture();
  const c = await f.start();
  f.ports.install = async () => { c.hide(); };
  const installation = c.manual(() => true);
  await setImmediate();
  assert.ok(installationLocked.value);
  assert.ok(!f.calls.includes("restart"));
  c.show();
  await installation;
  assert.equal(f.calls.filter(x => x === "restart").length, 1);
});
test("系统安装需用户确认，拒绝授权和取消安装均不成功，下次前台不会再次弹出", async () => {
  const f = fixture({ ...offer("APK"), mandatory: true, minRequiredBuild: 2 });
  const c = await f.start();
  assert.ok(mandatoryUpdate.value);
  f.state.permission = false;
  await c.manual(() => true);
  assert.equal(f.calls.at(-1), "settings");
  f.state.permission = true;
  await c.manual(() => true);
  c.hide(); c.show();
  await setImmediate();
  assert.equal(f.calls.filter(v => v === "install").length, 1);
  assert.ok(!f.reports.some(e => e.stage === "APPLIED"));
  assert.ok(mandatoryUpdate.value);
  f.state.target = none;
  c.requestCheck();
  await setImmediate();
  assert.ok(!mandatoryUpdate.value);
});
test("整包确认前撤回或被其他版本替代，绝不打开 Android 安装或授权页面", async () => {
  for (const decision of [none, { ...offer("APK"), releaseId: "other", revision: 4 }]) {
    const f = fixture(offer("APK"));
    const c = await f.start();
    assert.ok(update.ready);
    f.state.confirm = decision;
    await c.manual(() => true);
    assert.equal(update.ready, false);
    assert.ok(!f.ports.read()?.pending);
    assert.ok(!f.calls.includes("install") && !f.calls.includes("settings"));
    c.hide();
  }
});
test("取消系统安装后再试使用新尝试号，不重复统计下载，运行对应 APK 后才报成功", async () => {
  const f = fixture(offer("APK"));
  const c = await f.start();
  await c.manual(() => true);
  c.hide(); c.show();
  await setImmediate();
  assert.match(update.message, /未完成/);
  await c.manual(() => true);
  await setImmediate();
  assert.deepEqual(f.reports.map(e => e.stage),
    ["DOWNLOADING", "DOWNLOADED", "INSTALLING", "FAILED", "INSTALLING"]);
  const first = f.reports[0].attemptId, retry = f.reports[4].attemptId;
  assert.equal(f.reports[3].attemptId, first);
  assert.notEqual(first, retry);
  c.hide();
  f.state.app = { ...installed, apkCode: 2, resourceCode: 2 };
  f.state.target = none;
  await f.start();
  assert.deepEqual(f.reports.filter(e => e.stage === "APPLIED").map(e => e.attemptId), [retry]);
});
test("手动选择稍后只保留下载，文件失效时拒装并在下次检查重新下载", async () => {
  const f = fixture();
  const c = await f.start();
  f.ports.confirm = async () => false;
  await c.manual(() => true);
  assert.ok(!f.calls.includes("confirm"));
  assert.ok(f.ports.read()?.pending);
  f.ports.confirm = async () => true;
  const stage = f.ports.stage;
  f.ports.stage = async (offer, download) => {
    if (!download) throw new Error("tampered");
    return stage(offer, download);
  };
  await c.manual(() => true);
  assert.ok(!f.ports.read()?.pending);
  assert.equal(update.ready, false);
  assert.equal(f.reports.at(-1)?.errorCode, "STAGED_FILE_INVALID");
  c.requestCheck();
  await setImmediate();
  assert.equal(f.calls.filter(call => call === "download").length, 2);
  assert.ok(!f.calls.includes("restart"));
});
test("策略在离线重启仍生效，旧修订和同修订 NONE 不解除限制", async () => {
  const f = fixture({ ...offer("APK"), mandatory: true, minRequiredBuild: 2 });
  (await f.start()).hide();
  const policy = f.ports.read()!.policy;
  assert.ok(nextPolicy(policy, { ...none, revision: 3 }).mandatory);
  assert.throws(() => nextPolicy(policy, { ...none, revision: 2 }));
  f.ports.post = async () => { throw new Error("offline"); };
  await f.start();
  assert.ok(mandatoryUpdate.value);
  assert.match(update.message, /重试/);
});
test("进入强制状态只允许同一工厂的原单完成，后续新单及补打均被拒绝", () => {
  const owner: WorkInProgress = { kind: "entry", scope: () => "scope", id: () => "RAW_WOOD", active: () => true };
  cleanups.push(registerWork(owner));
  requireUpdate(true);
  assert.ok(canContinue(owner));
  assert.throws(() => assertAllowedWrite("/inout/records", "other"));
  assert.doesNotThrow(() => assertAllowedWrite("/inout/records","scope"));
  assert.throws(() => assertAllowedWrite("/inout/print-jobs/12/reprint"));
  assert.throws(() => assertAllowedWrite("/inout/print-jobs/12/retry"));
  finishWrite("/inout/records", "scope");
  assert.throws(() => assertAllowedWrite("/inout/records", "scope"));
});
test("扫码中途收到强制策略允许完成当前批次，账号变更后不延续", () => {
  const scanner: WorkInProgress = { kind: "scan", scope: () => "scope", id: () => "RAW_WOOD", active: () => true };
  cleanups.push(registerWork(scanner));
  requireUpdate(true);
  assert.ok(allowNavigation("checkout","id=57&code=test"));
  cleanups.push(registerWork({ ...scanner, kind: "checkout", id: () => "57" }));
  assert.doesNotThrow(() => assertAllowedWrite("/inout/records/57/outbound","scope"));
  assert.throws(() => assertAllowedWrite("/inout/records/58/outbound","scope"));
  dropWorkAllowance();
  assert.throws(() => assertAllowedWrite("/inout/records/57/outbound","scope"));
});
