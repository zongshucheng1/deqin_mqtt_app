import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import ts from "typescript";
import vm from "node:vm";
import { initialEntry, validateEntry } from "../src/domain/forms";
import { recordDetailFields } from "../src/domain/record-display";
import { defaultFilter, filterDescription, filterFields } from "../src/domain/statistics-filter";
import { targetLabel, targetsFor } from "../src/domain/print-target";
import type { PrintTarget } from "../src/domain/types";

function fixture() {
  const src = readFileSync(new URL("../src/services/api.ts", import.meta.url), "utf8");
  const js = ts.transpileModule(src, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText;
  const module = { exports: {} as typeof import("../src/services/api") };
  const calls: { path: string; method: string; data: any }[] = [];
  const imports: Record<string, unknown> = {
    "../stores/session": { useSession: () => ({ factoryId: "301", currentScope: () => "tenant:301:user" }) },
    "./http": { request(path: string, { method = "GET", data }: any) { calls.push({ path, method, data }); } },
    "./journal": { requestKey: () => "idempotency-key", createOperation: () => "CREATE",
      write(_scope: string, _op: string, path: string, method: string, data: any) { calls.push({ path, method, data }); } },
    "../domain/authorization": {}, "../domain/format": {},
  };
  vm.runInNewContext(js, { module, exports: module.exports, require: (id: string) => imports[id] });
  return { api: module.exports.api, calls };
}

test("所有库别都按实体仓维护区域，入库只提交区域 ID，记录和报表展示区域名称", () => {
  const { api, calls } = fixture();
  const warehouseId = "41", id = "9223372036854775800";
  const area = { id, warehouseId, areaCode: "S", areaName: "南区", enabled: true, sortOrder: 0, version: 3 };
  api.storageAreas(warehouseId);
  api.saveArea({ ...area, id: undefined, version: undefined });
  api.saveArea(area);
  api.removeArea(area);
  api.areaPreference(warehouseId);
  api.saveAreaPreference(warehouseId, id);
  assert.deepEqual(calls.map(c => c.method + " " + c.path), [
    "GET /inout/storage-areas", "POST /inout/storage-areas", "PUT /inout/storage-areas",
    "DELETE /inout/storage-areas/" + id + "?factoryId=301&version=3",
    "GET /inout/storage-area-preference", "PUT /inout/storage-area-preference",
  ]);
  assert.equal(calls.at(-1)?.data.defaultAreaId, id);
  for (const call of calls.filter(c => c.method !== "DELETE")) {
    assert.equal(call.data.factoryId, "301");
    assert.equal(call.data.warehouseId, warehouseId);
  }
  for (const type of ["RAW_WOOD", "PEELING", "DRYING", "WOOD_CORE", "WHITE_BARK"] as const) {
    const draft = initialEntry(type, "2026-12-17");
    assert.equal(draft.detail.storageArea, undefined);
    api.create({ ...draft, warehouseId, storageAreaId: id, detail: { ...draft.detail, storageArea: "南区" } });
    const { data } = calls.at(-1)!;
    assert.equal(data.storageAreaId, id);
    assert.equal(data.detail.storageArea, undefined);
    const fields = recordDetailFields(type);
    for (const key of ["storageArea", "inboundAreaName", "outboundAreaName"])
      assert.equal(fields.filter(f => f.key === key).length, 1, type);
    assert.ok(filterFields(defaultFilter(type), false).some(f => f.key === "storageArea"));
  }
});

for (const type of ["PEELING", "DRYING"] as const) {
  test(type + " 外购只要求产品信息和入库账号，设备数据不得提交", () => {
    const record = initialEntry(type, "2026-12-17");
    assert.equal(record.materialOrigin, "PRODUCTION");
    Object.assign(record, { quantity: "50", moisturePct: "15.3", warehouseId: "40", expectedDutyId: "20" });
    Object.assign(record.detail, { grade: "A", boardAttribute: "面板", lengthMm: "1270", widthMm: "630", thicknessMm: "1.6" });
    assert.ok(validateEntry(record).deviceId);
    assert.ok(validateEntry(record).team);
    record.materialOrigin = "PURCHASE";
    assert.deepEqual(validateEntry(record), {});
    for (const key of ["grade", "boardAttribute", "lengthMm", "widthMm", "thicknessMm"]) {
      const partial = { ...record, detail: { ...record.detail, [key]: "" } };
      assert.ok(validateEntry(partial)[key], key);
    }
    assert.ok(validateEntry({ ...record, moisturePct: "" }).moisturePct);
    assert.ok(validateEntry({ ...record, expectedDutyId: "" }).expectedDutyId);
    assert.ok(validateEntry({ ...record, supplierBatchNo: "1".repeat(65) }).supplierBatchNo);
    assert.ok(validateEntry({ ...record, purchaseSupplierName: "甲".repeat(101) }).purchaseSupplierName);
    const { api, calls } = fixture();
    api.create({ ...record, purchaseSupplierName: " 供应商甲 ", supplierBatchNo: " B80 ",
      detail: { ...record.detail, team: "早", boardInStatus: "S", machineNumber: "旧设备" },
      deviceId: "44", expectedDeviceDutyId: "33", physicalStackKey: "设备垛", upstreamRecordNo: "旧单号",
      historicalEntry: true, proxyConfirmed: true, printingMode: "SERVER" });
    assert.equal(calls.length, 1);
    const { path, data } = calls[0];
    assert.equal(path, "/inout/records");
    assert.equal(data.materialOrigin, "PURCHASE");
    assert.equal(data.purchaseSupplierName, "供应商甲");
    assert.equal(data.supplierBatchNo, "B80");
    assert.equal(data.expectedDutyId, "20");
    for (const key of ["deviceId", "expectedDeviceDutyId", "physicalStackKey", "upstreamRecordNo", "historicalEntry", "proxyConfirmed", "printerId"])
      assert.equal(key in data, false, key);
    for (const key of ["team", "boardInStatus", "qualityRatioPct", "machineNumber"]) assert.equal(key in data.detail, false, key);
    const fields = recordDetailFields(type, "PURCHASE");
    assert.equal(fields.some(f => f.key === "emergencyStatus" || f.key === "workerName" || f.key === "upstreamRecordNo"), false);
    const filter = defaultFilter(type);
    filter.materialOrigin = "PURCHASE";
    assert.match(filterDescription(filter), /外购/);
    for (const key of ["purchaseSupplierName", "supplierBatchNo"]) {
      assert.ok(fields.some(f => f.key === key));
      assert.ok(filterFields(filter).some(f => f.key === key));
    }
  });
}

test("普通三库不需要生产设备，账号默认配置按工厂和入库库别独立保存", () => {
  const { api, calls } = fixture();
  for (const warehouseType of ["RAW_WOOD", "WOOD_CORE", "WHITE_BARK"] as const) {
    const record = initialEntry(warehouseType, "2026-12-17");
    assert.equal(record.materialOrigin, "GENERAL");
    assert.equal(validateEntry(record).deviceId, undefined);
    api.printTargets(warehouseType);
    api.saveWorkPreference({ warehouseType, direction: "IN", defaultPrintConfigId: "9223372036854775800" });
    const [list, write] = calls.slice(-2);
    assert.equal(list.path, "/inout/print-agent/configs");
    assert.equal(list.data.factoryId, "301");
    assert.equal(list.data.warehouseType, warehouseType);
    assert.equal(write.path, "/inout/work-preferences");
    assert.equal(write.method, "PUT");
    assert.equal(write.data.defaultPrintConfigId, "9223372036854775800");
    assert.equal(write.data.direction, "IN");
    assert.equal(write.data.defaultWarehouseId, undefined);
    assert.equal(write.data.defaultDeviceId, undefined);
  }
});
test("按电脑和队列区分打印机，离线状态独立于配置可用性", () => {
  const target = { id: "9223372036854775800", warehouseType: "PEELING", printerName: "生产标签",
    queueName: "GE540", hostName: "一号电脑", available: true, online: false } as PrintTarget;
  assert.equal(targetsFor([target], "PEELING")[0], target);
  assert.match(targetLabel(target), /一号电脑.*生产标签.*GE540.*离线/);
  assert.throws(() => targetsFor([target], "DRYING"));
  assert.throws(() => targetsFor([{ ...target, id: 9007199254740991 as unknown as string }], "PEELING"));
});
test("移动端移除 MQTT 设置路由和入口，保留工厂及岗位作业设置", () => {
  const routes = JSON.parse(readFileSync(new URL("../src/pages.json", import.meta.url), "utf8"));
  const mine = readFileSync(new URL("../src/pages/mine/index.vue", import.meta.url), "utf8");
  assert.equal(routes.pages.some((p: { path: string }) => /^pages\/(host|capture)\//.test(p.path)), false);
  assert.doesNotMatch(mine, /高级设置|后台采集设置/);
  assert.match(mine, /factory-settings/);
  assert.match(mine, /PrinterPreference/);
});
