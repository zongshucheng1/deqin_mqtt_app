import { originLabel } from "./warehouse";
import type { Direction, MaterialOrigin, Warehouse } from "./types";
import { shiftDate } from "./format";

export const periods = ["今日", "近7日", "本月", "全部日期", "自定义"] as const;
export type Period = (typeof periods)[number];
export const directions = [
  ["", "全部方向"],
  ["IN", "入库"],
  ["OUT", "出库"],
] as const;
export const statuses = [
  ["", "全部有效状态"],
  ["VALID", "已生效"],
  ["PENDING", "待审批"],
  ["REJECTED", "申请已驳回"],
] as const;

export interface StatisticsFilter {
  materialOrigin: MaterialOrigin | "";
  warehouseType: Warehouse | "";
  warehouseId: string;
  period: Period;
  startDate: string;
  endDate: string;
  direction: Direction | "";
  actorId: string;
  actorName: string;
  status: string;
  filters: Record<string, string>;
  modes: Record<string, string>;
}

export function defaultFilter(
  warehouseType: Warehouse | "" = "",
): StatisticsFilter {
  return {
    warehouseType,
    materialOrigin: "",
    warehouseId: "",
    period: "近7日",
    startDate: "",
    endDate: "",
    direction: "",
    actorId: "",
    actorName: "",
    status: "",
    filters: {},
    modes: {},
  };
}

export function copyFilter(f: StatisticsFilter): StatisticsFilter {
  return { ...f, filters: { ...f.filters }, modes: { ...f.modes } };
}

type Field = [key: string, label: string, direction?: Direction];
const board: Field[] = [
  ["purchaseSupplierName", "外购供应商"],
  ["supplierBatchNo", "供应商批号"],
  ["boardAttribute", "板材属性"],
  ["lengthMm", "长度（mm）"],
  ["widthMm", "宽度（mm）"],
  ["thicknessMm", "厚度（mm）"],
];
const wood: Field = ["woodSpeciesName", "原木种类"];
const moisture: Field = ["moisturePct", "含水率（%）"];
const machine: Field = ["machineNumber", "生产机号"];
const customer: Field = ["customerName", "客户名称", "OUT"];
const storageArea: Field = ["storageArea", "存放区域"];
const registry: Record<Warehouse, Field[]> = {
  RAW_WOOD: [
    wood,
    ["woodGrade", "原木等级"],
    ["dryness", "干湿度"],
    ["woodScalePct", "原木成数（%）"],
    ["lengthMm", "原木长度（mm）"],
    ["supplierName", "供应商"],
    storageArea,
    ["vehiclePlateNo", "进货车牌", "IN"],
    ["largeDiameterRatioPct", "大码比例（%）", "IN"],
    ["diameter14RatioPct", "14公分比例（%）", "IN"],
    ["unitPrice", "单价", "IN"],
    ["totalPrice", "总价", "IN"],
    ["destination", "目标旋切机", "OUT"],
  ],
  PEELING: [
    ...board,
    ["grade", "旋切等级"],
    ["customerCode", "客户代码"],
    ["machineNumber", "生产旋切机"],
    ["team", "班组"],
    moisture,
    ["issuerName", "开单员", "IN"],
    ["inspectorName", "质检员", "IN"],
    storageArea,
    ["destination", "目标烘干机", "OUT"],
  ],
  DRYING: [
    ...board,
    ["grade", "烘干等级"],
    ["customerCode", "客户代码"],
    ["densityRatio", "密度比"],
    ["machineNumber", "生产烘干线"],
    ["team", "班组"],
    ["boardInStatus", "进板状态"],
    ["qualityRatioPct", "质量比（%）"],
    moisture,
    storageArea,
    ["customerName", "成交客户", "OUT"],
  ],
  WOOD_CORE: [
    wood,
    machine,
    ["diameterMm", "木芯直径（mm）"],
    ["lengthMm", "木芯长度（mm）"],
    storageArea,
    customer,
  ],
  WHITE_BARK: [wood, machine, storageArea, customer],
};

const numbers = new Set([
  "lengthMm",
  "widthMm",
  "thicknessMm",
  "diameterMm",
  "moisturePct",
  "woodScalePct",
  "densityRatio",
  "largeDiameterRatioPct",
  "diameter14RatioPct",
  "qualityRatioPct",
  "unitPrice",
  "totalPrice",
]);
export function filterFields(f: StatisticsFilter, hasHistory = true) {
  return (f.warehouseType ? registry[f.warehouseType] : [])
    .filter(
      ([, , direction]) =>
        !direction ||
        (hasHistory && (!f.direction || direction === f.direction)),
    )
    .map(([key, label]) => ({ key, label, numeric: numbers.has(key) }));
}
export function filterDescription(f: StatisticsFilter) {
  const parts = [
    originLabel(f.materialOrigin),
    f.period === "自定义" ? [f.startDate, f.endDate].join(" 至 ") : "",
    directions.find(([value]) => value && value === f.direction)?.[1],
    f.actorName,
    f.filters.productionWorker && "生产人员 " + f.filters.productionWorker,
    statuses.find(([value]) => value && value === f.status)?.[1],
  ];
  for (const { key, label } of filterFields(f)) {
    if (f.filters[key])
      parts.push(
        label +
          (f.modes[key] === "text" ? "包含" : " ") +
          (f.modes[key] === "missing" && f.filters[key] === "__NULL__"
            ? "未登记"
            : f.filters[key]),
      );
  }
  return parts.filter(Boolean).join(" · ");
}

export function filterRange(
  f: StatisticsFilter,
  today: string,
): { startDate?: string; endDate?: string } {
  if (f.period === "全部日期" || !today) return {};
  if (f.period === "自定义")
    return { startDate: f.startDate, endDate: f.endDate };
  const startDate =
    f.period === "近7日"
      ? shiftDate(today, "日", -6)
      : f.period === "本月"
        ? today.slice(0, 8) + "01"
        : today;
  return { startDate, endDate: today };
}
