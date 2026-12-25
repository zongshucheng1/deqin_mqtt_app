import type { DictChoice } from "../domain/production";
import type { CreateRecord } from "../domain/types";

// 仅沿用“原木信息”面板的字段，数量、两档方量和径级码单始终从空表开始。
export const rawWoodMaterialKeys = [
  "lengthMm",
  "woodSpeciesCode",
  "woodGrade",
  "dryness",
  "woodScalePct",
  "supplierName",
  "vehiclePlateNo",
  "largeDiameterRatioPct",
  "diameter14RatioPct",
  "unitPrice",
  "totalPrice",
];

const storageKey = "dq.rawWoodDefaults";
let revision = 0;
let canRestore = true;

export function clearEntryDefaults() {
  revision++;
  canRestore = false;
  try {
    uni.removeStorageSync(storageKey);
  } catch {
    // 清理录入偏好失败不能阻止退出登录。
  }
}

function materialValues(detail: CreateRecord["detail"]) {
  const values: CreateRecord["detail"] = {};
  for (const key of rawWoodMaterialKeys) {
    const value = detail[key];
    if (typeof value === "string" || typeof value === "number") values[key] = value;
  }
  return values;
}

export function applyEntryDefaults(entry: CreateRecord, scope: string, species: DictChoice[] = []) {
  if (entry.warehouseType !== "RAW_WOOD" || !scope || !canRestore) return;
  try {
    const saved = uni.getStorageSync(storageKey);
    if (saved?.scope !== scope || !saved.detail) return;
    const values = materialValues(saved.detail);
    if (!species.some(item => item.value === values.woodSpeciesCode)) delete values.woodSpeciesCode;
    Object.assign(entry.detail, values);
  } catch {
    // 本机偏好不可用时仍可手工填写。
  }
}

export function prepareEntryDefaults(entry: CreateRecord, scope: string) {
  if (entry.warehouseType !== "RAW_WOOD" || !scope) return;
  const login = revision;
  const detail = materialValues(entry.detail);
  return () => {
    // 即使重新登录的是同一账号，也不能接受上次登录发出的迟到响应。
    if (login !== revision) return;
    try {
      uni.setStorageSync(storageKey, { scope, detail });
      canRestore = true;
    } catch {
      // 入库已经成功，保存失败时避免下次误用更早的价格等信息。
      clearEntryDefaults();
    }
  };
}
