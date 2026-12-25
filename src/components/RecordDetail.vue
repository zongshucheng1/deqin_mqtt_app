<script setup lang="ts">
import { ref, computed, toRef, watch, onUnmounted } from "vue";
import { mandatoryUpdate } from "../services/update-gate";
import RecordSupplement, { createSupplementDraft, hasSupplementInput } from "./RecordSupplement.vue";
import StorageAreaMove from "./StorageAreaMove.vue";
import HelpButton from "./HelpButton.vue";
import PrintHelp from "./PrintHelp.vue";
import { useUpstreamScan } from "../composables/upstream-scan";
import AsyncState from "./AsyncState.vue";
import type { RecordItem, Label, PrintJob } from "../domain/types";
import {
  warehouse,
  originLabel,
  sourceLabels,
  labelRetiredAfterOutbound,
} from "../domain/warehouse";
import { hasPrintHelp, isWindowsQueueAccepted, printStatusText, printSubmissionText, printQueueObservationText, printQueueNoticeClass } from "../domain/print-display";
import { tallyDiameters, voidReasonError } from "../domain/forms";
import {
  recordDetailFields,
  detailValue,
  sourceChannel,
  codingModeLabel,
} from "../domain/record-display";
import {
  chineseDate,
  decimalText,
  timeText,
  factoryTimeZone,
} from "../domain/format";
import { api } from "../services/api";
import { gpCopyBlocked } from "../services/print-actions";
import { ApiError } from "../services/http";
import {
  pendingWrites,
  resolvePending,
  type PendingWrite,
} from "../services/journal";
import { requireSession, useSession } from "../stores/session";
import { go, confirm, toast, errorText } from "../composables/page";
import { useUnsavedExit } from "../composables/unsaved";
const props = defineProps<{ recordId: string; embedded?: boolean; active?: boolean; readOnlyRecord?: RecordItem }>();
const emit = defineEmits<{ (e: "voided", id: string): void }>();
const id = toRef(props, "recordId"),
  record = ref<RecordItem>(),
  label = ref<Label | null>(),
  labelError = ref(""),
  cloudPrint = ref<PrintJob>(),
  cloudPrintError = ref(""),
  printJobsLoaded = ref(false),
  recordScope = ref(""),
  recordTimezone = ref<string>(),
  operationError = ref(""),
  pendingLabelPrint = ref<PendingWrite>(),
  busy = ref(false),
  voidDialog = ref(false),
  reason = ref(""),
  session = useSession();
const canPrint = computed(() => {
  const current = record.value;
  return !props.readOnlyRecord && !!current && session.printTypes.includes(current.warehouseType) &&
    (!current.warehouseId || session.locations.some(w => w.id === current.warehouseId && w.actions?.includes("PRINT")));
});
const voidMode = ref<"DIRECT" | "REQUEST" | "NONE">("NONE");
const canVoid = computed(() => !props.readOnlyRecord && !!record.value && !record.value.voidFlag &&
  (voidMode.value === "DIRECT" || voidMode.value === "REQUEST"));
const supplementDraft = ref<ReturnType<typeof createSupplementDraft>>();
const supplement = ref<{ busy: boolean }>();
const supplementDirty = computed(() => hasSupplementInput(supplementDraft.value));
const voidDirty = computed(() => voidDialog.value && !!reason.value);
const dirty = computed(() => voidDirty.value || supplementDirty.value);
const editingBusy = computed(() => busy.value || !!supplement.value?.busy);
const visibleRecord = computed(
  () =>
    !!record.value &&
    !!recordScope.value &&
    recordScope.value === session.currentScope(),
);
const generatePrintBlockReason = computed(() => {
  if (!visibleRecord.value || loading.value) return "正在读取批次与标签状态";
  if (!session.worker) return "当前账号没有本工厂作业权限";
  if (record.value?.voidFlag) return "已作废批次不能生成打印标签";
  if (record.value && labelRetiredAfterOutbound(record.value)) return "该批次已出库，标签已停止打印";
  if (label.value === undefined || labelError.value)
    return "标签状态尚未读取成功，请刷新后再生成";
  if (!printJobsLoaded.value || cloudPrintError.value)
    return "打印任务尚未读取成功，请刷新后再生成";
  const job = cloudPrint.value;
  if (!job) return "";
  if (!session.manager || !session.can("inout:print:reprint") ||
      !session.locations.some(w => w.id === record.value?.warehouseId && w.actions?.includes("REPRINT")))
    return "当前账号没有本实体仓的补打权限";
  if (job.executionMode !== "PC_AGENT")
    return "请先在原打印设备核对历史任务，再安排电脑打印";
  if (job.status === "UNKNOWN" && job.verificationResult !== "NOT_PRINTED")
    return "原打印结果尚不明确，请先核对原任务";
  if (job.protocol === "GPRINTER_TSPL" && job.status === "UNKNOWN")
    return "已核验缺印，请在打印中心从原任务明确补打缺少的份数";
  if (gpCopyBlocked(job)) return "佳博打印机仍在处理原任务，请等待打印机确认";
  // A submitted PC job can remain SUBMITTED after the paper is printed. This
  // explicit new-version action creates an extra copy without changing its evidence.
  if (!["SUBMITTED", "COMPLETED", "CANCELLED", "FAILED", "UNKNOWN"].includes(job.status))
    return "原打印任务仍在处理中，请先查看打印任务";
  return "";
});
function syncPendingLabelPrint() {
  pendingLabelPrint.value = pendingWrites().find(
    (pending) =>
      pending.scope === session.currentScope() &&
      pending.operation === "label-print:" + id.value,
  );
}
function recordTime(value?: string | number, format?: "YYYY/MM/DD HH:mm" | "YYYY/MM/DD HH:mm:ss") {
  if (value == null) return "未提供";
  // The timezone was validated with this exact factory response, not a transient global login state.
  return recordTimezone.value
    ? timeText(value, recordTimezone.value, format)
    : "工厂时区尚未读取";
}
const exit = useUnsavedExit(voidDirty, editingBusy, { route: false });
async function closeEditing() {
  if (!(await exit.allowLeave())) return;
  voidDialog.value = false;
  reason.value = "";
  exit.reset();
}
const loading = ref(false),
  error = ref("");
let supplementIdentity = "";
function canSupplement(item: RecordItem) {
  return !props.readOnlyRecord && !item.voidFlag && !session.statisticsOnly &&
    ["PEELING", "DRYING"].includes(item.warehouseType) &&
    ((session.manager && String(item.detail.dutyReviewRequired) === "true") || session.locations.some(w => w.id === item.warehouseId && w.warehouseType === item.warehouseType && w.actions?.includes("IN")));
}
const supplementScan = useUpstreamScan(() => {
  const item = record.value, draft = supplementDraft.value;
  if (!item || !draft?.open || loading.value || error.value || !visibleRecord.value ||
      props.active === false || item.id !== id.value || !canSupplement(item) ||
      !["PEELING", "DRYING"].includes(item.warehouseType) || item.detail.materialOrigin === "PURCHASE" || item.detail.upstreamRecordId) return;
  return { scope: recordScope.value, warehouse: item.warehouseType, deviceId: String(item.detail.deviceId || ""), draft };
}, api.resolveUpstream, value => { if (supplementDraft.value) supplementDraft.value.upstream = value; });
function discardSupplement() {
  supplementScan.cancel();
  supplementDraft.value = undefined;
  supplementIdentity = "";
}
const leaveSupplement = useUnsavedExit(supplementDirty, editingBusy, { route: false });
async function openVoid() {
  const row = record.value, scope = recordScope.value;
  if (!row || !canVoid.value || !(await leaveSupplement.allowLeave())) return;
  leaveSupplement.reset();
  if (scope !== session.currentScope() || row !== record.value || !canVoid.value) return;
  if (supplementDirty.value) {
    discardSupplement();
    prepareSupplement(row, scope);
  }
  voidDialog.value = true;
  reason.value = "";
  operationError.value = "";
  exit.reset();
}
function prepareSupplement(item: RecordItem, scope: string) {
  if (!canSupplement(item)) { discardSupplement(); return; }
  const key = JSON.stringify([scope, item.id, item.version, item.warehouseId, item.warehouseType, item.detail.deviceId, session.manager]);
  if (key !== supplementIdentity) {
    supplementScan.cancel();
    supplementDraft.value = createSupplementDraft();
    supplementIdentity = key;
  } else if (item.detail.upstreamRecordId && supplementDraft.value) {
    supplementScan.cancel();
    supplementDraft.value.upstream = "";
  }
}
function supplementSaved() {
  discardSupplement();
  void refresh();
}
watch(() => session.ready && !!record.value && (!visibleRecord.value || !canSupplement(record.value)), denied => {
  if (denied) discardSupplement();
});
let generation = 0;
let statusTimer: ReturnType<typeof setTimeout> | undefined;
let statusReadRunning = false, statusGeneration = 0, statusReadFailures = 0, disposed = false;
const canRefreshStatus = computed(() =>
  canPrint.value && props.active !== false && visibleRecord.value && !!id.value &&
  !loading.value && !busy.value && !voidDialog.value && !record.value?.voidFlag,
);
function stopStatusRefresh() {
  statusGeneration++;
  if (statusTimer !== undefined) clearTimeout(statusTimer);
  statusTimer = undefined;
}
function scheduleStatusRefresh() {
  if (disposed || !canRefreshStatus.value || statusReadRunning || statusTimer !== undefined) return;
  const processing = ["PENDING", "GENERATING"].includes(label.value?.status || "") ||
    ["WAITING_LABEL", "QUEUED", "WAITING_PRINTER", "PREPARING", "SENDING"].includes(cloudPrint.value?.status || "");
  const delay = statusReadFailures > 0 ? Math.min(30000, statusReadFailures * 15000) : processing ? 3000 : 15000;
  statusTimer = setTimeout(() => {
    statusTimer = undefined;
    void refreshStatus();
  }, delay);
}
async function refreshStatus() {
  if (disposed || !canRefreshStatus.value || statusReadRunning) return;
  statusReadRunning = true;
  const ticket = statusGeneration, recordGeneration = generation,
    requestedId = id.value, scope = session.currentScope();
  const current = () => !disposed && canRefreshStatus.value &&
    ticket === statusGeneration && recordGeneration === generation &&
    requestedId === id.value && scope === session.currentScope();
  try {
    // Only read these two states: do not reload the record, clear a form or submit printing.
    const [latest, jobs] = await Promise.allSettled([
      api.latestLabel(requestedId),
      api.jobs({ recordId: requestedId, pageSize: 1 }),
    ]);
    if (!current()) return;
    const labelMissing = latest.status === "rejected" &&
      latest.reason instanceof ApiError && String(latest.reason.code) === "404";
    statusReadFailures = (latest.status === "rejected" && !labelMissing) || jobs.status === "rejected"
      ? statusReadFailures + 1 : 0;
    if (latest.status === "fulfilled") {
      label.value = latest.value;
      labelError.value = "";
    } else if (labelMissing) {
      label.value = null;
      labelError.value = "";
    } else {
      // Keep the last visible result but block actions until its state is known again.
      labelError.value = errorText(latest.reason);
    }
    if (jobs.status === "fulfilled") {
      cloudPrint.value = jobs.value.rows[0];
      printJobsLoaded.value = true;
      cloudPrintError.value = "";
    } else cloudPrintError.value = errorText(jobs.reason);
  } finally {
    statusReadRunning = false;
    scheduleStatusRefresh();
  }
}
// Synchronous invalidation also rejects a read started before a confirmation/write,
// even if it arrives after that operation has already finished.
watch([canRefreshStatus, id, () => session.currentScope()], () => {
  stopStatusRefresh();
  statusReadFailures = 0;
  scheduleStatusRefresh();
}, { immediate: true, flush: "sync" });
async function refresh() {
  const ticket = ++generation,
    requestedId = id.value;
  loading.value = true;
  error.value = "";
  operationError.value = "";
  voidMode.value = "NONE";
  labelError.value = "";
  cloudPrint.value = undefined;
  cloudPrintError.value = "";
  printJobsLoaded.value = false;
  record.value = undefined;
  label.value = undefined;
  recordScope.value = "";
  recordTimezone.value = undefined;
  voidDialog.value = false;
  reason.value = "";
  try {
    if (!requestedId) throw new Error("缺少批次编号");
    if (props.readOnlyRecord) {
      recordScope.value = session.currentScope();
      recordTimezone.value = factoryTimeZone(session.factory?.timezone);
      record.value = props.readOnlyRecord;
      return;
    }
    if (!(await requireSession())) {
      if (ticket === generation) discardSupplement();
      return;
    }
    const scope = session.currentScope(),
      factoryId = session.factoryId;
    syncPendingLabelPrint();
    const timezone = factoryTimeZone(session.factory?.timezone);
    const current = () =>
      ticket === generation &&
      scope === session.currentScope() &&
      requestedId === id.value;
    const data = await api.record(requestedId);
    if (!current()) return;
    if (!session.warehouseTypes.includes(data.warehouseType)) throw new Error("该批次不属于当前授权仓库");
    if (data.factoryId !== factoryId)
      throw new Error("批次所属工厂与当前工厂不一致，请重新读取");
    recordScope.value = scope;
    recordTimezone.value = timezone;
    record.value = data;
    prepareSupplement(data, scope);
    if (!session.statisticsOnly && !data.voidFlag && session.locations.some(w => w.id === data.warehouseId && w.actions?.includes("VOID_IN"))) {
      const eligible = await api.voidEligibility(data.id);
      if (!current()) return;
      voidMode.value = eligible.mode;
    }
    if (!canPrint.value) return;
    try {
      const currentLabel = await api.latestLabel(requestedId);
      if (current()) label.value = currentLabel;
    } catch (e) {
      if (current()) {
        label.value = null;
        labelError.value =
          e instanceof ApiError && String(e.code) === "404" ? "" : errorText(e);
      }
    }
    try {
      const jobs = await api.jobs({ recordId: requestedId, pageSize: 1 });
      if (current()) {
        cloudPrint.value = jobs.rows[0];
        printJobsLoaded.value = true;
      }
    } catch (e) {
      if (current()) cloudPrintError.value = errorText(e);
    }
  } catch (e) {
    if (ticket === generation) { discardSupplement(); error.value = errorText(e); }
  } finally {
    if (ticket === generation) loading.value = false;
  }
}
watch([id, () => props.readOnlyRecord], () => {
  discardSupplement();
  void refresh();
}, { immediate: true });
watch(
  () => session.currentScope(),
  (scope) => {
    if (scope && recordScope.value && scope !== recordScope.value)
      void refresh();
  },
);
onUnmounted(() => {
  disposed = true;
  stopStatusRefresh();
  generation++;
});
defineExpose({ refresh, dirty, busy: editingBusy, editing: voidDialog, closeEditing });
function recordFieldText(item: RecordItem, key: string) {
  const values = item.detail;
  if (key === "materialOrigin") return originLabel(values[key]) || "未提供";
  if (key === "workerName" && values.dutyReviewRequired) return "待管理员核验";
  if (key === "emergencyStatus") return ({
    NONE: "正常", PENDING: "应急入库待核对", MATCHED: "已匹配设备记录", SEPARATE: "已确认为独立批次",
  } as Record<string,string>)[String(values[key])] || "未提供";
  if (key === "storageArea" || key === "inboundAreaName" || key === "outboundAreaName")
    return values[key] || "未分区";
  if (key === "traceStatus") {
    const status = String(values[key] || "");
    return ({ COMPLETE:"来源已确认", PENDING:"来源待核对" } as Record<string,string>)[status] || detailValue(status);
  }
  if (key === "woodSpeciesCode") return detailValue(values.woodSpeciesName || session.production?.woodSpecies.find(s => s.value === values[key])?.label || values[key]);
  const targetIds: unknown = values[key];
  if (key === "targetDeviceIds" && Array.isArray(targetIds)) return targetIds.map(id => session.production?.targetDevices.find(d => d.id === String(id))?.name || String(id)).join("、") || "未提供";
  return detailValue(values[key]);
}
const fields = computed(() => {
  const batch = record.value;
  if (!batch) return [];
  return recordDetailFields(batch.warehouseType, batch.detail.materialOrigin).filter(f =>
    (f.key !== "outboundAreaName" || batch.stockStatus === "OUTBOUND") &&
    (batch.warehouseType !== "RAW_WOOD" || !["deviceName", "workerName", "outboundWorkerName"].includes(f.key) || batch.detail[f.key] != null)
  );
});
const traceFields = computed(() => {
  const trace = record.value?.sourceTrace;
  return trace
    ? [
        { label: "来源设备ID", value: trace.deviceId },
        { label: "设备名称", value: trace.deviceName },
        { label: "来源主题", value: trace.sourceTopic },
        { label: "来源事件键", value: trace.sourceEventKey },
        {
          label: "服务器接收时间",
          value: recordTime(trace.receivedAtMs),
        },
        { label: "采集规则ID", value: trace.ruleId },
        { label: "事件规则版本", value: trace.ruleRevision },
        {
          label: "事件类型",
          value: {
            AUTO_INBOUND: "自动入库",
            MANUAL_CODE: "设备人工打码",
            VOID: "设备作废",
          }[trace.eventType],
        },
        { label: "触发字段", value: trace.triggerField },
        { label: "原始数量字段", value: trace.quantityField },
        {
          label: "数量换算",
          value:
            trace.quantityDivisor == null
              ? null
              : "原始数量 ÷ " + trace.quantityDivisor,
        },
      ]
    : [];
});
async function regenerate() {
  if (busy.value || !visibleRecord.value) return;
  syncPendingLabelPrint();
  if (!pendingLabelPrint.value && generatePrintBlockReason.value) return;
  const scope = session.currentScope(),
    requestedId = id.value,
    ticket = generation,
    sourceLabelId = label.value?.id ?? null,
    pending = pendingLabelPrint.value;
  const current = () =>
    scope === session.currentScope() &&
    requestedId === id.value &&
    ticket === generation;
  // Guard the confirmation as well as the request so two taps cannot create two intents.
  busy.value = true;
  operationError.value = "";
  try {
    if (!(await confirm(
      pending ? "核对生成与打印结果" : "生成标签并打印",
      pending
        ? "按原请求核对标签和打印任务，结果未确认前不会另建新版本。继续？"
        : cloudPrint.value && (cloudPrint.value.status === "SUBMITTED" || isWindowsQueueAccepted(cloudPrint.value))
          ? "原任务已交给电脑打印队列，仍可能排队或出纸。本次将生成新版本，并额外打印一张二维码标签；原任务和入库记录保留。确认需要再打印一张？"
          : "为当前批次生成新的二维码标签版本，并交给工厂电脑打印一张。旧标签和打印记录保留，不新增入库。确认继续？",
    ))) return;
    if (!current()) return;
    if (!pending && (generatePrintBlockReason.value || sourceLabelId !== (label.value?.id ?? null))) return;
    const job = pending
      ? await resolvePending<PrintJob>(pending, () => session.currentScope())
      : await api.generateLabelAndPrint(requestedId, sourceLabelId);
    if (!current()) return;
    cloudPrint.value = job;
    cloudPrintError.value = "";
    printJobsLoaded.value = true;
    label.value = undefined;
    labelError.value = "";
    try {
      const latest = await api.latestLabel(requestedId);
      if (current()) label.value = latest;
    } catch (e) {
      if (current()) labelError.value = errorText(e);
    }
    if (current()) toast("已提交电脑打印，标签就绪后自动打印");
  } catch (e) {
    if (current()) operationError.value = errorText(e);
  } finally {
    syncPendingLabelPrint();
    busy.value = false;
  }
}
async function retryCurrentLabel() {
  if (busy.value || !label.value || labelError.value || !visibleRecord.value) return;
  const scope = session.currentScope(), requestedId = id.value,
    original = label.value, ticket = generation;
  const current = () => scope === session.currentScope() && requestedId === id.value && ticket === generation;
  busy.value = true;
  operationError.value = "";
  try {
    const retried = await api.retryLabel(requestedId, original);
    if (!current()) return;
    label.value = retried;
    labelError.value = "";
    try {
      const jobs = await api.jobs({ recordId: requestedId, pageSize: 1 });
      if (current()) {
        cloudPrint.value = jobs.rows[0];
        cloudPrintError.value = "";
        printJobsLoaded.value = true;
      }
    } catch (e) {
      if (current()) cloudPrintError.value = errorText(e);
    }
    if (current()) toast("已重试当前标签，原打印任务将在标签就绪后继续");
  } catch (e) {
    if (current()) operationError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function submitVoid() {
  const row = record.value, scope = recordScope.value, mode = voidMode.value;
  if (!row || !visibleRecord.value || !canVoid.value || mode === "NONE" || !voidDialog.value || editingBusy.value) return;
  operationError.value = voidReasonError(mode, reason.value, "请填写作废原因");
  if (operationError.value) return;
  const note = reason.value.trim();
  busy.value = true;
  try {
    const eligible = await api.voidEligibility(row.id);
    if (scope !== session.currentScope() || row !== record.value) return;
    if (eligible.mode !== mode) {
      voidMode.value = eligible.mode;
      voidDialog.value = canVoid.value;
      operationError.value = "作废资格已变化，请重新核对";
      return;
    }
    const updated = await api.voidMovement(row.id, undefined, note, row.version, mode);
    if (scope !== session.currentScope() || row !== record.value) return;
    toast(updated.status === "PENDING" ? "已提交作废申请" : "已作废本批记录");
    voidDialog.value = false;
    reason.value = "";
    voidMode.value = "NONE";
    emit("voided", row.id);
    if (!props.embedded) uni.redirectTo({ url: "/pages/records/index" });
  } catch (e) {
    operationError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
const operationLabels: Record<string, string> = {
  CHANGE_AREA: "整批换区",
  SUPPLEMENT: "补录",
  CREATE: "入库",
  OUTBOUND: "整批出库",
  DELETE: "删除",
  VOID: "作废",
  PRINT_RETRY: "重试打印",
  PRINT_CANCEL: "取消待发打印",
  PRINT_VERIFY: "核验打印结果",
};
</script>
<template>
  <view class="record-detail"
    ><AsyncState :loading="loading" :error="error" @retry="refresh"
      ><template v-if="record && visibleRecord"
        ><view class="panel hero"
          ><view class="row"
            ><text class="label">{{
              warehouse(record.warehouseType).name
            }}</text
            ><text
              class="tag"
              :class="{
                gray: record.stockStatus === 'OUTBOUND',
                red: record.voidFlag,
              }"
              >{{
                record.voidFlag
                  ? "已作废"
                  : record.stockStatus === "OUTBOUND"
                    ? "已出库"
                    : "在库"
              }}</text
            ></view
          ><view class="big-value"
            >{{
              decimalText(
                record.quantity,
                record.warehouseType === "WHITE_BARK" ? 3 : 0,
              )
            }}<text class="unit">{{
              warehouse(record.warehouseType).unit
            }}</text></view
          ><view class="record-meta safe-word">{{ record.recordNo }}</view
          ><view class="record-meta">{{
            sourceLabels[record.quantitySource]
          }}</view></view
        ><view class="panel"
          ><view class="form-heading">批次信息</view><view class="detail-row"><text>实体仓</text><text>{{ record.warehouseName || session.locations.find(w => w.id === record?.warehouseId)?.warehouseName || "历史仓库" }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">来源渠道</text
            ><text class="detail-value">{{
              sourceChannel(record.quantitySource, record.detail.operationSource)
            }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">数量来源</text
            ><text class="detail-value">{{
              sourceLabels[record.quantitySource] || "未提供"
            }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">打码方式</text
            ><text class="detail-value">{{
              codingModeLabel(record.codingMode)
            }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">业务日期</text
            ><text class="detail-value">{{
              record.businessAtMs != null ? recordTime(record.businessAtMs, "YYYY/MM/DD HH:mm") : chineseDate(record.recordDate)
            }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">登记时间</text
            ><text class="detail-value">{{
              recordTime(record.inboundAtMs)
            }}</text></view
          ><view v-if="record.outboundAtMs" class="detail-row"
            ><text class="detail-key">出库时间</text
            ><text class="detail-value">{{
              recordTime(record.outboundAtMs)
            }}</text></view
          ><view v-if="readOnlyRecord && record.detail.outboundNo" class="detail-row"><text class="detail-key">出库单号</text><text class="detail-value">{{ record.detail.outboundNo }}</text></view
          ><button v-if="!readOnlyRecord && session.locations.some(w=>w.id===record?.warehouseId && w.actions?.includes('HISTORY'))" class="link" @click="go('ledger','warehouse='+record.warehouseType+'&direction=OUT&recordId='+record.id)">查看历次出库单</button><view class="detail-row" v-for="field in fields" :key="field.key"
            ><text class="detail-key"
              >{{ field.label
              }}{{ field.unit ? " (" + field.unit + ")" : "" }}</text
            ><text class="detail-value">{{
              recordFieldText(record, field.key)
            }}</text></view
          ></view
        ><StorageAreaMove v-if="!readOnlyRecord && record.warehouseId"
          :key="record.id + '-' + record.version" :record="record" :live="active" :draft-pending="supplementDirty || editingBusy" @saved="refresh" />
        <view v-if="record.detail.dutyReviewRequired" class="notice amber">业务时间内无设备班次，生产人待管理员核验补录。</view>
        <RecordSupplement v-if="supplementDraft && canSupplement(record)" ref="supplement" :record="record" :live="active !== false" :draft="supplementDraft" :scanner="supplementScan" :can-edit="canSupplement" :key="record.id" @saved="supplementSaved" /><view v-if="record.warehouseType === 'RAW_WOOD'" class="panel"
          ><view class="form-heading">径级码单</view
          ><view class="tally-grid"
            ><view v-for="d in tallyDiameters" :key="d" class="detail-row"
              ><text class="detail-key">{{ d }} 公分</text
              ><text
                >{{ record.detail[`tally${d}cmCount`] || "0" }} 根</text
              ></view
            ></view
          ></view
        ><template v-if="canPrint"><view class="panel"
          ><view class="row"
            ><text class="form-heading" style="margin: 0">二维码与标签</text
            ><text
              v-if="label"
              class="tag"
              :class="{ amber: label.status !== 'READY' }"
              >{{
                {
                  READY: "已就绪",
                  FAILED: "生成失败",
                  PENDING: "待生成",
                  GENERATING: "生成中",
                  RECYCLED: label.fileOssId ? "等待回收图片" : "图片已回收",
                }[label.status]
              }}</text
            ></view
          ><view v-if="labelError" class="notice amber">{{ labelError }}</view
          ><view v-if="label?.errorMessage" class="notice amber">{{
            label.errorMessage
          }}</view
          ><button
            v-if="label?.status === 'FAILED' && !labelRetiredAfterOutbound(record)"
            class="secondary"
            :disabled="busy || !!labelError || mandatoryUpdate"
            @click="retryCurrentLabel"
          >
            重试当前标签版本</button
          ><view class="button-row"
            ><button class="secondary" @click="go('qr', 'id=' + record.id)">
              查看凭证</button
            ><button
              class="secondary"
              :disabled="busy || (!pendingLabelPrint && (mandatoryUpdate || !!generatePrintBlockReason))"
              :loading="busy"
              @click="regenerate"
            >
              {{
                pendingLabelPrint
                  ? "核对生成与打印结果"
                  : label?.templateCode === "PC_80"
                    ? "生成新版本并打印"
                    : "生成电脑标签并打印"
              }}
            </button></view
          ><view v-if="pendingLabelPrint" class="notice amber"
            >上次生成与打印结果尚未确认，请先核对原请求，避免重复打印。</view
          ><view v-else-if="generatePrintBlockReason" class="subtext"
            >{{ generatePrintBlockReason }}</view
          ></view
        ><view v-if="cloudPrint" class="panel device-print-result">
          <view class="form-heading help-heading">
            <text>{{ cloudPrint.executionMode !== "PC_AGENT" ? "历史终端打印任务" : "工厂标签打印" }}</text>
            <PrintHelp v-if="hasPrintHelp(cloudPrint)" :job="cloudPrint" />
          </view>
          <view class="notice">{{
            printStatusText(cloudPrint)
          }}</view>
          <view v-if="!hasPrintHelp(cloudPrint) || cloudPrint.lastError || printQueueNoticeClass(cloudPrint) === 'amber'" class="subtext safe-word">{{
            cloudPrint.printerName ||
            (cloudPrint.printerId ? "打印机 " + cloudPrint.printerId : "等待分配打印机")
          }}</view>
          <view v-if="!hasPrintHelp(cloudPrint) && (cloudPrint.protocol === 'GPRINTER_TSPL' || cloudPrint.status === 'SUBMITTED')" class="subtext">{{
            printSubmissionText(cloudPrint)
          }}</view>
          <view v-if="printQueueObservationText(cloudPrint)" class="notice" :class="printQueueNoticeClass(cloudPrint)">
            队列跟踪：{{ printQueueObservationText(cloudPrint) }}
          </view>
          <view v-if="cloudPrint.lastError" class="subtext">{{
            cloudPrint.lastError
          }}</view>
          <view
            v-if="cloudPrint.executionMode !== 'PC_AGENT'"
            class="notice amber"
            >保留此任务的历史和发送证据。APP
            不再执行手机打印，请先核对原任务，不会将它自动改投其他打印机。</view
          >
          <button
            class="secondary"
            @click="go('print', 'recordId=' + record.id)"
          >
            查看打印任务
          </button> </view
        ><view
          v-else-if="printJobsLoaded && !cloudPrintError"
          class="panel device-print-result"
        >
          <view class="form-heading help-heading">
            <text>本批次暂无打印任务</text>
            <HelpButton
              v-if="label?.status !== 'RECYCLED' && !generatePrintBlockReason && !pendingLabelPrint"
              title="首次打印说明"
              content="如需打印，请在上方生成新标签。后台将核对生产设备或入库账号的默认打印机。"
            />
          </view>
          <view v-if="label?.status === 'RECYCLED'" class="subtext">{{ record.stockStatus === "OUTBOUND" ? "下道工序可扫描纸质标签核对来源。" : "批次已恢复在库，可重新生成同码标签。" }}</view>
        </view
        ><view class="button-row"
          ><button
            class="secondary"
            :disabled="busy || loading"
            @click="refreshStatus"
          >
            刷新标签与打印状态</button
          ><button
            class="link"
            @click="go('printers', 'warehouse=' + record.warehouseType)"
          >
            工厂打印状态
          </button></view
        >
        <view v-if="cloudPrintError" class="notice amber"
          >打印状态暂未读取成功：{{
            cloudPrintError
          }}。可进入打印状态核对。</view></template
        ><view v-if="record.quantitySource !== 'APP_INPUT'" class="panel"
          ><view class="form-heading">机器采集追溯</view
          ><view class="detail-row"
            ><text class="detail-key">来源事件</text
            ><text class="detail-value mono">{{
              record.sourceEventId || "未提供"
            }}</text></view
          ><view class="detail-row"
            ><text class="detail-key">设备发生时间</text
            ><text class="detail-value">{{
              recordTime(record.deviceOccurredAtMs)
            }}</text></view
          ><view
            v-for="item in traceFields"
            :key="item.label"
            class="detail-row source-trace-row"
            ><text class="detail-key">{{ item.label }}</text
            ><text class="detail-value safe-word" selectable>{{
              detailValue(item.value)
            }}</text></view
          ><view v-if="!record.sourceTrace" class="subtext"
            >未提供更详细的采集证据</view
          ></view
        ><view v-if="record.operations?.length" class="panel"
          ><view class="form-heading">业务操作记录</view
          ><view
            v-for="operation in record.operations"
            :key="operation.id"
            class="detail-row operation-row"
            ><view class="operation-info"
              ><view style="font-size: 12px"
                >{{
                  operationLabels[operation.operation] || operation.operation
                }}
                ·
                {{
                  operation.actorName ||
                  (operation.actorUserId
                    ? "用户 " + operation.actorUserId
                    : "设备采集")
                }}</view
              ><view v-if="operation.reason" class="subtext">{{
                operation.reason
              }}</view></view
            ><text class="detail-value operation-time">{{
              recordTime(operation.occurredAtMs)
            }}</text></view
          ></view
        ><view v-if="operationError" class="error-box">{{
          operationError
        }}</view
        ><view v-if="!readOnlyRecord" class="button-row"
          ><button
            class="primary"
            v-if="session.outboundTypes.includes(record.warehouseType)"
            :disabled="mandatoryUpdate || record.stockStatus !== 'IN_STOCK' || !!record.voidFlag"
            @click="go('checkout', 'id=' + record.id)"
          >
            {{
              record.stockStatus === "OUTBOUND" ? "该批已出库" : "整批出库"
            }}</button
          ><button v-if="canPrint"
            class="secondary"
            @click="go('print', 'recordId=' + record.id)"
          >
            打印状态
          </button></view
        ><button
          v-if="canVoid"
          class="link"
          style="color: #ffadb0"
          @click="openVoid"
        >
          {{ voidMode === "REQUEST" ? "申请作废" : "作废入库单" }}
        </button></template
      ></AsyncState
    ><view v-if="voidDialog" class="modal-mask"
      ><view class="modal"
        ><view class="modal-title">{{ voidMode === "REQUEST" ? "申请作废本批记录" : "确认作废本批记录" }}</view
        ><view class="notice amber"
          >{{ voidMode === "REQUEST" ? "批准后回滚库存。待审批期间本单仍计入有效业务。" : "作废后本批退出有效库存与统计，保留原因及原单据。" }}</view
        ><view class="field"
          ><text class="field-label">{{ voidMode === "REQUEST" ? "作废原因 *" : "作废说明（选填）" }}</text
          ><view class="input-box">
            <textarea
              v-model="reason"
              :disabled="editingBusy"
              maxlength="500"
              auto-height
              placeholder="请输入作废原因"
            /></view></view
        ><view v-if="operationError" class="error-text">{{
          operationError
        }}</view
        ><view class="button-row"
          ><button class="secondary" :disabled="busy" @click="closeEditing">
            取消</button
          ><button
            class="danger"
            :disabled="busy"
            :loading="busy"
            @click="submitVoid"
          >
            {{ voidMode === "REQUEST" ? "提交申请" : "确认作废" }}
          </button></view
        ></view
      ></view
    ></view
  >
</template>
<style scoped>
.record-detail .operation-row {
  align-items: flex-start;
  flex-wrap: nowrap;
  gap: 10px;
}
.operation-info {
  flex: 1;
  min-width: 0;
  word-break: break-all;
}
.operation-time {
  flex-shrink: 0;
  white-space: nowrap;
  word-break: normal;
}
</style>
