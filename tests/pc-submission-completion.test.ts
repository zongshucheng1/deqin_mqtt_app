import test from "node:test";
import assert from "node:assert/strict";
import {
  hasPrintHelp, isWindowsQueueAccepted, printStatusText, printCompletionText, printSubmissionText,
  printQueueObservationText, printQueueNoticeClass, printNeedsAttention,
} from "../src/domain/print-display";
import type { PrintJob, PrintObservation } from "../src/domain/types";

test("打印记录仅依据最新attempt的USB传输证据显示待出纸，网络原文案保持", () => {
  const job = { status: "SUBMITTED", attempts: [{ attemptNo: 2, remoteStatus: { deliveryKind: "USB_BYTES" } }, { attemptNo: 1, remoteStatus: { state: 5 } }] } as PrintJob;
  assert.equal(printSubmissionText(job), "标签数据已发送，请核对出纸；暂不能重复发送。");
  assert.equal(printSubmissionText({ ...job, attempts: [{ attemptNo: 1, remoteStatus: { deliveryKind: "USB_BYTES" } }, { attemptNo: 2, remoteStatus: { state: 5 } }] } as PrintJob), "打印机已接受，等待可靠完成依据；暂不能重复发送。");
  assert.equal(printSubmissionText({ ...job, attempts: undefined }), "打印机已接受，等待可靠完成依据；暂不能重复发送。");
});

const accepted = (): PrintJob => ({
  id: "401", recordId: "301", labelId: "501", printerId: "201", warehouseType: "RAW_WOOD",
  recordNo: "R1", status: "COMPLETED", executionMode: "PC_AGENT", jobKind: "INITIAL",
  copies: 1, version: 3, completionBasis: "WINDOWS_QUEUE_ACCEPTED",
});
const observation = (state: string, statusFlags = 0): PrintObservation => ({
  state, statusFlags, sequence: 1, observedAtMs: 1793580000000, printerName: "GP-1934T",
  physicalCompletionConfirmed: false,
});

test("电脑队列接收完成显示已提交打印并免逐单确认，不冒充出纸", () => {
  const job = accepted();
  assert.equal(hasPrintHelp(job), true);
  assert.equal(isWindowsQueueAccepted(job), true);
  assert.equal(printStatusText(job), "已提交打印");
  assert.match(printCompletionText(job), /Windows 打印队列已接收/);
  assert.match(printSubmissionText(job), /无需逐单确认/);
  assert.match(printSubmissionText(job), /提交不代表实际出纸/);
  assert.doesNotMatch(printSubmissionText(job), /请核对出纸|暂不能重复发送/);
  assert.equal(printNeedsAttention(job), false);
});

test("打印说明只在有完成依据时收起，待核验或防重复提示保持可见", () => {
  assert.equal(hasPrintHelp({ ...accepted(), completionBasis: undefined }), false);
  assert.equal(hasPrintHelp({ ...accepted(), protocol: "GPRINTER_TSPL", completionBasis: "PRINTER_CONFIRMED" }), true);
  for (const status of ["SENDING", "SUBMITTED", "UNKNOWN", "FAILED"] as const) {
    assert.equal(hasPrintHelp({ ...accepted(), status }), false);
    assert.equal(hasPrintHelp({ ...accepted(), status, monitorTspl: true }), false);
    assert.equal(hasPrintHelp({ ...accepted(), status, protocol: "GPRINTER_TSPL" }), false);
  }
});

test("显式补打与首次打印使用同一队列提交完成语义", () => {
  const job = { ...accepted(), jobKind: "REPRINT" as const };
  assert.equal(isWindowsQueueAccepted(job), true);
  assert.equal(printStatusText(job), "已提交打印");
});

test("UNKNOWN或无完成依据不能仅凭队列观测变为免确认", () => {
  for (const job of [
    { ...accepted(), status: "UNKNOWN" as const, autoVerification: observation("SPOOLER_REPORTED_PRINTED") },
    { ...accepted(), status: "SUBMITTED" as const, autoVerification: observation("NOT_FOUND") },
    { ...accepted(), completionBasis: undefined },
  ]) {
    assert.equal(isWindowsQueueAccepted(job), false);
    assert.notEqual(printStatusText(job), "已提交打印");
  }
  const job = { ...accepted(), status: "UNKNOWN" as const };
  assert.equal(printStatusText(job), "结果待核验");
  assert.equal(printNeedsAttention(job), true);
});

test("首次配置TEST、DEVICE及人工出纸确认不被新标准覆盖", () => {
  for (const job of [
    { ...accepted(), jobKind: "TEST" as const },
    { ...accepted(), executionMode: "DEVICE" as const },
    { ...accepted(), executionMode: "HOST" as const },
    { ...accepted(), completionBasis: "MANUAL_CONFIRMED" },
    { ...accepted(), completionBasis: "PRINTER_CONFIRMED" },
  ]) assert.equal(isWindowsQueueAccepted(job), false);
  assert.equal(printCompletionText({ ...accepted(), completionBasis: "MANUAL_CONFIRMED" }), "人工核验");
  assert.equal(printCompletionText({ ...accepted(), completionBasis: "PRINTER_CONFIRMED" }), "打印机确认");
});

test("队列提交完成后的缺纸离线仍突出显示且保持提交依据", () => {
  const job = { ...accepted(), autoVerification: observation("ATTENTION_REQUIRED", 0x40 | 0x20) };
  assert.equal(printStatusText(job), "已提交打印");
  assert.equal(printQueueObservationText(job), "缺纸、离线，等待处理");
  assert.equal(printNeedsAttention(job), true);
  assert.equal(job.status, "COMPLETED");
  assert.equal(job.autoVerification.physicalCompletionConfirmed, false);
});

test("任务消失删除或跟踪失败只展示观察，不冒充打印失败或已出纸", () => {
  for (const state of ["DELETED", "NOT_FOUND", "QUERY_FAILED", "TIMED_OUT", "IDENTITY_MISMATCH", "UNRECOGNIZED"]) {
    const job = { ...accepted(), autoVerification: observation(state) };
    assert.equal(printNeedsAttention(job), true);
    assert.equal(printQueueNoticeClass(job), state === "NOT_FOUND" ? "success" : "amber");
    if (state === "NOT_FOUND") assert.equal(printQueueObservationText(job), "打印任务已完成，请核对现场打印机");
    assert.ok(printQueueObservationText(job));
    assert.equal(printStatusText(job), "已提交打印");
  }
});

test("最新尝试状态优先，旧尝试或过时列表观察不得覆盖", () => {
  const job: PrintJob = { ...accepted(), autoVerification: observation("ATTENTION_REQUIRED", 0x40), attempts: [
    { id: "2", attemptNo: 2, status: "SUBMITTED", sendPhase: "ACCEPTED", remoteStatus: { deliveryKind: "WINDOWS_SPOOL", observation: observation("PRINTING") } },
    { id: "1", attemptNo: 1, status: "UNKNOWN", sendPhase: "MAY_HAVE_SENT", remoteStatus: { observation: observation("ATTENTION_REQUIRED", 0x40) } },
  ] };
  assert.equal(printQueueObservationText(job), "正在打印");
  assert.equal(printNeedsAttention(job), false);
  delete job.attempts![0].remoteStatus!.observation;
  assert.equal(printQueueObservationText(job), "");
});

test("不把DEVICE或新发送阶段的历史队列观察显示为当前状态", () => {
  assert.equal(printQueueObservationText({ ...accepted(), executionMode: "DEVICE", autoVerification: observation("PRINTING") }), "");
  assert.equal(printQueueObservationText({ ...accepted(), status: "QUEUED", autoVerification: observation("ATTENTION_REQUIRED", 0x40) }), "");
});

test("佳博缺纸和缺碳带时显示自动恢复，忽略旧的 Windows 观察", () => {
  const base: PrintJob = { ...accepted(), status: "SENDING", protocol: "GPRINTER_TSPL",
    completionBasis: undefined, autoVerification: observation("NOT_FOUND") };
  for (const hardwareState of ["PAPER_OUT", "RIBBON_OUT", "PAPER_RIBBON_OUT"]) {
    const job = { ...base, hardwareState };
    assert.match(printStatusText(job), /等待自动恢复/);
    assert.equal(printNeedsAttention(job), true);
    assert.match(printSubmissionText(job), /补齐耗材/);
    assert.equal(printQueueObservationText(job), "");
  }
  assert.equal(printStatusText({ ...base, hardwareState: "RECOVERING" }), "正在恢复打印");
  assert.equal(printStatusText({ ...base, hardwareState: "PRINTING" }), "等待打印机确认");
  assert.match(printStatusText({ ...base, status: "UNKNOWN" }), /待现场核验/);
  const done: PrintJob = { ...base, status: "COMPLETED", hardwareState: "RIBBON_OUT", completionBasis: "PRINTER_CONFIRMED" };
  assert.equal(printStatusText(done), "打印机确认完成");
  assert.equal(printNeedsAttention(done), false);
  assert.match(printSubmissionText(done), /扫码/);
});

test("佳博只读监测显示耗材状态，Windows 已提交仍然没有设备回执", () => {
  const job: PrintJob = { ...accepted(), monitorTspl: true, protocol: "WINDOWS_SPOOL", hardwareState: "RIBBON_OUT" };
  assert.equal(printStatusText(job), "已提交打印");
  assert.match(printStatusText({ ...job, status: "QUEUED" }), /缺碳带/);
  assert.match(printSubmissionText(job), /Windows/);
  assert.equal(isWindowsQueueAccepted(job), true);
});
