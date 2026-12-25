import type { Direction, EntityWarehouse, Warehouse, StationDuty } from "./types";
import { warehouse } from "./warehouse";
export type ProductionDevice = { defaultPrintConfigId?: string | null; id: string; name: string; code?:string; warehouseType: Warehouse };
export type WorkerOption = { id: string; name: string; code: string };
export type DictChoice = { value: string; label: string };
export interface ProductionContext {
  warehouseTypes: Warehouse[];
  devices: ProductionDevice[];
  workers: WorkerOption[];
  customers: { id: string; name: string }[];
  targetDevices: ProductionDevice[];
  woodSpecies: DictChoice[];
}
export interface Duty {
  warehouseId?: string;
  dutyId: string;
  workerId: string;
  workerName: string;
  workerNo?: string;
  startedAtMs: string | number;
}
export function currentStationDuty(value: StationDuty): Duty | null {
  return value.dutyId && value.workerId && value.workerName && value.startedAtMs != null
    ? { dutyId: value.dutyId, workerId: value.workerId, workerName: value.workerName, workerNo: value.workerNo, startedAtMs: value.startedAtMs }
    : null;
}

export function postName(type: Warehouse, direction: Direction) {
  return warehouse(type).short + (direction === "IN" ? "入库岗" : "出库岗");
}

export function occupiedPost(duty: StationDuty, type: Warehouse, direction: Direction) {
  if (!duty.dutyId || !duty.warehouseType || !duty.direction ||
      (duty.warehouseType === type && duty.direction === direction)) return;
  return {
    warehouse: duty.warehouseType,
    direction: duty.direction,
    label: postName(duty.warehouseType, duty.direction),
  };
}

export function productionDecision(duty: Duty | null, operatorId: string, history: boolean) {
  if (!duty) return history ? "REVIEW" : "START";
  if (duty.workerId !== operatorId) return "PROXY";
  return history ? "HISTORY" : "CURRENT";
}

export function customerDestination(id: string, name: string) {
  return id ? { customerId: id } : name.trim() ? { customerName: name.trim() } : {};
}

export function handoverDirections(
  location: EntityWarehouse,
  post: { warehouse: Warehouse; direction: Direction } | null,
): Direction[] {
  if (Number(location.enabled) !== 1 || !location.actions?.includes("SHIFT") ||
    (post && post.warehouse !== location.warehouseType)) return [];
  return (["IN", "OUT"] as const).filter(dir =>
    location.actions?.includes(dir) && (!post || post.direction === dir),
  );
}
export function manualVolume(detail: Record<string, unknown>): string | null {
  const parts = [detail.volumeGe6M3, detail.volumeLt6M3].map(v => String(v ?? ""));
  if (parts.some(v => !/^\d{1,18}(?:\.\d{1,6})?$/.test(v))) return null;
  const scale = Math.max(3, ...parts.map(v => v.split(".")[1]?.length || 0));
  const units = parts.map(v => {
    const [integer, decimal = ""] = v.split(".");
    return BigInt(integer + decimal.padEnd(scale, "0"));
  });
  const total = String(units[0] + units[1]).padStart(scale + 1, "0");
  return total.slice(0, -scale) + "." + total.slice(-scale);
}

export function workerOptions(workers: WorkerOption[] | undefined) {
  return (workers || []).map(w => ({ ...w, displayName: w.name + "（" + w.code + "）" }));
}
