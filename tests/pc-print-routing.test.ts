import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import ts from "typescript";
import { ApiError } from "../src/services/http";
import { createOperation, pendingWrites, write } from "../src/services/journal";
import * as warehouses from "../src/domain/warehouse";
import { printSubmissionText } from "../src/domain/print-display";
import type { PrintJob } from "../src/domain/types";
import { installTestDeployment } from "./helpers/deployment";

function loadService(name: string, mocks: Record<string, unknown>) {
  const module = { exports: {} as any };
  const source = fs.readFileSync(new URL(`../src/services/${name}.ts`, import.meta.url), "utf8");
  const js = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText;
  vm.runInNewContext(js, { module, exports: module.exports, require: (name: string) => {
    if (!(name in mocks)) throw new Error("Unexpected import " + name);
    return mocks[name];
  } });
  return module.exports;
}

const form = { warehouseType: "RAW_WOOD", recordDate: "2026-10-27", quantity: "2", detail: {} };
const enabled = { warehouses: [{ warehouseType: "RAW_WOOD", serverManagedPrinting: true, executionMode: "PC_AGENT" }] };
function inboundHarness(capability: unknown = enabled) {
  const storage = new Map<string, unknown>(), requests: any[] = [];
  const session = { scope: "tenant-a:user-a:factory-1", currentScope() { return this.scope; } };
  let uncertain = false, capabilityCalls = 0;
  (globalThis as any).uni = {
    getStorageSync: (key: string) => storage.get(key),
    setStorageSync: (key: string, value: unknown) => storage.set(key, value),
    removeStorageSync: (key: string) => storage.delete(key),
    request: (options: any) => {
      requests.push(options.data);
      if (uncertain) options.fail({ errMsg: "timeout" });
      else options.success({ statusCode: 200, data: JSON.stringify({ code: 200, data: {
        id: "101", factoryId: "1", quantity: "2", warehouseType: "RAW_WOOD",
      } }) });
    },
  };
  installTestDeployment({ apiBaseUrl: "https://pc-print-test.invalid" });
  const service = loadService("inbound-print", {
    "../domain/warehouse": warehouses,
    "../stores/session": { useSession: () => session },
    "./http": { ApiError },
    "./journal": { pendingWrites, createOperation },
    "./api": { api: {
      printAgentCapabilities: async () => {
        capabilityCalls++;
        if (capability instanceof Error) throw capability;
        return typeof capability === "function" ? capability(session) : capability;
      },
      create: (data: any) => write(session.currentScope(), createOperation(data.warehouseType, data.deviceId), "/inout/records", "POST", { ...data, factoryId: "1" }),
    } },
  });
  return { service, session, requests, setUncertain: (value: boolean) => { uncertain = value; }, capabilityCalls: () => capabilityCalls };
}

test("打印接口保留任务查询、新版本和明确补打，不允许用现有标签直接建首印", async () => {
  const calls: string[][] = [];
  const { api } = loadService("api", {
    "../stores/session": { useSession: () => ({ factoryId: "1", currentScope: () => "t:u:1" }) },
    "./http": { request: async (path: string, options: any) => {
      calls.push([options.method || "GET", path, options.data.factoryId]);
    } },
    "./journal": { write: async (_scope: string, _op: string, path: string, method: string, data: any) => {
      calls.push([method, path, data.factoryId, data.sourceLabelId || data.labelId]);
    } },
    "../domain/authorization": {}, "../domain/format": {},
  });
  assert.equal("queue" in api, false);
  await api.jobs({ recordId: "41" });
  await api.job("42");
  await api.generateLabelAndPrint("41", "43");
  await api.jobAction({ id: "42", version: 1 }, "reprint", { labelId: "43", reason: "原标签破损" });
  assert.deepEqual(calls, [
    ["GET", "/inout/print-jobs", "1"],
    ["GET", "/inout/print-jobs/42", "1"],
    ["POST", "/inout/records/41/labels/print", "1", "43"],
    ["POST", "/inout/print-jobs/42/reprint", "1", "43"],
  ]);
});

test("人工入库提交SERVER，完全不访问本机打印", async () => {
  const h = inboundHarness();
  const result = await h.service.submitInbound(form);
  assert.equal(result.printingMode, "SERVER");
  assert.equal(h.requests[0].printingMode, "SERVER");
  assert.equal(pendingWrites().length, 0);
});

test("不同入库来源由服务端解析设备或账号默认配置，均不查旧库别开关", async () => {
  for (const materialOrigin of ["GENERAL", "PRODUCTION", "PURCHASE"]) {
    const h = inboundHarness(new ApiError("旧能力接口已移除", 404));
    const data = { ...form, materialOrigin, ...(materialOrigin === "GENERAL" ? {} : { warehouseType: "PEELING" }),
      ...(materialOrigin === "PRODUCTION" ? { deviceId: "3001" } : {}) };
    await h.service.submitInbound(data);
    assert.equal(h.capabilityCalls(), 0);
    assert.equal(h.requests.length, 1);
    assert.equal(h.requests[0].printingMode, "SERVER");
    assert.equal(h.requests[0].materialOrigin, materialOrigin);
    assert.equal(h.requests[0].printerId, undefined);
    assert.equal(h.requests[0].defaultPrintConfigId, undefined);
  }
});

test("待确认SERVER沿用原key，旧DEVICE或缺模式只保留证据而不重放", async () => {
  for (const originalMode of ["DEVICE", "SERVER", undefined]) {
    const h = inboundHarness(new ApiError("配置现在不可用", 503));
    const payload: any = { ...form, factoryId: "1" };
    if (originalMode !== undefined) payload.printingMode = originalMode;
    h.setUncertain(true);
    await assert.rejects(write(h.session.currentScope(), "create:RAW_WOOD", "/inout/records", "POST", payload));
    const original = pendingWrites()[0];
    h.setUncertain(false);
    assert.equal(h.capabilityCalls(), 0);
    if (originalMode === "SERVER") {
      await h.service.submitInbound(form);
      assert.equal(h.requests[1].requestKey, original.key);
      assert.equal(h.requests[1].printingMode, "SERVER");
      assert.equal(pendingWrites().length, 0);
    } else {
      await assert.rejects(h.service.submitInbound(form), /旧版待确认入库/);
      assert.equal(h.requests.length, 1);
      assert.equal(pendingWrites()[0].key, original.key);
      assert.equal(pendingWrites()[0].payload.printingMode, originalMode);
    }
    assert.equal(h.capabilityCalls(), 0);
  }
});

test("未登录时不提交，响应期间切换工厂不会把原单带入新工厂", async () => {
  const h = inboundHarness();
  h.session.scope = "";
  await assert.rejects(h.service.submitInbound(form), /登录身份或工厂已变化/);
  assert.equal(h.requests.length, 0);
  h.session.scope = "tenant:operator:factory-1";
  const saving = h.service.submitInbound(form);
  h.session.scope = "tenant:operator:factory-2";
  await assert.rejects(saving, /原账号下核对/);
  assert.equal(h.requests.length, 1);
});

test("待确认的设备入库不会通过切换外购重新记账", async () => {
  const h = inboundHarness();
  h.setUncertain(true);
  await assert.rejects(h.service.submitInbound({ ...form, warehouseType: "DRYING", materialOrigin: "PRODUCTION", deviceId: "3001" }));
  h.setUncertain(false);
  await assert.rejects(h.service.submitInbound({ ...form, warehouseType: "DRYING", materialOrigin: "PURCHASE" }), /待确认入库/);
  assert.equal(h.requests.length, 1);
  assert.equal(pendingWrites().length, 1);
});

test("原木免选设备后仍须先核对旧设备的待确认入库", async () => {
  const h = inboundHarness();
  h.setUncertain(true);
  const original = { ...form, factoryId: "1", printingMode: "SERVER", deviceId: "10", expectedDutyId: "20" };
  await assert.rejects(write(h.session.currentScope(), "create:RAW_WOOD:10", "/inout/records", "POST", original));
  await assert.rejects(h.service.submitInbound(form), /旧版待确认入库/);
  assert.equal(h.requests.length, 1);
  assert.equal(pendingWrites()[0].payload.deviceId, "10");
});

test("SERVER入库响应丢失保留同模式待确认请求，不启动打印", async () => {
  const h = inboundHarness();
  h.setUncertain(true);
  await assert.rejects(h.service.submitInbound(form));
  assert.equal(pendingWrites()[0].payload.printingMode, "SERVER");
  assert.equal(pendingWrites()[0].uncertain, true);
});

test("切换能力后修改未确认入库内容仍被journal拒绝，不能换key新建", async () => {
  const h = inboundHarness();
  h.setUncertain(true);
  await assert.rejects(write(h.session.currentScope(), "create:RAW_WOOD", "/inout/records", "POST", { ...form, factoryId: "1", printingMode: "DEVICE" }));
  const original = pendingWrites()[0];
  h.setUncertain(false);
  await assert.rejects(h.service.submitInbound({ ...form, quantity: "3" }), /旧版待确认入库/);
  assert.equal(h.requests.length, 1);
  assert.equal(pendingWrites()[0].key, original.key);
  assert.equal(pendingWrites()[0].payload.printingMode, "DEVICE");
  assert.equal(h.capabilityCalls(), 0);
});

function actionHarness(fail = false) {
  const cloud: any[] = [];
  const service = loadService("print-actions", {
    "./api": { api: { jobAction: async (...args: any[]) => { cloud.push(args); if (fail) throw new Error("云端不可用"); return { status: "QUEUED" }; } } },
  });
  return { service, cloud };
}

test("PC_AGENT任务的重试与补打由后端处理", async () => {
  for (const executionMode of ["PC_AGENT"]) {
    const h = actionHarness(), job = { id: "401", executionMode };
    await h.service.retryPrintJob(job);
    await h.service.reprintJob(job, "501", "现场确认需要补打");
    assert.equal(h.cloud[0][1], "retry");
    assert.equal(h.cloud[1][1], "reprint");
    assert.equal(h.cloud[1][2].labelId, "501");
  }
});

test("后端补打失败不转本机，未就绪标签和历史DEVICE任务不会触发出纸", async () => {
  const h = actionHarness(true), job = { id: "401", executionMode: "PC_AGENT" };
  await assert.rejects(h.service.reprintJob(job, "501", "需要补打"), /云端不可用/);
  await assert.rejects(h.service.reprintJob(job, "", "需要补打"), /就绪/);
  assert.equal(h.cloud.length, 1);
  for (const executionMode of ["DEVICE", "HOST", undefined]) {
    await assert.rejects(h.service.retryPrintJob({ ...job, executionMode }), /旧版打印任务/);
    await assert.rejects(h.service.reprintJob({ ...job, executionMode }, "501", "需要补打"), /旧版打印任务/);
  }
  assert.equal(h.cloud.length, 1);
});

test("电脑队列接受不显示为已确认出纸", () => {
  const text = printSubmissionText({ attempts: [{ attemptNo: 1, remoteStatus: { deliveryKind: "WINDOWS_SPOOL" } }] } as PrintJob);
  assert.match(text, /电脑的打印队列/);
  assert.match(text, /核对出纸/);
  assert.match(printSubmissionText({ executionMode: "PC_AGENT" } as PrintJob), /电脑的打印队列/);
});

const submittedPc = () => ({ id: "401", status: "SUBMITTED", executionMode: "PC_AGENT", version: 7,
  attempts: [{ attemptNo: 1, remoteStatus: { deliveryKind: "WINDOWS_SPOOL" } }] });

test("确认已出纸允许空核验依据，填写时仍保留去除首尾空格后的原文", async () => {
  for (const status of ["SUBMITTED", "UNKNOWN"]) {
    for (const reason of ["", "  ", "  现场已核对纸张  "]) {
      const h = actionHarness();
      await h.service.verifyPrintJob({ ...submittedPc(), status }, "PRINTED", reason);
      assert.equal(h.cloud.length, 1);
      assert.equal(h.cloud[0][1], "verify");
      assert.equal(h.cloud[0][2].verificationResult, "PRINTED");
      assert.equal(h.cloud[0][2].reason, reason.trim());
      assert.equal(h.cloud[0][2].queueCancelledAndNotPrinted, undefined);
    }
  }
});

test("未出纸和仍不明确保留必填依据校验，核验结果不能留空", async () => {
  const h = actionHarness();
  for (const status of ["SUBMITTED", "UNKNOWN"])
    for (const result of ["NOT_PRINTED", "UNRESOLVED"])
      await assert.rejects(h.service.verifyPrintJob({ ...submittedPc(), status }, result, "  ", true), /核验依据/);
  await assert.rejects(h.service.verifyPrintJob(submittedPc(), "", ""), /请选择纸张核验结果/);
  assert.equal(h.cloud.length, 0);
});

test("PC未出纸核验必须有最新Windows回执、清空队列确认和非空依据", async () => {
  const h = actionHarness(), job = submittedPc();
  assert.equal(h.service.canConfirmPcNotPrinted(job), true);
  await assert.rejects(h.service.verifyPrintJob(job, "NOT_PRINTED", "队列已取消，现场没有纸张", false), /取消Windows队列/);
  await assert.rejects(h.service.verifyPrintJob(job, "NOT_PRINTED", "  ", true), /核验依据/);
  assert.equal(h.cloud.length, 0);
  await h.service.verifyPrintJob(job, "NOT_PRINTED", "  队列已取消，现场核对人张师傅确认未出纸  ", true);
  assert.equal(h.cloud.length, 1);
  assert.equal(h.cloud[0][1], "verify");
  assert.equal(h.cloud[0][2].verificationResult, "NOT_PRINTED");
  assert.equal(h.cloud[0][2].queueCancelledAndNotPrinted, true);
  assert.equal(h.cloud[0][2].reason, "队列已取消，现场核对人张师傅确认未出纸");
});

test("IPP、DEVICE、缺回执以及旧Windows回执不能放开SUBMITTED未出纸核验", async () => {
  const base = submittedPc();
  for (const job of [
    { ...base, executionMode: "HOST" },
    { ...base, executionMode: "DEVICE" },
    { ...base, attempts: [] },
    { ...base, attempts: [{ attemptNo: 1, remoteStatus: { deliveryKind: "RAW_TCP" } }] },
    { ...base, attempts: [...base.attempts, { attemptNo: 2, remoteStatus: { deliveryKind: "RAW_TCP" } }] },
  ]) {
    const h = actionHarness();
    assert.equal(h.service.canConfirmPcNotPrinted(job), false);
    await assert.rejects(h.service.verifyPrintJob(job, "NOT_PRINTED", "现场核验", true), /仍可能排队/);
    assert.equal(h.cloud.length, 0);
  }
});

test("已打印或仍不明确不附加清空队列声明，UNKNOWN保留原人工核验规则", async () => {
  const h = actionHarness();
  for (const result of ["PRINTED", "UNRESOLVED"])
    await h.service.verifyPrintJob(submittedPc(), result, "人工核验依据", false);
  await h.service.verifyPrintJob({ ...submittedPc(), status: "UNKNOWN" }, "NOT_PRINTED", "现场确认未出纸", false);
  assert.equal(h.cloud.length, 3);
  for (const call of h.cloud) assert.equal(call[2].queueCancelledAndNotPrinted, undefined);
});

test("队列接收自动完成后拒绝过时的逐单确认请求", async () => {
  const h = actionHarness();
  await assert.rejects(h.service.verifyPrintJob({ ...submittedPc(), status: "COMPLETED", completionBasis: "WINDOWS_QUEUE_ACCEPTED" }, "PRINTED", ""), /无需人工核验/);
  assert.equal(h.cloud.length, 0);
});

test("佳博正在打印和等待回执时，补打、新版本、重试及人工核验均不可用", async () => {
  const h = actionHarness();
  for (const status of ["PREPARING", "SENDING", "SUBMITTED"]) {
    const job = { ...submittedPc(), status, protocol: "GPRINTER_TSPL", labelId: "501" };
    assert.equal(h.service.gpCopyBlocked(job), true);
    await assert.rejects(h.service.reprintJob(job, job.labelId, "缺碳带"), /正在处理/);
    await assert.rejects(h.service.retryPrintJob(job), /发送前失败/);
    await assert.rejects(h.service.verifyPrintJob(job, "PRINTED", ""), /无需人工核验/);
  }
  assert.equal(h.cloud.length, 0);
});

test("佳博结果不明先核对设备，部分出纸按实际确认份数提交", async () => {
  const h = actionHarness();
  const job = {
    ...submittedPc(), protocol: "GPRINTER_TSPL", labelId: "501", status: "UNKNOWN", copies: 5,
    attempts: [2, 1].map(attemptNo => ({ attemptNo, remoteStatus: { deliveryKind: "GPRINTER_TSPL", confirmedCopies: attemptNo } })),
  };
  assert.equal(h.service.canConfirmPcNotPrinted(job), true);
  assert.equal(h.service.gpConfirmedCopies(job), 2);
  await assert.rejects(h.service.verifyPrintJob(job, "NOT_PRINTED", "已核验", false, 2), /不会续印/);
  for (const count of [undefined, 1, 2.3, 5]) {
    await assert.rejects(h.service.verifyPrintJob(job, "NOT_PRINTED", "已核验", true, count), /份数/);
  }
  assert.equal(h.cloud.length, 0);
  await h.service.verifyPrintJob(job, "NOT_PRINTED", "已核验", true, 3);
  assert.equal(h.cloud[0][2].queueCancelledAndNotPrinted, true);
  assert.equal(h.cloud[0][2].confirmedCopies, 3);
  await h.service.verifyPrintJob({ ...job, copies: 1, attempts: [] }, "NOT_PRINTED", "已核验", true, 0);
  assert.equal(h.cloud[1][2].confirmedCopies, undefined);
  const verified = { ...job, verificationResult: "NOT_PRINTED" };
  assert.equal(h.service.canVerifyJob(verified), false);
  assert.equal(h.service.gpCopyBlocked(verified), false);
  await assert.rejects(h.service.reprintJob(verified, "502", "补打"), /原标签/);
  await h.service.reprintJob(verified, "501", "补打缺少份数");
  assert.equal(h.cloud[2][1], "reprint");
});

test("同库不同设备分别提交，超时重试只复用原设备的请求号", async () => {
  const h = inboundHarness({ warehouses: [{ ...enabled.warehouses[0], warehouseType: "PEELING" }] });
  h.setUncertain(true);
  const first = { ...form, warehouseType: "PEELING", deviceId: "10", expectedDutyId: "100" };
  await assert.rejects(h.service.submitInbound(first));
  const key = pendingWrites()[0].key;
  h.setUncertain(false);
  await h.service.submitInbound({ ...first, deviceId: "11", expectedDutyId: "101" });
  assert.notEqual(h.requests[1].requestKey, key);
  await h.service.submitInbound(first);
  assert.equal(h.requests[2].requestKey, key);
  assert.equal(pendingWrites().length, 0);
});
