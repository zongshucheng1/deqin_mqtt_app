import test from "node:test";
import assert from "node:assert/strict";
import { initialEntry, tallyDiameters } from "../src/domain/forms";
import { requestScope } from "../src/domain/scope";
import { applyEntryDefaults, prepareEntryDefaults } from "../src/services/entry-defaults";
import { sessionToken } from "../src/services/session-token";

const scope = requestScope("https://test.invalid", "tenant", "11", "32");
const species = [{ value: "PINE", label: "松木" }];
const material = {
  lengthMm: "2600", woodSpeciesCode: "PINE", woodGrade: "B", dryness: "半干",
  woodScalePct: "80.50", supplierName: "供应商甲", vehiclePlateNo: "鲁E12345",
  largeDiameterRatioPct: "0", diameter14RatioPct: "10", unitPrice: "820.00", totalPrice: "3280",
};

function setup() {
  const storage = new Map<string, unknown>();
  (globalThis as any).uni = {
    getStorageSync: (key: string) => storage.get(key),
    setStorageSync: (key: string, value: unknown) => storage.set(key, value),
    removeStorageSync: (key: string) => storage.delete(key),
  };
  sessionToken.set("first");
  const entry = initialEntry("RAW_WOOD", "2026-12-23");
  Object.assign(entry, { warehouseId: "99", storageAreaId: "201", expectedDutyId: "91", quantity: "19", businessAtMs: 123 });
  Object.assign(entry.detail, material, { volumeGe6M3: "2.1", volumeLt6M3: "0" });
  for (const d of tallyDiameters) entry.detail[`tally${d}cmCount`] = "1";
  return { storage, entry };
}

function nextEntry(identity = scope, choices = species) {
  const next = initialEntry("RAW_WOOD", "2026-12-24");
  applyEntryDefaults(next, identity, choices);
  return next;
}

test("原木新单只复用最近成功提交的原木信息，数量、方量、码单和已有仓区时间逻辑互不影响", () => {
  const { entry, storage } = setup();
  const save = prepareEntryDefaults(entry, scope)!;
  entry.detail.supplierName = "提交后编辑";
  save();
  assert.deepEqual(storage.get("dq.rawWoodDefaults"), { scope, detail: material });
  const expected = initialEntry("RAW_WOOD", "2026-12-24");
  Object.assign(expected.detail, material);
  assert.deepEqual(nextEntry(), expected);
  const draft = nextEntry();
  draft.detail.supplierName = "未成功提交";
  prepareEntryDefaults(draft, scope);
  assert.deepEqual(nextEntry(), expected);
  assert.deepEqual(nextEntry(scope, []).detail, { ...expected.detail, woodSpeciesCode: "" });
  const core = initialEntry("WOOD_CORE", "2026-12-24");
  applyEntryDefaults(core, scope, species);
  assert.deepEqual(core, initialEntry("WOOD_CORE", "2026-12-24"));
  assert.equal(prepareEntryDefaults(core, scope), undefined);
});

test("后端、企业、账号和工厂隔离，退出和重新登录后旧请求不能回写", () => {
  const { entry, storage } = setup();
  const save = prepareEntryDefaults(entry, scope)!;
  save();
  for (const other of [
    "", requestScope("https://other.invalid", "tenant", "11", "32"),
    requestScope("https://test.invalid", "other", "11", "32"),
    requestScope("https://test.invalid", "tenant", "12", "32"),
    requestScope("https://test.invalid", "tenant", "11", "33"),
  ]) assert.equal(nextEntry(other).detail.supplierName, "");
  sessionToken.clear();
  assert.equal(storage.has("dq.rawWoodDefaults"), false);
  sessionToken.set("second");
  save();
  assert.equal(nextEntry().detail.supplierName, "");
  prepareEntryDefaults(entry, scope)!();
  assert.equal(nextEntry().detail.supplierName, "供应商甲");
  sessionToken.set("third");
  assert.equal(storage.has("dq.rawWoodDefaults"), false);
  assert.equal(nextEntry().detail.supplierName, "");
});

test("默认值存储异常不影响入库和退出，也不回填旧价格", () => {
  const { entry, storage } = setup();
  prepareEntryDefaults(entry, scope)!();
  const fail = () => { throw new Error("storage unavailable"); };
  uni.setStorageSync = uni.removeStorageSync = fail;
  entry.detail.unitPrice = "900";
  prepareEntryDefaults(entry, scope)!();
  assert.equal(nextEntry().detail.unitPrice, "");
  // 模拟仅偏好清理失败，登录凭证本身仍可清除。
  uni.removeStorageSync = (key: string) => {
    if (key === "dq.rawWoodDefaults") fail();
    storage.delete(key);
  };
  sessionToken.clear();
  assert.equal(sessionToken.get(), "");
  assert.equal(nextEntry().detail.unitPrice, "");
});
