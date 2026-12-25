import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";
import ts from "typescript";
import { ApiError } from "../src/services/http";

const source = ts.transpileModule(readFileSync(new URL("../src/services/api.ts", import.meta.url), "utf8"), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;
const missing = new ApiError("请求地址不存在", 404);
type Query = { factoryId: string; warehouseType?: string; warehouseId?: string; direction?: string; pageNum?: number; pageSize?: number };
function fixture(reply: (path: string, data: Query) => unknown) {
  const calls: { path: string; data: Query }[] = [];
  const session = { factoryId: "100", currentScope: () => "tenant:user:" + session.factoryId };
  const module = { exports: {} as typeof import("../src/services/api") };
  const imports: Record<string, unknown> = {
    "../stores/session": { useSession: () => session },
    "./http": { ApiError, request: async (path: string, { data }: { data: Query }) => {
      calls.push({ path, data });
      return reply(path, data);
    } },
    "./journal": {}, "../domain/authorization": {}, "../domain/format": {},
  };
  vm.runInNewContext(source, { module, exports: module.exports, require: (id: string) => {
    if (!(id in imports)) throw new Error("未配置测试依赖 " + id);
    return imports[id];
  } });
  return { api: module.exports.api, session, calls };
}

test("支持新版候选接口的服务只读一次", async () => {
  const actors = [{ actorId: "123", actorName: "张师傅" }];
  const s = fixture(() => actors);
  assert.equal(await s.api.filterActors("DRYING", "42", "OUT"), actors);
  assert.deepEqual(s.calls.map(c => c.path), ["/inout/filter-actors"]);
});

test("仅旧版路由缺失时按当前仓与方向逐页读取台账，去重并排除自动采集", async () => {
  const s = fixture((path, data) => {
    if (path === "/inout/filter-actors") throw missing;
    assert.equal(path, "/inout/ledger");
    assert.equal(data.factoryId, "100");
    assert.equal(data.warehouseId, "42");
    assert.equal(data.warehouseType, "DRYING");
    assert.equal(data.direction, "OUT");
    assert.equal(data.pageSize, 100);
    const first = { actorId: "1234567890123456789", actorName: "张师傅" };
    const rows = data.pageNum === 1 ? Array(100).fill(first)
      : [{ actorId: null, actorName: "设备采集" }, { actorId: "12", actorName: "李师傅" }, first];
    return { total: 103, rows };
  });
  const actors = await s.api.filterActors("DRYING", "42", "OUT");
  assert.deepEqual(Array.from(actors, a => [a.actorId, a.actorName]), [
    ["12", "李师傅"], ["1234567890123456789", "张师傅"],
  ]);
  assert.deepEqual(s.calls.map(c => c.data.pageNum), [undefined, 1, 2]);
});

test("未授权、其他业务404、网络异常以及台账拒绝均原样抛出", async () => {
  for (const error of [new ApiError("请重新登录", 401), new ApiError("权限不足", 403),
    new ApiError("仓库不存在", 404), new ApiError("服务暂不可用", 503), new Error("网络不可用")]) {
    const s = fixture(() => { throw error; });
    await assert.rejects(s.api.filterActors(), e => e === error);
    assert.equal(s.calls.length, 1);
  }
  const denied = new ApiError("没有仓权限", 403);
  const s = fixture(path => { throw path.endsWith("filter-actors") ? missing : denied; });
  await assert.rejects(s.api.filterActors(), e => e === denied);
  assert.equal(s.calls.length, 2);
});

test("读取台账途中切换账号或工厂会丢弃整个候选结果", async () => {
  const s = fixture(path => {
    if (path.endsWith("filter-actors")) throw missing;
    s.session.factoryId = "200";
    return { rows: [{ actorId: "11", actorName: "旧工厂职工" }], total: 101 };
  });
  await assert.rejects(s.api.filterActors(), /当前账号或工厂已切换/);
  assert.equal(s.calls.length, 2);
});
