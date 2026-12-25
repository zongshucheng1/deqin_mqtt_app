<script lang="ts">
export function createSupplementDraft() {
  return {
    open: false, duty: "", moisture: "", upstream: "", worker: "", reason: "", customerCode: "", densityRatio: "",
    purchaseSupplierName: "", supplierBatchNo: "",
    dimensions: { lengthMm: "", widthMm: "", thicknessMm: "" },
  };
}
// 班次由 AccountDuty 自动刷新，展开表单本身也不算编辑。
export function hasSupplementInput(draft?: ReturnType<typeof createSupplementDraft>) {
  if (!draft?.open) return false;
  return [
    draft.customerCode, draft.densityRatio, draft.moisture, draft.upstream,
    draft.worker, draft.reason, draft.purchaseSupplierName, draft.supplierBatchNo,
    ...Object.values(draft.dimensions),
  ].some(value => value !== "");
}
</script>
<script setup lang="ts">
import { ref, computed, onScopeDispose } from "vue";
import { workerOptions } from "../domain/production";

import { api } from "../services/api";
import type { RecordItem } from "../domain/types";
import { moistureField, customerCodeField, densityRatioField, supplierField, supplierBatchField, validateField } from "../domain/forms";
import { useSession } from "../stores/session";
import { errorText, confirm } from "../composables/page";
import FormField from "./FormField.vue";
import UpstreamField from "./UpstreamField.vue";
import type { UpstreamScanner } from "../composables/upstream-scan";
import AccountDuty from "./AccountDuty.vue";
const props = defineProps<{ record: RecordItem; live: boolean; draft: ReturnType<typeof createSupplementDraft>; scanner: UpstreamScanner; canEdit: (item: RecordItem) => boolean }>();
const emit = defineEmits<{ (e: "saved"): void }>();
const session = useSession(), error = ref(""), busy = ref(false);
defineExpose({ busy });
let disposed = false;
onScopeDispose(() => { disposed = true; });
const workers = computed(() => workerOptions(session.production?.workers));
const board = computed(() => ["PEELING","DRYING"].includes(props.record.warehouseType));
const machine = computed(() => board.value && props.record.quantitySource !== "APP_INPUT");
const missing = (key: string) => !String(props.record.detail[key] ?? "").trim();
const needCustomerCode = computed(() => board.value && missing("customerCode"));
const needDensity = computed(() => props.record.warehouseType === "DRYING" && missing("densityRatio"));
const sides = [{key:"lengthMm",label:"长度"}, {key:"widthMm",label:"宽度"}, {key:"thicknessMm",label:"厚度"}] as const;
const needSize = computed(() => board.value && sides.some(s => !Number(props.record.detail[s.key])));
const needMoisture = computed(() => board.value && missing("moisturePct"));
const purchase = computed(() => props.record.detail.materialOrigin === "PURCHASE");
const needSource = computed(() => board.value && !purchase.value && !props.record.detail.upstreamRecordId);
const needSupplier = computed(() => purchase.value && missing("purchaseSupplierName"));
const needSupplierBatch = computed(() => purchase.value && missing("supplierBatchNo"));
const reviewOnly = computed(() => !purchase.value && session.manager && String(props.record.detail.dutyReviewRequired) === "true");
const needWorker = computed(() => !purchase.value && session.manager && (machine.value || reviewOnly.value) && !props.record.detail.workerId);
async function save() {
  if (busy.value) return;
  const draft = props.draft, record = props.record, scope = session.currentScope();
  error.value = "";
  if (reviewOnly.value) {
    const worker = workers.value.find(w => w.id === draft.worker), reason = draft.reason.trim();
    if (!worker || !reason) { error.value = "请选择生产人并填写核验原因"; return; }
    busy.value = true;
    try {
      if (!await confirm("确认生产人", "本单产量将归 " + worker.displayName + "，不改变当前班次。")) return;
      if (disposed || !props.live || props.record !== record || scope !== session.currentScope() || !props.canEdit(record)) return;
      await api.supplement(record, { workerId: worker.id, reason });
      if (!disposed && scope === session.currentScope() && props.draft === draft && props.record === record) emit("saved");
    } catch (e) { error.value = errorText(e); } finally { busy.value = false; }
    return;
  }
  if (!props.live || !draft.duty) { error.value = "请先在本账号接班"; return; }
  const expectedDutyId = draft.duty;
  const hasSize = needSize.value && sides.some(s => !!draft.dimensions[s.key]);
  const sizePayload: Partial<typeof draft.dimensions> = {};
  if (hasSize) {
    for (const { key, label } of sides) {
      const value = String(record.detail[key] || draft.dimensions[key]).trim();
      if (!/^\d+(\.\d{1,3})?$/.test(value) || Number(value) <= 0) { error.value = "补录尺寸时请完整填写正数长宽厚，检查" + label; return; }
      sizePayload[key] = value;
    }
  }
  const moisture = needMoisture.value ? draft.moisture : "";
  const upstream = needSource.value ? draft.upstream.trim() : "";
  const worker = needWorker.value ? draft.worker : "";
  const customerCode = needCustomerCode.value ? draft.customerCode.trim() : "";
  const densityRatio = needDensity.value ? draft.densityRatio.trim() : "";
  const purchaseSupplierName = needSupplier.value ? draft.purchaseSupplierName.trim() : "";
  const supplierBatchNo = needSupplierBatch.value ? draft.supplierBatchNo.trim() : "";
  if (!purchaseSupplierName && !supplierBatchNo && !hasSize && !moisture && !upstream && !worker && !customerCode && !densityRatio) { error.value = "请填写补录内容"; return; }
  if (worker && !draft.reason.trim()) { error.value = "请填写补录工人原因"; return; }
  const invalid = validateField(supplierField, purchaseSupplierName) || validateField(supplierBatchField, supplierBatchNo) ||
    validateField(customerCodeField, customerCode) ||
    validateField(densityRatioField, densityRatio) || (moisture && validateField(moistureField, moisture));
  if (invalid) { error.value = invalid; return; }
  busy.value = true;
  try {
    if (!await confirm("确认补录", "将把所填信息补记至本批次并保留操作记录。")) return;
    if (disposed || props.draft !== draft || props.record !== record || scope !== session.currentScope()) return;
    if (!props.live || !props.canEdit(record) || draft.duty !== expectedDutyId) return;
    await api.supplement(record, {
      ...sizePayload,
      ...(purchaseSupplierName ? { purchaseSupplierName } : {}),
      ...(supplierBatchNo ? { supplierBatchNo } : {}),
      expectedDutyId,
      ...(customerCode ? { customerCode } : {}),
      ...(densityRatio ? { densityRatio } : {}),
      ...(moisture ? { moisturePct: moisture } : {}),
      ...(upstream ? { upstreamRecordNo: upstream } : {}),
      ...(worker ? { workerId: worker, reason: draft.reason.trim() } : {}),
    });
    if (!disposed && scope === session.currentScope() && props.draft === draft && props.record === record) emit("saved");
  } catch (e) { error.value = errorText(e); } finally { busy.value = false; }
}
</script>
<template>
  <view v-if="!record.voidFlag && (needSupplier || needSupplierBatch || needMoisture || needSource || needWorker || needSize || needCustomerCode || needDensity)" class="panel">
    <button class="secondary" v-if="!draft.open" @click="draft.open = true">{{ reviewOnly ? '核验生产人' : '补录批次信息' }}</button>
    <template v-else>
      <template v-if="!reviewOnly">
      <AccountDuty v-model="draft.duty" :warehouse="record.warehouseType" direction="IN" :disabled="busy" :live="live" />
      <FormField v-if="needSupplier" v-model="draft.purchaseSupplierName" :field="supplierField" :disabled="busy" />
      <FormField v-if="needSupplierBatch" v-model="draft.supplierBatchNo" :field="supplierBatchField" :disabled="busy" />
      <FormField v-if="needCustomerCode" v-model="draft.customerCode" :field="customerCodeField" :disabled="busy" />
      <FormField v-if="needDensity" v-model="draft.densityRatio" :field="densityRatioField" :disabled="busy" />
      <FormField v-if="needMoisture" v-model="draft.moisture" :field="{ ...moistureField, required: false }" :disabled="busy" />
      <UpstreamField v-if="needSource" v-model="draft.upstream" :scanner="scanner" :device-id="String(record.detail.deviceId || '')" :warehouse="record.warehouseType" />
      <template v-if="needSize">
        <view class="form-heading">板材尺寸</view>
        <view v-for="s in sides" :key="s.key">
          <view v-if="Number(record.detail[s.key])">{{ s.label }}　{{ record.detail[s.key] }} mm</view>
          <FormField v-else v-model="draft.dimensions[s.key]" :field="{ key:s.key, label:s.label, type:'decimal', unit:'mm' }" :disabled="busy" />
        </view>
      </template>
      </template>
      <template v-if="needWorker">
        <picker :range="workers" range-key="displayName" :disabled="busy" @change="draft.worker = workers[Number($event.detail.value)]?.id || ''"><view class="input-box">补录生产人　{{ workers.find(w => w.id === draft.worker)?.displayName || '请选择' }}</view></picker>
        <FormField v-if="draft.worker" v-model="draft.reason" :field="{ key:'reason', label:'补录原因', required:true, max:255 }" :disabled="busy" />
      </template>
      <view v-if="error" class="error-text">{{ error }}</view>
      <button class="primary" :disabled="busy || (!reviewOnly && !draft.duty)" @click="save">确认补录</button>
    </template>
  </view>
</template>
