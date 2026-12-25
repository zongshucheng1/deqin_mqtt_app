import type { PrintJob } from "../domain/types";
import { api } from "./api";

export function gpCopyBlocked(job: PrintJob): boolean {
  return job.protocol === "GPRINTER_TSPL" && !(["COMPLETED", "CANCELLED", "FAILED"].includes(job.status) ||
    (job.status === "UNKNOWN" && job.verificationResult === "NOT_PRINTED"));
}

export function canVerifyJob(job: PrintJob): boolean {
  if (job.jobKind === "TEST") return false;
  return job.protocol === "GPRINTER_TSPL"
    ? job.status === "UNKNOWN" && job.verificationResult !== "NOT_PRINTED"
    : ["SUBMITTED", "UNKNOWN"].includes(job.status);
}

export function gpConfirmedCopies(job: PrintJob): number {
  const latest = job.attempts?.reduce((current, attempt) =>
    !current || attempt.attemptNo > current.attemptNo ? attempt : current,
    undefined as NonNullable<PrintJob["attempts"]>[number] | undefined);
  return latest?.remoteStatus?.confirmedCopies ?? job.confirmedCopies ?? 0;
}

export function canConfirmPcNotPrinted(job: PrintJob): boolean {
  if (job.protocol === "GPRINTER_TSPL") return job.executionMode === "PC_AGENT" && canVerifyJob(job);
  const latest = job.attempts?.reduce((current, attempt) =>
    !current || attempt.attemptNo > current.attemptNo ? attempt : current,
    undefined as NonNullable<PrintJob["attempts"]>[number] | undefined);
  return job.status === "SUBMITTED" && job.executionMode === "PC_AGENT" &&
    latest?.remoteStatus?.deliveryKind === "WINDOWS_SPOOL";
}

export async function verifyPrintJob(job: PrintJob, result: string, reason: string, queueCancelledAndNotPrinted = false, confirmedCopies?: number) {
  if (!canVerifyJob(job)) throw new Error("当前任务无需人工核验，请刷新打印状态");
  if (!["PRINTED", "NOT_PRINTED", "UNRESOLVED"].includes(result)) throw new Error("请选择纸张核验结果");
  if (result !== "PRINTED" && !reason.trim()) throw new Error("请填写现场核验依据");
  const extra: Record<string, unknown> = { verificationResult: result, reason: reason.trim() };
  if ((job.status === "SUBMITTED" || job.protocol === "GPRINTER_TSPL") && result === "NOT_PRINTED") {
    if (!canConfirmPcNotPrinted(job)) throw new Error("此任务仍可能排队，不能直接确认未出纸");
    if (!queueCancelledAndNotPrinted && job.protocol === "GPRINTER_TSPL")
      throw new Error("请先确认打印机不会续印且剩余份数未出纸");
    if (!queueCancelledAndNotPrinted) throw new Error("请先取消Windows队列中的待打印任务，并确认现场未出纸");
    extra.queueCancelledAndNotPrinted = true;
    if (job.protocol === "GPRINTER_TSPL" && job.copies > 1) {
      if (confirmedCopies == null || !Number.isInteger(confirmedCopies) ||
          confirmedCopies < gpConfirmedCopies(job) || confirmedCopies >= job.copies)
        throw new Error("请核对已出纸份数。已全部出纸时请选择确认已出纸");
      extra.confirmedCopies = confirmedCopies;
    }
  }
  return api.jobAction(job, "verify", extra);
}

export async function retryPrintJob(job: PrintJob) {
  if (job.protocol === "GPRINTER_TSPL" && job.status !== "FAILED") throw new Error("仅发送前失败的任务可以重试");
  if (job.executionMode !== "PC_AGENT")
    throw new Error("此为旧版打印任务，请先在后台核对；当前打印统一由电脑客户端执行");
  return api.jobAction(job, "retry");
}

export async function reprintJob(job: PrintJob, labelId: string, reason: string) {
  if (gpCopyBlocked(job)) throw new Error("原打印任务正在处理或结果待核验，请勿重复补打");
  if (job.protocol === "GPRINTER_TSPL" && job.status === "UNKNOWN" && labelId !== job.labelId)
    throw new Error("请使用原标签补打缺少的份数");
  if (!labelId) throw new Error("请先选择已就绪的标签版本");
  if (job.executionMode !== "PC_AGENT")
    throw new Error("此为旧版打印任务，请先在后台核对并安排补打，勿重复入库");
  return api.jobAction(job, "reprint", { labelId, reason });
}
