import { chineseDate } from "./format";
import type { PrintJob, RecordItem } from "./types";
import { printStatusLabels, warehouse } from "./warehouse";
import { manualVolume } from "./production";

/** 标签使用入库时区域和合计方量。单据与库存仍按根数记账。 */
export function labelSummary(record: RecordItem): [string, string][] {
  const d = record.detail;
  const text = (value: unknown, suffix = "") =>
    value == null || value === "" ? "—" : String(value) + suffix;
  if (record.warehouseType === "RAW_WOOD") {
    const area = "inboundAreaName" in d ? d.inboundAreaName : d.storageArea;
    const measure = (value: unknown, suffix: string) =>
      text(String(value ?? "").replace(/(\.\d*?)0+$/, "$1").replace(/\.$/, ""), suffix);
    return [
      ["原木种类", text(d.woodSpeciesName)],
      ["原木仓号", text(d.warehouseCode)],
      ["存放区域", text(area || "未分区")],
      ["供应商", text(d.supplierName)],
      ["车牌号", text(d.vehiclePlateNo)],
      ["规格", measure(d.lengthMm, " mm")],
      ["等级", text(d.woodGrade)],
      ["成数", measure(d.woodScalePct, "%")],
      ["数量", measure(d.volumeM3 ?? manualVolume(d), " m³")],
      ["原木总价", measure(d.totalPrice, " 元")],
    ];
  }
  const rows: [string, string][] = [
    ["入库批号", record.recordNo],
    ["入库数量", text(record.quantity, " " + warehouse(record.warehouseType).unit)],
  ];
  if (record.warehouseType === "DRYING" || record.warehouseType === "PEELING")
    rows.push(["客户代码", text(d.customerCode)]);
  return rows;
}

const gpHardwareLabels: Record<string, string> = {
  READY: "打印机正常",
  OFFLINE: "打印机离线",
  PAPER_OUT: "缺纸，等待自动恢复",
  RIBBON_OUT: "缺碳带，等待自动恢复",
  PAPER_RIBBON_OUT: "缺纸和碳带，等待自动恢复",
  COVER_OPEN: "打印头打开，等待合盖",
  PAPER_JAM: "卡纸，请检查打印机",
  PAUSED: "打印机已暂停",
  PRINTING: "正在打印",
  RECOVERING: "正在恢复打印",
  VERIFY_REQUIRED: "打印机暂停，等待核验",
  ERROR: "打印机异常",
  UNKNOWN: "设备状态待更新"
};
export function gpHardwareText(state?: string): string {
  return state && Object.prototype.hasOwnProperty.call(gpHardwareLabels, state) ? gpHardwareLabels[state] : gpHardwareLabels.UNKNOWN;
}
function gpNeedsAttention(job: PrintJob): boolean {
  return ["QUEUED", "PREPARING", "SENDING"].includes(job.status) && !!job.hardwareState &&
    !["READY", "PRINTING", "RECOVERING"].includes(job.hardwareState);
}
function gpStatusText(job: PrintJob): string {
  if (job.status === "UNKNOWN") return job.verificationResult === "NOT_PRINTED" ? "已核验缺印" : "结果不明，待现场核验";
  if (job.status === "COMPLETED" && job.completionBasis === "PRINTER_CONFIRMED") return "打印机确认完成";
  if (job.status === "SUBMITTED" && job.jobKind === "TEST") return "已收到试打回执，待现场确认";
  if (gpNeedsAttention(job)) return (job.status === "QUEUED" ? "排队中 · " : "") + gpHardwareText(job.hardwareState);
  if (job.status === "SENDING") return job.hardwareState === "RECOVERING" ? "正在恢复打印" : "等待打印机确认";
  return printStatusLabels[job.status] || job.status;
}
function gpSubmissionText(job: PrintJob): string {
  if (job.status === "UNKNOWN") {
    return job.verificationResult === "NOT_PRINTED"
      ? "现场已核验缺印。请从原任务明确补打缺少的份数。"
      : "请核对已出纸的有效标签，并确认打印机不会继续执行原任务。结果不明时请保留待核验状态。";
  }
  if (job.status === "COMPLETED") return job.completionBasis === "PRINTER_CONFIRMED"
    ? "打印机已逐张回执，二维码是否清晰可读以现场扫码为准。" : "请查看任务完成依据。";
  if (job.status === "SUBMITTED" && job.jobKind === "TEST") return "请现场检查尺寸、位置和扫码结果，再确认试打。";
  if (["QUEUED", "PREPARING", "SENDING"].includes(job.status)) {
    if (["PAPER_OUT", "RIBBON_OUT", "PAPER_RIBBON_OUT", "COVER_OPEN"].includes(job.hardwareState || ""))
      return "请补齐耗材并合盖。客户端等待设备恢复，请勿重复补打。";
    if (job.hardwareState === "VERIFY_REQUIRED") return "请到打印中心核对这台打印机上结果不明的任务。";
    return "佳博直连模式逐张确认。请等待原任务处理完成，避免重复出纸。";
  }
  return "佳博直连模式，请查看任务状态及执行记录。";
}

export function isWindowsQueueAccepted(job: PrintJob): boolean {
  if (job.protocol === "GPRINTER_TSPL") return false;
  return job.executionMode === "PC_AGENT" &&
    ["INITIAL", "REPRINT"].includes(job.jobKind) &&
    job.status === "COMPLETED" && job.completionBasis === "WINDOWS_QUEUE_ACCEPTED";
}

export function printStatusText(job: PrintJob): string {
  if (job.protocol === "GPRINTER_TSPL") return gpStatusText(job);
  if (job.monitorTspl && gpNeedsAttention(job)) return printStatusLabels[job.status] + " · " + gpHardwareText(job.hardwareState);
  return isWindowsQueueAccepted(job) ? "已提交打印" : printStatusLabels[job.status] || job.status;
}

export function printCompletionText(job: PrintJob): string {
  if (isWindowsQueueAccepted(job)) return "Windows 打印队列已接收";
  return job.completionBasis === "MANUAL_CONFIRMED" ? "人工核验" :
    job.completionBasis === "PRINTER_CONFIRMED" ? "打印机确认" : "服务器确认记录";
}

export function gpCopyProgress(job: PrintJob): string {
  if (job.protocol !== "GPRINTER_TSPL") return "";
  const latest = job.attempts?.reduce((current, attempt) =>
    !current || attempt.attemptNo > current.attemptNo ? attempt : current,
    undefined as NonNullable<PrintJob["attempts"]>[number] | undefined);
  const count = latest?.remoteStatus?.confirmedCopies ?? job.confirmedCopies;
  return count == null ? "" : `已确认 ${count} / ${job.copies} 份`;
}

function queueObservation(job: PrintJob) {
  if (job.protocol === "GPRINTER_TSPL") return;
  if (job.executionMode !== "PC_AGENT" ||
      !(["SUBMITTED", "UNKNOWN"].includes(job.status) || isWindowsQueueAccepted(job))) return;
  const latest = job.attempts?.reduce((current, attempt) =>
    !current || attempt.attemptNo > current.attemptNo ? attempt : current,
    undefined as NonNullable<PrintJob["attempts"]>[number] | undefined);
  // A detail response with an attempt is authoritative over an older list projection.
  const value = latest ? latest.remoteStatus?.observation : job.autoVerification;
  return typeof value?.state === "string" && value.state.trim() ? value : undefined;
}

export function printQueueObservationText(job: PrintJob): string {
  const observation = queueObservation(job);
  if (!observation) return "";
  if (observation.state === "ATTENTION_REQUIRED") {
    const flags = observation.statusFlags || 0;
    const reasons = [flags & 0x40 ? "缺纸" : "", flags & 0x20 ? "离线" : "",
      flags & 0x200 ? "驱动无法打印" : ""].filter(Boolean);
    return reasons.length ? reasons.join("、") + "，等待处理" : "打印机异常，等待处理";
  }
  return ({
    QUEUED: "电脑队列排队中", SPOOLING: "正在准备打印数据", PRINTING: "正在打印",
    PAUSED: "打印已暂停", SENT_TO_PRINTER: "已发送到打印机", SPOOLER_REPORTED_PRINTED: "驱动报告完成",
    DELETED: "队列任务已删除，出纸结果不明", NOT_FOUND: "打印任务已完成，请核对现场打印机",
    IDENTITY_MISMATCH: "队列任务身份不符", QUERY_FAILED: "暂时无法读取打印队列",
    TIMED_OUT: "打印状态跟踪超时", NO_SPOOL_ID: "缺少队列编号，结果无法确认",
  } as Record<string, string>)[observation.state] || "无法识别客户端队列状态";
}

export function printNeedsAttention(job: PrintJob): boolean {
  if ((job.protocol === "GPRINTER_TSPL" || job.monitorTspl) && gpNeedsAttention(job)) return true;
  const state = queueObservation(job)?.state;
  return !!job.lastError || job.status === "UNKNOWN" || !!state &&
    !["QUEUED", "SPOOLING", "PRINTING", "SENT_TO_PRINTER", "SPOOLER_REPORTED_PRINTED"].includes(state);
}

export function printQueueNoticeClass(job: PrintJob): string {
  if (queueObservation(job)?.state === "NOT_FOUND") return "success";
  return printNeedsAttention(job) ? "amber" : "";
}

// 只收起已完成任务的说明，核验、耗材和防重复打印提示仍在页面显示。
export function hasPrintHelp(job: PrintJob): boolean {
  return job.status === "COMPLETED" &&
    (isWindowsQueueAccepted(job) || job.protocol === "GPRINTER_TSPL" || !!job.monitorTspl);
}

export const queueSubmissionNote = {
  summary: "标签已提交到工厂电脑的打印队列，无需逐单确认。",
  caution: "提交不代表实际出纸；",
  action: "如需再打印，可在 APP 中明确补打或生成新版本。",
};

export function printSubmissionText(job: PrintJob): string {
  if (job.protocol === "GPRINTER_TSPL") return gpSubmissionText(job);
  if (job.monitorTspl)
    return "佳博监测模式通过 Windows 队列打印。缺耗材时请补齐并合盖，等待原任务恢复。设备状态无法证明单张标签已出纸，补打前请先核验。";
  if (isWindowsQueueAccepted(job))
    return queueSubmissionNote.summary + queueSubmissionNote.caution + queueSubmissionNote.action;
  const latest = job.attempts?.reduce((current, attempt) =>
    !current || attempt.attemptNo > current.attemptNo ? attempt : current,
  undefined as NonNullable<PrintJob["attempts"]>[number] | undefined);
  if (job.executionMode === "PC_AGENT" || latest?.remoteStatus?.deliveryKind === "WINDOWS_SPOOL")
    return "标签已提交到工厂电脑的打印队列，请核对出纸；暂不能重复发送。";
  return ["USB_BYTES", "RAW_TCP"].includes(latest?.remoteStatus?.deliveryKind || "")
    ? "标签数据已发送，请核对出纸；暂不能重复发送。"
    : "打印机已接受，等待可靠完成依据；暂不能重复发送。";
}

export function printPaper(job: PrintJob): string {
  const code = job.paperCode || "纸型未提供";
  return job.paperWidthMm != null && job.paperHeightMm != null
    ? `${code} · ${job.paperWidthMm} × ${job.paperHeightMm} mm`
    : `${code} · 尺寸未提供`;
}
/** Platform createTime is an audit-local DATETIME, never reinterpret it as UTC. */
export function printCreatedAt(job: PrintJob): string {
  if (!job.createTime) return "未提供";
  return /^\d{4}-\d{2}-\d{2}(?:[ T]|$)/.test(job.createTime)
    ? chineseDate(job.createTime.slice(0, 10)) +
        job.createTime.slice(10).replace(/^T/, " ")
    : job.createTime;
}

/** Download tickets are relative to the configured API mount, including reverse-proxy prefixes. */
export function labelDownloadUrl(apiBase: string, value: string): string {
  if (/^https?:\/\//i.test(value)) return value;
  if (!/^\/?inout\/labels\/download\/[A-Za-z0-9._~-]+$/.test(value))
    throw new Error("服务器标签文件地址无效，请重新获取");
  return apiBase.replace(/\/+$/, "") + "/" + value.replace(/^\//, "");
}
