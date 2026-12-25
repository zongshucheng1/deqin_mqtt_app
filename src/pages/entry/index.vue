<script setup lang="ts">
import { ref, computed, nextTick, onScopeDispose } from "vue";
import { canContinue, registerWork } from "../../services/update-gate";
import { onLoad, onShow, onHide, onBackPress } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AppArrow from "../../components/AppArrow.vue";
import AppIcon from "../../components/AppIcon.vue";
import FormField from "../../components/FormField.vue";
import HelpButton from "../../components/HelpButton.vue";
import {
  detailFields,
  entryFields,
  supplierField,
  supplierBatchField,
  initialEntry,
  tallyDiameters,
  validateEntry,
  rawLengthField,
  rawTallyError,
  moistureField,
  type Field,
} from "../../domain/forms";
import type { CreateRecord, StorageArea, Warehouse, StationDuty } from "../../domain/types";
import {
  warehouse,
  isWarehouse,
  isBoard,
  supportsProductionDevice,
} from "../../domain/warehouse";
import {
  businessToday,
  businessInstant,
  timeText,
  factoryTimeZone,
} from "../../domain/format";
import { requireSession, useSession } from "../../stores/session";
import { errorText, confirm, toast } from "../../composables/page";
import { usePageVisible } from "../../composables/page-visible";
import { usePageHelp } from "../../composables/page-help";
import { useUnsavedExit } from "../../composables/unsaved";
import { canonical } from "../../services/journal";
import { knownFieldError } from "../../composables/field-errors";
import { api } from "../../services/api";
import { applyEntryDefaults, prepareEntryDefaults, rawWoodMaterialKeys } from "../../services/entry-defaults";
import { submitInbound } from "../../services/inbound-print";
import { manualVolume } from "../../domain/production";
import UpstreamField from "../../components/UpstreamField.vue";
import { useUpstreamScan } from "../../composables/upstream-scan";
import AccountDuty from "../../components/AccountDuty.vue";
import PrinterPreference from "../../components/PrinterPreference.vue";
import DeviceDuty from "../../components/DeviceDuty.vue";
const pageVisible = usePageVisible();
const session = useSession(),
  kind = ref<Warehouse>("RAW_WOOD"),
  form = ref<CreateRecord>(initialEntry("RAW_WOOD", "")),
  factoryReady = ref(false),
  step = ref(1),
  busy = ref(false),
  error = ref(""),
  errors = ref<Record<string, string>>({}),
  scope = ref(""),
  baseline = ref(canonical(form.value)),
  initialClock = ref(""),
  businessClock = ref(""),
  initialInstant = ref(0),
  focusedField = ref(""),
  focusedTally = ref<number>();
const dirty = computed(
  () =>
    canonical(form.value) !== baseline.value ||
    businessClock.value !== initialClock.value,
);
const exit = useUnsavedExit(dirty, busy);
const entryWork = {
  kind: "entry" as const, scope: () => session.currentScope(),
  active: () => dirty.value || busy.value || step.value === 2, id: () => kind.value,
};
onScopeDispose(registerWork(entryWork));
const closeHelp = usePageHelp();
const info = computed(() => warehouse(kind.value));
const workDeviceId = ref("");
const devices = computed(() => (session.production?.devices || [])
  .filter(d => supportsProductionDevice(kind.value, d.warehouseType))
  .map(d => ({ id: d.id, label: [d.name, d.code].filter(Boolean).join(" · ") })));
const boards = computed(() => isBoard(kind.value));
const purchased = computed(() => form.value.materialOrigin === "PURCHASE");
const production = computed(() => form.value.materialOrigin === "PRODUCTION");
const fields = computed(() => entryFields(form.value));
const savingPrinter = ref(false);
async function selectOrigin(origin: "PRODUCTION" | "PURCHASE") {
  if (busy.value || savingChoice.value || savingPrinter.value || !boards.value || form.value.materialOrigin === origin) return;
  clearSource();
  form.value.materialOrigin = origin;
  errors.value = {};
  error.value = "";
  if (origin === "PURCHASE") {
    workDeviceId.value = "";
    delete form.value.detail.team;
    delete form.value.detail.boardInStatus;
  } else {
    delete form.value.purchaseSupplierName;
    delete form.value.supplierBatchNo;
    const id = session.preference(kind.value, "IN")?.defaultDeviceId;
    workDeviceId.value = devices.value.find(d => d.id === id)?.id || (devices.value.length === 1 ? devices.value[0].id : "");
  }
}
const deviceOptions = computed(() => boards.value ? devices.value : [{ id: "", label: "不指定设备" }, ...devices.value]);
const upstreamScan = useUpstreamScan(
  () => factoryReady.value && production.value ? {
    scope: session.currentScope(), deviceId: workDeviceId.value, warehouse: kind.value, draft: form.value,
  } : undefined,
  api.resolveUpstream, recordNo => { form.value.upstreamRecordNo = recordNo; },
);
const locationOptions = computed(() => session.inboundOptions(kind.value));
const operator = ref<StationDuty>();
const productionShift = ref<InstanceType<typeof DeviceDuty>>();
const historicalEntry = ref(false);
const selectedTime = computed(() => {
  if (!historicalEntry.value) return;
  try { return businessInstant(form.value.recordDate, businessClock.value, session.factory?.timezone); }
  catch { return NaN; }
});
function useCurrentTime() {
  historicalEntry.value = false;
  initialInstant.value = Math.floor(Date.now() / 60000) * 60000;
  form.value.recordDate = businessToday(session.factory?.timezone, initialInstant.value);
  businessClock.value = initialClock.value = timeText(initialInstant.value, session.factory?.timezone, "HH:mm");
}
const areas = ref<StorageArea[]>([]);
const areaOptions = computed(() => [{ id: "", areaName: "本单暂不分区" }, ...areas.value]);
const savingChoice = ref(false), choiceError = ref("");
const shift = ref<InstanceType<typeof AccountDuty>>();
const expectedDutyId = ref("");
const entryData = computed<CreateRecord>(() => ({
  ...form.value,
  deviceId: purchased.value ? undefined : workDeviceId.value || undefined,
  expectedDutyId: expectedDutyId.value,
  upstreamRecordNo: production.value ? form.value.upstreamRecordNo?.trim() || undefined : undefined,
  physicalStackKey: production.value ? form.value.physicalStackKey?.trim() || undefined : undefined,
}));
let choiceVersion = 0;
async function loadAreas(id: string, revision: number, keepSelection: boolean) {
  const [list, pref] = await Promise.all([api.storageAreas(id), api.areaPreference(id)]);
  if (choiceVersion !== revision || form.value.warehouseId !== id) return;
  areas.value = list.filter(a => a.warehouseId === id && Number(a.enabled) === 1);
  if (!keepSelection) {
    form.value.storageAreaId = areas.value.length === 1 ? areas.value[0].id :
      areas.value.find(a => a.id === pref.defaultAreaId)?.id;
  } else if (form.value.storageAreaId && !areas.value.some(a => a.id === form.value.storageAreaId)) {
    form.value.storageAreaId = undefined;
    choiceError.value = "原存放区域已停用，请重新选择区域或确认本单暂不分区。";
  }
}
async function loadChoices(fresh: boolean) {
  const revision = ++choiceVersion;
  savingChoice.value = true;
  choiceError.value = "";
  try {
    const pref = session.preference(kind.value, "IN");
    const prevDevice = workDeviceId.value;
    const preferred = fresh ? pref?.defaultDeviceId : prevDevice;
    workDeviceId.value = purchased.value ? "" : devices.value.find(d => d.id === preferred)?.id ||
      (fresh && production.value && devices.value.length === 1 ? devices.value[0].id : "");
    if (!fresh && prevDevice !== workDeviceId.value) clearSource();
    const old = form.value.warehouseId;
    const wanted = fresh ? pref?.defaultWarehouseId : old;
    const choices = locationOptions.value;
    const selected = choices.find(w => w.id === wanted) || (!wanted && choices.length === 1 ? choices[0] : undefined);
    form.value.warehouseId = selected?.id;
    if (fresh || old !== selected?.id) {
      areas.value = [];
      form.value.storageAreaId = undefined;
    }
    if (selected) await loadAreas(selected.id, revision, areas.value.length > 0);
  } catch (e) {
    if (revision === choiceVersion) choiceError.value = errorText(e);
  } finally {
    if (revision === choiceVersion) savingChoice.value = false;
  }
}
function clearSource() {
  upstreamScan.cancel();
  form.value.upstreamRecordNo = "";
  form.value.physicalStackKey = "";
}
async function saveChoice(field: "device" | "warehouse" | "area", index: number) {
  if (busy.value || savingChoice.value || savingPrinter.value) return;
  const revision = ++choiceVersion, scope = session.currentScope();
  const valid = () => revision === choiceVersion && scope === session.currentScope();
  savingChoice.value = true;
  choiceError.value = "";
  try {
    if (field === "area") {
      const area = areaOptions.value[index], id = form.value.warehouseId;
      if (!id || !area) return;
      if (area.id) await api.saveAreaPreference(id, area.id);
      if (valid()) {
        form.value.storageAreaId = area.id || undefined;
        delete errors.value.storageAreaId;
      }
      return;
    }
    const id = field === "device" ? deviceOptions.value[index]?.id : locationOptions.value[index]?.id;
    if (id == null) return;
    if (field === "warehouse" || production.value) {
      const pref = await api.saveWorkPreference({
        warehouseType: kind.value, direction: "IN",
        ...(field === "warehouse" ? { defaultWarehouseId: id } : { defaultDeviceId: id }),
      });
      if (!valid()) return;
      const previous = session.preference(kind.value, "IN");
      if (previous) Object.assign(previous, pref);
    }
    if (field === "device") {
      const changed = workDeviceId.value !== id;
      if (changed) clearSource();
      workDeviceId.value = id;
      if (production.value && changed) {
        await loadChoices(false);
        await nextTick();
        if (scope === session.currentScope() && workDeviceId.value === id && pageVisible.value)
          await productionShift.value?.offerTakeover();
      }
    } else {
      const changed = form.value.warehouseId !== id;
      form.value.warehouseId = id;
      if (changed) {
        areas.value = [];
        form.value.storageAreaId = undefined;
        delete errors.value.storageAreaId;
        await loadAreas(id, revision, false);
      }
    }
  } catch (e) {
    if (valid()) choiceError.value = errorText(e);
  } finally {
    if (valid()) savingChoice.value = false;
  }
}
const volume = computed(() => manualVolume(form.value.detail));
const materialKeys: Record<Warehouse, string[]> = {
  RAW_WOOD: rawWoodMaterialKeys,
  PEELING: ["boardAttribute", "lengthMm", "widthMm", "thicknessMm", "grade"],
  DRYING: [
    "boardAttribute",
    "lengthMm",
    "widthMm",
    "thicknessMm",
    "grade",
    "boardInStatus",
    "team",
  ],
  WOOD_CORE: ["woodSpeciesCode", "diameterMm", "lengthMm"],
  WHITE_BARK: ["woodSpeciesCode"],
};
const materialFields = computed(() =>
  materialKeys[kind.value].filter(key => fields.value.some(f => f.key === key)).map((key) => {
    const field = fields.value.find((f) => f.key === key)!;
    const choices =
      key === "woodSpeciesCode"
        ? session.production?.woodSpecies
        : field.choices;
    const wide =
      [
        "boardAttribute",
        "supplierName",
        "vehiclePlateNo",
      ].includes(key) ||
      (key === "lengthMm" && kind.value === "RAW_WOOD") ||
      (key === "woodSpeciesCode" && kind.value !== "RAW_WOOD");
    return { ...field, choices, wide };
  }),
);
const productionFields = computed(() =>
  fields.value.filter(
    (f) => !materialKeys[kind.value].includes(f.key),
  ),
);
onHide(() => {
  choiceVersion++;
  savingChoice.value = false;
  savingPrinter.value = false;
  factoryReady.value = false;
});
async function leaveEntry() {
  if (!(await exit.allowLeave())) return;
  if (getCurrentPages().length > 1) uni.navigateBack();
  else
    uni.redirectTo({ url: "/pages/warehouse/index?warehouse=" + kind.value });
}
function backWithinEntry() {
  if (busy.value) return;
  if (kind.value === "RAW_WOOD" && step.value === 2) {
    step.value = 1;
    return;
  }
  leaveEntry();
}
onBackPress(() => {
  if (closeHelp()) return true;
  if (exit.accepted) return false;
  if (busy.value) return true;
  if (kind.value === "RAW_WOOD" && step.value === 2) {
    step.value = 1;
    return true;
  }
  if (dirty.value) {
    leaveEntry();
    return true;
  }
  return false;
});
onLoad((query) => {
  if (isWarehouse(query?.warehouse)) kind.value = query!.warehouse;
  form.value = initialEntry(kind.value, "");
  baseline.value = canonical(form.value);
});
onShow(async () => {
  const discarded = exit.accepted;
  factoryReady.value = false;
  exit.reset();
  try {
    if (!(await requireSession())) { upstreamScan.cancel(); return; }
    if (!session.inboundTypes.includes(kind.value))
      throw new Error("当前岗位未授权办理本仓入库");
    if (
      !session.manager &&
      (session.workstation?.warehouse !== kind.value ||
        session.workstation.direction !== "IN")
    )
      throw new Error("请选择本库入库岗位");
    const factoryIdentity = JSON.stringify([
      session.currentScope(),
      factoryTimeZone(session.factory?.timezone),
      session.manager ? "MANAGE" : "OPERATOR",
    ]);
    if (discarded || !scope.value || scope.value !== factoryIdentity) {
      initialInstant.value = Math.floor(Date.now() / 60_000) * 60_000;
      form.value = initialEntry(
        kind.value,
        businessToday(session.factory?.timezone, initialInstant.value),
      );
      applyEntryDefaults(form.value, session.currentScope(), session.production?.woodSpecies);
      initialClock.value = businessClock.value = timeText(
        initialInstant.value,
        session.factory?.timezone,
        "HH:mm",
      );
      step.value = 1;
      expectedDutyId.value = "";
      operator.value = undefined;
      historicalEntry.value = false;
      areas.value = [];
      await loadChoices(true);
      baseline.value = canonical(form.value);
      errors.value = {};
      if (scope.value && scope.value !== factoryIdentity)
        toast("作业环境已变化，已清空临时输入");
    } else {
      await loadChoices(false);
    }
    scope.value = factoryIdentity;
    factoryReady.value = true;
  } catch (e) {
    upstreamScan.cancel();
    error.value = errorText(e);
  }
});
const qtyField = computed<Field>(() => ({
  key: "quantity",
  label:
    kind.value === "RAW_WOOD"
      ? "入库数量（木头根数）"
      : "入库数量（" + info.value.unit + "）",
  required: true,
  type: kind.value === "WHITE_BARK" ? "decimal" : "integer",
  unit: info.value.unit,
  scale: 3,
}));
const total = computed(() =>
  tallyDiameters
    .reduce((n, d) => {
      const s = String(form.value.detail[`tally${d}cmCount`] || "0");
      return n + (/^\d+$/.test(s) ? BigInt(s) : 0n);
    }, 0n)
    .toString(),
);
const invalidTally = computed(() =>
  rawTallyError(
    BigInt(total.value),
    form.value.quantity,
    form.value.detail.volumeLt6M3,
  ),
);
const tallyDifference = computed(() => {
  if (!/^\d+$/.test(form.value.quantity)) return null;
  const difference = BigInt(total.value) - BigInt(form.value.quantity);
  return (difference > 0n ? "+" : "") + difference.toString();
});
function focusTally(diameter: number) {
  focusedTally.value = diameter;
  const key = `tally${diameter}cmCount`;
  if (/^0+$/.test(String(form.value.detail[key]))) form.value.detail[key] = "";
}
async function locateFirstError() {
  const key = Object.keys(errors.value)[0];
  if (!key) return;
  if (!key.startsWith("tally")) step.value = 1;
  focusedField.value = "";
  await nextTick();
  const query = uni.createSelectorQuery();
  query.select("#field-" + key).boundingClientRect();
  query.selectViewport().scrollOffset(() => {});
  query.exec((results) => {
    const field = results[0],
      viewport = results[1];
    if (field)
      uni.pageScrollTo({
        scrollTop: Math.max(
          0,
          Number(field.top) + Number(viewport?.scrollTop || 0) - 110,
        ),
        duration: 150,
      });
    focusedField.value = key;
  });
}
function receiptErrors(includeTally: boolean) {
  const result = validateEntry(entryData.value, includeTally);
  if (!form.value.warehouseId || !locationOptions.value.some(w => w.id === form.value.warehouseId))
    result.warehouseId = "请选择本岗可用的入库仓";
  return result;
}
function next() {
  if (savingChoice.value || busy.value) return;
  errors.value = receiptErrors(false);
  error.value = "";
  if (Object.keys(errors.value).length) {
    error.value = "请检查标红的必填项和输入范围";
    locateFirstError();
    return;
  }
  focusedTally.value = undefined;
  step.value = 2;
  uni.pageScrollTo({ scrollTop: 0, duration: 150 });
}
async function submit() {
  if (!canContinue(entryWork)) return toast("请先完成 APP 更新");
  if (busy.value || savingChoice.value || savingPrinter.value || !factoryReady.value) return;
  errors.value = receiptErrors(true);
  error.value = "";
  if (Object.keys(errors.value).length) {
    error.value =
      "请检查标红的项目" +
      (errors.value.tally ? "，" + errors.value.tally : "");
    locateFirstError();
    return;
  }

  busy.value = true;
  try {
    const data: CreateRecord = JSON.parse(JSON.stringify(entryData.value));
    if (
      !data.warehouseId ||
      !locationOptions.value.some((w) => w.id === data.warehouseId)
    )
      throw new Error("请先选择本岗可用的入库仓");
    if (production.value && !data.physicalStackKey) {
      const openedScope = session.currentScope();
      if (!(await confirm("确认应急入库", "本单没有实物垛号，将作为应急单入库。请先核对本垛是否已经由设备入库，避免重复记账。"))) return;
      if (!factoryReady.value || openedScope !== session.currentScope() || expectedDutyId.value !== data.expectedDutyId) return;
    }
    const openedScope = session.currentScope();
    if (historicalEntry.value && !Number.isFinite(selectedTime.value)) throw new Error("请选择有效的本厂业务时间");
    data.businessAtMs = selectedTime.value ?? initialInstant.value;
    if (production.value) {
      if (!productionShift.value || !data.expectedDutyId) throw new Error("请先核对生产设备与班次");
      await shift.value?.refresh();
      await nextTick();
      if (!factoryReady.value || openedScope !== session.currentScope() || data.expectedDutyId !== expectedDutyId.value)
        throw new Error("请重新核对岗位班次");
      data.historicalEntry = historicalEntry.value;
      const result = await productionShift.value.verify(data.expectedDutyId);
      if (!result || openedScope !== session.currentScope() || !factoryReady.value ||
          data.deviceId !== workDeviceId.value || data.expectedDutyId !== expectedDutyId.value) return;
      Object.assign(data, result);
      if (!data.historicalEntry) delete data.businessAtMs;
    }
    if (purchased.value && !historicalEntry.value) delete data.businessAtMs;
    if (!data.recordNo) data.recordNo = undefined;
    if (kind.value === "RAW_WOOD") {
      data.detail.vehiclePlateNo = String(
        data.detail.vehiclePlateNo,
      ).toUpperCase();
      for (const diameter of tallyDiameters) {
        const key = `tally${diameter}cmCount`;
        data.detail[key] = String(data.detail[key] ?? "") || "0";
      }
    }
    const saveDefaults = prepareEntryDefaults(data, openedScope);
    const { record } = await submitInbound(data);
    saveDefaults?.();
    exit.saved();
    form.value = initialEntry(
      kind.value,
      businessToday(session.factory?.timezone),
    );
    step.value = 1;
    toast("入库成功，标签由后台分配给工厂电脑打印");
    uni.redirectTo({ url: "/pages/detail/index?id=" + record.id });
  } catch (e) {
    error.value = errorText(e);
    void shift.value?.refresh();
    void productionShift.value?.refresh();
    const fieldError = knownFieldError(e, [
      "quantity",
      "recordDate",
      "recordNo",
      "warehouseId", "storageAreaId", "physicalStackKey",
      "tally",
      "purchaseSupplierName",
      "supplierBatchNo",
      "deviceId",
      "expectedDutyId",
      "upstreamRecordNo",
      "moisturePct",
      ...detailFields[kind.value].map((field) => field.key),
      ...tallyDiameters.map((d) => `tally${d}cmCount`),
    ]);
    if (fieldError) {
      errors.value = { [fieldError.key]: fieldError.message };
      locateFirstError();
    }
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <AppShell
    :title="kind === 'RAW_WOOD' && step === 2 ? '原木径级码单' : '办理入库'"
    :subtitle="session.factory?.factoryName"
    back
    :nav="false"
    :back-handler="backWithinEntry"
    ><view v-if="!factoryReady && !error" class="subtext" role="status"
      >正在读取工厂授权与业务日期…</view
    >
    <template v-if="factoryReady">
      <view id="field-expectedDutyId">
        <AccountDuty ref="shift" v-model="expectedDutyId" @confirmed="operator = $event" :warehouse="kind" direction="IN" :live="pageVisible" :disabled="busy" />
      </view>
      <view v-if="kind === 'RAW_WOOD'" class="receipt-steps"
        ><text :class="{ chosen: step === 1 }">1　基础信息</text
        ><text :class="{ chosen: step === 2 }">2　径级码单</text></view
      >
      <view v-if="step === 1">
        <view class="panel">
          <view class="form-heading">入库信息</view>
          <view v-if="boards" class="field">
            <text class="field-label">物料来源</text>
            <view class="button-row">
              <button :class="production ? 'primary' : 'secondary'" :disabled="busy || savingChoice || savingPrinter" @click="selectOrigin('PRODUCTION')">自产代录</button>
              <button :class="purchased ? 'primary' : 'secondary'" :disabled="busy || savingChoice || savingPrinter" @click="selectOrigin('PURCHASE')">外购入库</button>
            </view>
          </view>
          <view v-if="kind !== 'RAW_WOOD' && !purchased" id="field-deviceId" class="field">
            <text class="field-label">{{ production ? "生产设备（必选）" : "参考设备（选填）" }}</text>
            <picker :disabled="busy || savingChoice || savingPrinter || !deviceOptions.length" :range="deviceOptions" range-key="label"
              :value="Math.max(0, deviceOptions.findIndex(d => d.id === workDeviceId))"
              aria-label="生产设备" @change="saveChoice('device', Number($event.detail.value))">
              <view class="input-box picker-value">
                {{ deviceOptions.find(d => d.id === workDeviceId)?.label || (devices.length ? "请选择生产设备" : "暂无启用的生产设备") }}
                <AppArrow />
              </view>
            </picker>
            <text v-if="errors.deviceId" class="error-text">{{ errors.deviceId }}</text>
          </view>
          <view id="field-warehouseId" class="field">
            <view class="field-label help-heading">
              <text>入库实体仓</text>
              <HelpButton
                title="入库默认设置说明"
                :content="(production ? '设备和仓库' : '仓库') + '选定后立即保存为本账号的默认设置。'"
              />
            </view>
            <picker :range="locationOptions" range-key="warehouseName" aria-label="入库实体仓"
              :disabled="busy || savingChoice || savingPrinter || !locationOptions.length"
              :value="Math.max(0, locationOptions.findIndex(w => w.id === form.warehouseId))"
              @change="saveChoice('warehouse', Number($event.detail.value))">
              <view class="input-box picker-value">
                {{ locationOptions.find(w => w.id === form.warehouseId)?.warehouseName ||
                  (locationOptions.length ? "选择实体仓" : "暂无可入库的实体仓") }}
                <AppArrow />
              </view>
            </picker>
            <view v-if="errors.warehouseId" class="error-text">{{ errors.warehouseId }}</view>
          </view>
          <view id="field-storageAreaId" class="field" :class="{ invalid: errors.storageAreaId }">
            <view class="field-label help-heading">
              <text>存放区域（选填）</text>
              <HelpButton
                v-if="areas.length"
                title="存放区域说明"
                content="选定区域后立即记住本仓偏好。暂不分区只影响本单。"
              />
            </view>
            <picker :range="areaOptions" range-key="areaName" aria-label="存放区域"
              :value="Math.max(0, areaOptions.findIndex(a => a.id === form.storageAreaId))"
              :disabled="busy || savingChoice || savingPrinter || !form.warehouseId || !areas.length"
              @change="saveChoice('area', Number($event.detail.value))">
              <view class="input-box picker-value">
                {{ areas.find(a => a.id === form.storageAreaId)?.areaName || "本单暂不分区" }}<AppArrow />
              </view>
            </picker>
            <text v-if="!areas.length && form.warehouseId && !savingChoice && !choiceError" class="subtext">本仓暂无启用的存放区域，可直接入库。</text>
            <text v-if="errors.storageAreaId" class="error-text">{{ errors.storageAreaId }}</text>
          </view>
          <PrinterPreference :kind="kind" :production="production" :device-id="workDeviceId"
            :disabled="busy || savingChoice" @saving="savingPrinter = $event" />
          <view v-if="choiceError" class="error-box">{{ choiceError }}
            <button class="link" :disabled="savingChoice" @click="loadChoices(false)">重新读取</button>
          </view>
          <view
            id="field-recordDate"
            class="field"
            :class="{ invalid: errors.recordDate }"
            ><text class="field-label">业务日期时间</text
            ><view class="input-box clock-row">
              <picker
                mode="date" :disabled="busy"
                :value="form.recordDate"
                aria-label="业务日期"
                @change="form.recordDate = String($event.detail.value); historicalEntry = true"
                >{{ form.recordDate.split("-").join("/") }}</picker
              ><picker
                mode="time" :disabled="busy"
                :value="businessClock"
                aria-label="业务时间"
                @change="businessClock = String($event.detail.value); historicalEntry = true"
                >{{ businessClock }}</picker
              ><AppIcon name="calendar" :size="16"
            /></view>
            <view v-if="production" class="subtext">{{ historicalEntry ? "按所选时间查询设备班次" : "正常入库以服务器提交时间为准" }}
              <button v-if="historicalEntry" class="link" :disabled="busy" @click="useCurrentTime">恢复当前时间</button>
            </view>
            <text v-if="errors.recordDate" class="error-text">{{
              errors.recordDate
            }}</text></view
          >
          <DeviceDuty v-if="production && workDeviceId && !Number.isNaN(selectedTime)" ref="productionShift"
            :warehouse="kind" :fixed-device-id="workDeviceId" :business-at-ms="selectedTime"
            :account="operator" entry :live="pageVisible" :disabled="busy || savingChoice" />
          <view v-if="boards && Number.isNaN(selectedTime)" class="error-text">请选择有效的本厂业务时间</view>
          <FormField
            v-model="form.quantity"
            :field="qtyField"
            :error="errors.quantity"
            :focused="focusedField === 'quantity'"
          />
        </view>
        <view class="panel"
          ><view class="form-heading">{{
            boards ? "板材信息" : info.short + "信息"
          }}</view>
          <view class="receipt-grid"
            ><FormField
                v-for="field in materialFields"
                :key="field.key"
                v-model="form.detail[field.key]"
                :field="field"
                :class="{ wide: field.wide }"
                :error="errors[field.key]"
                :focused="focusedField === field.key"
              /></view>
          <FormField
            v-if="boards"
            v-model="form.moisturePct!"
            :field="moistureField"
            :error="errors.moisturePct"
          />
        </view>
        <view v-if="kind === 'RAW_WOOD'" class="panel"
          ><view class="form-heading">方量与测量</view
          ><view class="receipt-grid"
            ><FormField
              v-for="field in detailFields.RAW_WOOD.filter((f) =>
                f.key.startsWith('volume'),
              )"
              :key="field.key"
              v-model="form.detail[field.key]"
              :field="field"
              :error="errors[field.key]"
          /></view>
          <view class="subtext">合计方量 {{ volume || "0" }} m³</view>
        </view>
        <view v-if="boards" class="panel">
          <view class="form-heading">{{ purchased ? "采购信息" : "生产信息" }}</view>
          <template v-if="purchased">
            <FormField v-model="form.purchaseSupplierName!" :field="supplierField" :error="errors.purchaseSupplierName" />
            <FormField v-model="form.supplierBatchNo!" :field="supplierBatchField" :error="errors.supplierBatchNo" />
          </template>
          <FormField v-else v-model="form.physicalStackKey!"
            :field="{key:'physicalStackKey', label:'实物垛号（选填）', max:128, placeholder:'填写设备实物垛号，留空将作为应急单'}"
            :error="errors.physicalStackKey" />
          <view class="receipt-grid"
            ><FormField
              v-for="field in productionFields"
              :key="field.key"
              v-model="form.detail[field.key]"
              :field="field"
              :error="errors[field.key]"
              :focused="focusedField === field.key"
              :class="{
                wide:
                  field.key !== 'issuerName' && field.key !== 'inspectorName',
              }"
          /></view>
          <UpstreamField
            v-if="production"
            :scanner="upstreamScan"
            v-model="form.upstreamRecordNo!"
            :device-id="workDeviceId"
            :warehouse="kind"
            :error="errors.upstreamRecordNo"
          />
        </view> </view
      ><view v-else
        ><view class="panel tally-summary"
          ><view class="row"
            ><text class="form-heading">基础信息</text
            ><button class="link" @click="step = 1">修改　›</button></view
          >
          <view class="detail-row"
            ><text>入库数量</text><b>{{ form.quantity }} 根</b></view
          ><view class="detail-row"
            ><text>原木长度</text><b>{{ form.detail.lengthMm }} mm</b></view
          >
          <view class="detail-row"
            ><text>供应商 / 车牌号</text
            ><b
              >{{ form.detail.supplierName }} ·
              {{ form.detail.vehiclePlateNo }}</b
            ></view
          ></view
        ><view id="field-tally" class="panel" :class="{ invalid: errors.tally }"
          ><view class="form-heading help-heading">
            <text>径级码单 · 公分</text>
            <HelpButton
              title="径级码单填写说明"
              content="六公分以下只填方量。该方量为零时，码单合计须等于入库总根数。"
            />
          </view>
          <view class="tally-grid"
            ><view
              v-for="d in tallyDiameters"
              :id="'field-tally' + d + 'cmCount'"
              :key="d"
              class="tally-cell"
              :class="{ invalid: errors['tally' + d + 'cmCount'] }"
              ><text>{{ d }} 公分</text
              ><input
                v-model="form.detail[`tally${d}cmCount`]"
                type="number"
                maxlength="10"
                :placeholder="focusedTally === d ? '' : '0'"
                :focus="focusedField === 'tally' + d + 'cmCount'"
                :aria-label="d + '公分根数'"
                @focus="focusTally(d)"
                @blur="focusedTally = undefined"
              /><view
                v-if="errors['tally' + d + 'cmCount']"
                class="error-text"
                >{{ errors["tally" + d + "cmCount"] }}</view
              ></view
            ></view
          ><view class="divider" /><view class="row"
            ><text>码单合计</text
            ><text class="record-value"
              >{{ total }}<text class="unit">根</text></text
            ></view
          ><view
            v-if="tallyDifference !== null"
            :class="invalidTally ? 'error-text' : 'subtext'"
            >与填写根数差额：{{ tallyDifference }} 根</view
          ><view class="error-text" v-if="errors.tally">{{ errors.tally }}</view
          ></view
        ></view
      ><view v-if="error" class="error-box">{{ error }}</view
      ><view class="button-row receipt-footer"
        ><button
          v-if="step === 2"
          class="secondary"
          :disabled="busy"
          @click="step = 1"
        >
          上一步</button
        ><button
          v-if="kind === 'RAW_WOOD' && step === 1"
          class="primary action-with-arrow"
          :disabled="!expectedDutyId || savingChoice || busy"
          @click="next"
        >
          <text>下一步 · 码单录入</text
          ><AppArrow
            direction="right"
            variant="plain"
            color="#023145"
          /></button
        ><button
          v-else
          class="primary"
          :loading="busy"
          :disabled="!canContinue(entryWork) || busy || !expectedDutyId || savingChoice || savingPrinter || (production && !productionShift?.canSubmit)"
          @click="submit"
        >
          确认入库
        </button></view
      ></template
    >
    <view v-else-if="error" class="error-box">{{ error }}</view></AppShell
  >
</template>
<style scoped>
.receipt-steps,
.receipt-grid,
.clock-row {
  display: flex;
  gap: 9px;
}
.receipt-steps {
  align-items: center;
  justify-content: space-between;
  background: #052a42;
  border: 1px solid #17506b;
  border-radius: 10px;
  padding: 8px 12px;
  margin-bottom: 12px;
  color: #91b5cc;
  font-size: 12px;
}
.receipt-steps .chosen {
  color: #71eaff;
  font-weight: 600;
}
.receipt-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 1px 10px;
}
.wide {
  grid-column: 1/-1;
}
.clock-row {
  align-items: center;
}
.clock-row picker:first-child {
  flex: 1;
}
.receipt-footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: #03243a;
  padding: 9px 16px calc(9px + env(safe-area-inset-bottom));
  z-index: 2;
  border-top: 1px solid #164b64;
}
.panel:last-child {
  margin-bottom: 75px;
}
.tally-summary .big-value {
  font-size: 27px;
}
.tally-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}
.tally-cell {
  display: block;
  background: transparent;
  border: 0;
  border-radius: 0;
  padding: 0;
  min-width: 0;
  font-size: 12px;
  color: #b0d8e9;
}
.tally-cell input {
  width: 100%;
  height: 40px;
  padding: 0 10px;
  border: 1px solid #22556d;
  background: #0a3147;
  color: #e9f7ff;
  border-radius: 9px;
  margin-top: 5px;
  text-align: left;
  font-size: 13px;
  box-sizing: border-box;
}
.panel {
  padding: 14px;
  margin-bottom: 12px;
}
.panel .form-heading {
  padding-left: 8px;
  border-left: 3px solid #33dfff;
  margin: 0 0 8px;
  line-height: 1.4;
}
.panel .detail-row {
  font-size: 12px;
  color: #91b5cc;
  border: none;
  min-height: 0;
  padding: 6px 0;
}
.detail-row b {
  color: #d7f5ff;
  font-weight: 550;
}
.receipt-grid {
  gap: 0 9px;
}
.panel :deep(.field) {
  margin: 0 0 11px;
}
.panel :deep(.input-box) {
  min-height: 40px;
  border-radius: 9px;
  font-size: 13px;
}
.panel :deep(.field-label) {
  margin: 0 0 5px;
}
.panel :deep(.field .subtext) {
  font-size: 11px;
}
.clock-row {
  justify-content: flex-start;
}
.clock-row picker:first-child {
  flex: 0 0 auto;
}
.clock-row :deep(image) {
  margin-left: auto;
}
.receipt-footer {
  margin: 0;
}
.tally-grid {
  gap: 9px;
}
.panel:last-child {
  margin-bottom: 65px;
}
</style>
