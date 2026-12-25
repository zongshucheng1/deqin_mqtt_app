import type { CreateRecord, Warehouse } from "./types";
import { validDate } from "./format";
import { isBoard } from "./warehouse";
export interface Field {
  key: string;
  label: string;
  required?: boolean;
  type?: "text" | "decimal" | "integer" | "select" | "combo";
  options?: string[];
  choices?: { value: string; label: string }[];
  max?: number;
  scale?: number;
  min?: string;
  maximum?: string;
  unit?: string;
  hint?: string;
  placeholder?: string;
}
const txt = (
  key: string,
  label: string,
  max = 100,
  required = true,
): Field => ({ key, label, max, required, type: "text" });
const dec = (
  key: string,
  label: string,
  scale: number,
  maximum: string,
  min = "0",
  unit = "",
): Field => ({
  key,
  label,
  type: "decimal",
  scale,
  maximum,
  min,
  unit,
  required: true,
});
const sel = (key: string, label: string, options: string[]): Field => ({
  key,
  label,
  type: "select",
  options,
  required: true,
});
const teamOptions = ["早", "中", "晚"];
export const tallyDiameters = Array.from({ length: 19 }, (_, i) => 6 + i * 2);
export const rawLengthField: Field = {
  ...dec("lengthMm", "原木长度", 3, "999999999.999", "0", "mm"),
  placeholder: "请输入长度，例如2600",
  hint: "同一批原木长度须一致，2600 mm = 2.6米。",
};
export const moistureField = dec("moisturePct", "含水率", 2, "100", "0", "%");
export function validSettingInteger(input: string) {
  return /^[0-9]{1,9}$/.test(input);
}
export function voidReasonError(mode: "DIRECT" | "REQUEST" | "NONE", reason: string, missing = "请填写申请理由") {
  if (mode !== "DIRECT" && mode !== "REQUEST") return "当前单据不可作废";
  if (mode === "REQUEST" && !reason.trim()) return missing;
  if (reason.trim().length > 500) return "作废说明或申请理由不能超过 500 字";
  return "";
}
export const woodGrades = ["A", "B", "C", "D"];
export const drynessOptions = ["干", "半干", "湿"];
export const woodScaleField = {
  ...dec("woodScalePct", "原木成数", 2, "100", "0", "%"),
  placeholder: "0 至 100",
};
export const customerCodeField = txt("customerCode", "客户代码", 32, false);
export const supplierField = txt("purchaseSupplierName", "供应商（选填）", 100, false);
export const supplierBatchField = txt("supplierBatchNo", "供应商批号（选填）", 64, false);
export const densityRatioField = {
  ...dec("densityRatio", "密度比", 6, "999999.999999"),
  required: false,
  placeholder: "正数，最多 6 位小数",
};
export const commonFields: Field[] = [
  txt("recordNo", "入库编号", 64),
  {
    key: "quantity",
    label: "入库数量",
    type: "integer",
    required: true,
    maximum: "999999999999999",
    min: "0",
  },
];
export const detailFields: Record<Warehouse, Field[]> = {
  RAW_WOOD: [
    rawLengthField,
    dec("volumeGe6M3", "六公分及以上方量", 6, "999999999999999999.999999", "0", "m³"),
    dec("volumeLt6M3", "六公分以下方量", 6, "999999999999999999.999999", "0", "m³"),
    { ...txt("woodSpeciesCode", "原木种类"), type: "select" },
    sel("woodGrade", "等级", woodGrades),
    sel("dryness", "干湿度", drynessOptions),
    txt("supplierName", "供应商"),
    txt("vehiclePlateNo", "车牌号", 30),
    woodScaleField,
    dec("largeDiameterRatioPct", "大码比例", 2, "100", "0", "%"),
    dec("diameter14RatioPct", "14公分比例", 2, "100", "0", "%"),
    {
      ...dec("unitPrice", "单价", 2, "9999999999.99"),
      hint: "沿用现场计价口径",
    },
    dec("totalPrice", "总价", 2, "999999999999.99"),
  ],
  PEELING: [
    customerCodeField,
    sel("team", "班组", teamOptions),
    dec("lengthMm", "长度", 3, "999999999.999", "0.000", "mm"),
    dec("widthMm", "宽度", 3, "999999999.999", "0.000", "mm"),
    dec("thicknessMm", "厚度", 3, "999999999.999", "0.000", "mm"),
    txt("issuerName", "开单员", 100, false),
    { ...txt("boardAttribute", "板材属性"), type: "combo", options: ["面板", "芯板", "背板"] },
    { ...txt("grade", "旋切等级", 64), type: "combo", options: ["A", "B", "C", "D"] },
    txt("inspectorName", "质检员", 100, false),
  ],
  DRYING: [
    customerCodeField,
    densityRatioField,
    { ...txt("boardAttribute", "板材属性"), type: "combo", options: ["面板", "芯板", "背板"] },
    {
      ...dec("lengthMm", "长度", 2, "99999999.99", "0.00", "mm"),
      hint: "人工规格1270mm",
    },
    {
      ...dec("widthMm", "宽度", 2, "99999999.99", "0.00", "mm"),
      hint: "人工规格630mm",
    },
    dec("thicknessMm", "厚度", 2, "99999999.99", "0.00", "mm"),
    {
      key: "qualityRatioPct",
      label: "质量比",
      type: "integer",
      required: true,
      min: "0",
      maximum: "100",
      unit: "%",
    },
    { ...txt("grade", "烘干等级", 64), type: "combo", options: ["A", "B", "C", "D"] },
    { ...txt("boardInStatus", "进板状态", 64), type: "combo", options: ["S", "H"] },
    sel("team", "班组", teamOptions),
  ],
  WOOD_CORE: [
    { ...txt("woodSpeciesCode", "原木种类"), type: "select" },
    dec("lengthMm", "木芯长度", 3, "999999999.999", "0.000", "mm"),
    dec("diameterMm", "木芯直径", 3, "999999999.999", "0.000", "mm"),
  ],
  WHITE_BARK: [{ ...txt("woodSpeciesCode", "原木种类"), type: "select" }],
};
export function decimalCompare(a: string, b: string): number {
  const normalize = (v: string) => {
    const [x, y = ""] = v.split(".");
    return [x.replace(/^0+(?=\d)/, ""), y];
  };
  const [x, y] = normalize(a),
    [u, v] = normalize(b);
  if (x.length !== u.length) return x.length - u.length;
  if (x !== u) return x > u ? 1 : -1;
  const n = Math.max(y.length, v.length);
  return y.padEnd(n, "0") === v.padEnd(n, "0")
    ? 0
    : y.padEnd(n, "0") > v.padEnd(n, "0")
      ? 1
      : -1;
}
export function validateField(field: Field, value: string): string | undefined {
  if (field === rawLengthField) {
    if (!value.trim()) return "请填写本批原木长度。";
    if (!/^\d+(?:\.\d+)?$/.test(value) || decimalCompare(value, "0") === 0)
      return "请输入大于0的数字，单位为毫米。";
    if ((value.split(".")[1] || "").length > 3)
      return "原木长度最多保留3位小数。";
  }
  if (!value.trim()) return field.required ? `请填写${field.label}` : undefined;
  if (field.type === "select" && ((field.options && !field.options.includes(value)) ||
    (field.choices && !field.choices.some(choice => choice.value === value))))
    return `请选择有效的${field.label}`;
  if (field.type === "integer" || field.type === "decimal") {
    const scale = field.type === "integer" ? 0 : field.scale || 0;
    if (field.key === "densityRatio" && !/^\d{1,6}(?:\.\d{1,6})?$/.test(value))
      return "密度比须为正数，整数和小数部分均最多6位";
    if (
      !(
        scale === 0 ? /^\d+$/ : new RegExp(`^\\d+(?:\\.\\d{1,${scale}})?$`)
      ).test(value)
    )
      return `${field.label}须为非负${scale ? `数字，最多${scale}位小数` : "整数"}`;
    if (field.maximum && decimalCompare(value, field.maximum) > 0)
      return `${field.label}超出允许范围`;
    const zeroAllowed =
      [
        "volumeGe6M3",
        "volumeLt6M3",
        "moisturePct",
        "woodScalePct",
        "largeDiameterRatioPct",
        "diameter14RatioPct",
        "unitPrice",
        "totalPrice",
        "qualityRatioPct",
      ].includes(field.key) || field.key.startsWith("tally");
    if (!zeroAllowed && decimalCompare(value, "0") === 0)
      return `${field.label}必须大于0`;
  } else if (field.max && value.length > field.max)
    return `${field.label}最多${field.max}字`;
  return undefined;
}
export function rawTallyError(total: bigint, quantity: string, smallVolume: unknown): string | undefined {
  if (!/^\d+$/.test(quantity)) return;
  const received = BigInt(quantity);
  if (total > received) return "码单合计不能超过入库总根数";
  if (total < received && !(Number(smallVolume) > 0))
    return "六公分以下方量为零时，码单合计须等于入库总根数";
}
export function entryFields(data: CreateRecord): Field[] {
  const fields = detailFields[data.warehouseType];
  if (data.materialOrigin !== "PURCHASE") return fields;
  return fields.filter(f => !["team", "boardInStatus"].includes(f.key))
    .map(f => f.key === "qualityRatioPct" ? { ...f, required: false } : f);
}
export function validateEntry(
  data: CreateRecord,
  includeTally = true,
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!data.expectedDutyId) errors.expectedDutyId = "请先接班并核对本账号的入库当班人";
  if (isBoard(data.warehouseType) && data.materialOrigin !== "PURCHASE" && !data.deviceId)
    errors.deviceId = "请选择本次入库的生产设备";
  if (data.materialOrigin === "PURCHASE") {
    for (const field of [supplierField, supplierBatchField]) {
      const e = validateField(field, field === supplierField ? data.purchaseSupplierName || "" : data.supplierBatchNo || "");
      if (e) errors[field.key] = e;
    }
  }
  if (!validDate(data.recordDate)) errors.recordDate = "请选择有效业务日期";
  if (!["RAW_WOOD", "PEELING", "DRYING"].includes(data.warehouseType) && data.recordNo?.trim()) {
    const e = validateField(commonFields[0], data.recordNo || "");
    if (e) errors.recordNo = e;
  }
  const q = {
    ...commonFields[1],
    type: data.warehouseType === "WHITE_BARK" ? "decimal" : "integer",
    scale: 3,
    maximum:
      data.warehouseType === "WHITE_BARK"
        ? "999999999.999"
        : commonFields[1].maximum,
  } as Field;
  const qe = validateField(q, data.quantity);
  if (qe) errors.quantity = qe;
  for (const f of entryFields(data)) {
    const e = validateField(f, String(data.detail[f.key] ?? ""));
    if (e) errors[f.key] = e;
  }
  if (isBoard(data.warehouseType)) {
    const e = validateField(moistureField, data.moisturePct || "");
    if (e) errors.moisturePct = e;
  }
  if (data.warehouseType === "RAW_WOOD" && ["volumeGe6M3", "volumeLt6M3"].every(k => decimalCompare(String(data.detail[k] || "0"), "0") === 0))
    errors.volumeGe6M3 = "两档方量合计须大于零";
  if (data.warehouseType === "RAW_WOOD" && includeTally) {
    let total = 0n;
    for (const diameter of tallyDiameters) {
      const key = `tally${diameter}cmCount`,
        value = String(data.detail[key] ?? "") || "0";
      if (!/^\d+$/.test(value) || decimalCompare(value, "2147483647") > 0)
        errors[key] = "各径级须为0至2147483647的整数";
      else total += BigInt(value);
    }
    const error = rawTallyError(total, data.quantity, data.detail.volumeLt6M3);
    if (error) errors.tally = error;
  }
  return errors;
}
export function initialEntry(
  warehouseType: Warehouse,
  date: string,
): CreateRecord {
  const detail: Record<string, string | number> = {};
  for (const f of detailFields[warehouseType]) detail[f.key] = "";
  if (warehouseType === "RAW_WOOD")
    tallyDiameters.forEach((d) => (detail[`tally${d}cmCount`] = ""));
  if (warehouseType === "DRYING") {
    detail.lengthMm = "1270";
    detail.widthMm = "630";
  }
  return {
    warehouseType,
    materialOrigin: isBoard(warehouseType) ? "PRODUCTION" : "GENERAL",
    recordDate: date,
    recordNo: "",
    quantity: "",
    detail,
  };
}
