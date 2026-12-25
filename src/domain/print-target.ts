import type { PrintTarget, Warehouse } from "./types";

export function targetLabel(target: PrintTarget) {
  const queue = target.queueName && target.queueName !== target.printerName ? "（" + target.queueName + "）" : "";
  return [target.hostName, (target.printerName || target.queueName) + queue, target.online ? "在线" : "离线"].filter(Boolean).join(" · ");
}
export function targetsFor(rows: PrintTarget[], warehouseType: Warehouse) {
  if (!Array.isArray(rows) || rows.some(t => !t || t.warehouseType !== warehouseType ||
    typeof t.id !== "string" || !t.id || typeof t.available !== "boolean"))
    throw new Error("后台打印机列表异常，请刷新核对");
  return rows;
}
