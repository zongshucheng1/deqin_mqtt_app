import { detailFields, type Field } from "./forms";
import type { RecordItem, Warehouse } from "./types";

/** Device-only business fields remain read-only and never become manual defaults. */
export function recordDetailFields(warehouse: Warehouse, origin?: unknown): Field[] {
  const fields: Field[] = [
    { key: "storageArea", label: "存放区域" },
    { key: "inboundAreaName", label: "入库时区域" },
    { key: "outboundAreaName", label: "出库时区域" },
    ...detailFields[warehouse], { key:"outboundWorkerName", label:"出库当班工人" }, { key: "deviceName", label: "生产设备" }, { key: "workerName", label: "生产人" }, { key: "operatorWorkerName", label: "入库操作人" }, { key: "operatorAccountName", label: "操作账号" },
  ];
  if (warehouse === "PEELING" || warehouse === "DRYING") fields.push({ key: "moisturePct", label: "含水率", unit: "%" });
  if (warehouse === "RAW_WOOD") fields.push({ key: "volumeM3", label: "合计方量", unit: "m³" });
  if (warehouse === "PEELING" || warehouse === "DRYING") fields.push({ key: "emergencyStatus", label: "应急单状态" });
  if (warehouse === "PEELING" || warehouse === "DRYING") fields.push({ key: "physicalStackKey", label: "设备实物垛号" }, { key: "rawRecordNo", label: "原木来源单号" }, { key: "upstreamRecordNo", label: "登记上游单号" }, { key: "traceStatus", label: "溯源状态" });
  if (warehouse === "DRYING") fields.push({ key: "peelingRecordNo", label: "旋切来源单号" }, { key: "batchNo", label: "设备批次号" }, { key:"outboundCustomerName", label:"成交客户" });
  if (warehouse === "RAW_WOOD" || warehouse === "PEELING") fields.push({ key:"targetDeviceIds", label:"出库目标设备" });
  if (warehouse === "WOOD_CORE" || warehouse === "WHITE_BARK") fields.push({ key: "outboundCustomerName", label: "出货客户" });
  if (origin) fields.unshift({ key: "materialOrigin", label: "物料来源" });
  if (origin === "PURCHASE") {
    fields.splice(1, 0, { key: "purchaseSupplierName", label: "供应商" }, { key: "supplierBatchNo", label: "供应商批号" });
    return fields.filter(f => !["team", "boardInStatus", "deviceName", "workerName", "emergencyStatus", "physicalStackKey",
      "upstreamRecordNo", "rawRecordNo", "peelingRecordNo", "batchNo", "traceStatus"].includes(f.key));
  }
  return fields;
}
export function detailValue(value: string | number | null | undefined): string {
  return value === null || value === undefined || value === ""
    ? "未提供"
    : String(value);
}
const operationLabels: Record<string, string> = {
  APP: "手机端", WEB: "网页端", SCREEN: "设备屏", EDGE: "边沿采集",
};
export function sourceChannel(source: RecordItem["quantitySource"], operationSource?: unknown): string {
  if (typeof operationSource === "string" && Object.prototype.hasOwnProperty.call(operationLabels, operationSource)) return operationLabels[operationSource];
  if (source === "APP_INPUT") return "APP";
  if (["AUTO_STACK", "MANUAL_CODE", "DEVICE_COUNT"].includes(source))
    return "设备采集";
  return "未提供";
}
export function codingModeLabel(mode: RecordItem["codingMode"]): string {
  return mode
    ? { NONE: "不涉及设备打码", AUTO: "设备自动打码", MANUAL: "设备人工打码" }[
        mode
      ] || "未提供"
    : "未提供";
}
