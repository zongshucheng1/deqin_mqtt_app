<script setup lang="ts">
import DeviceFilter from "../../components/DeviceFilter.vue";
import AppArrow from "../../components/AppArrow.vue";
import { ref, computed, onUnmounted } from "vue";
import { mandatoryUpdate, registerWork } from "../../services/update-gate";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import HelpButton from "../../components/HelpButton.vue";
import PrintHelp from "../../components/PrintHelp.vue";
import ReportRow from "../../components/ReportRow.vue";
import AppIcon from "../../components/AppIcon.vue";
import AsyncState from "../../components/AsyncState.vue";
import PeriodPicker from "../../components/PeriodPicker.vue";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";
import { useFactoryDate } from "../../composables/factory-date";
import { usePage, go, errorText, toast, confirm } from "../../composables/page";
import type { PrintJob, Warehouse } from "../../domain/types";
import { useUnsavedExit, useGuardedBack } from "../../composables/unsaved";
import {
  retryPrintJob,
  reprintJob,
  verifyPrintJob,
  gpCopyBlocked,
  gpConfirmedCopies,
  canVerifyJob,
  canConfirmPcNotPrinted,
} from "../../services/print-actions";
import {
  timeText,
  chineseDate,
  periodRange,
  type Period,
} from "../../domain/format";
import {
  printPaper,
  printCreatedAt,
  hasPrintHelp,
  printSubmissionText,
  gpCopyProgress,
  gpHardwareText,
  isWindowsQueueAccepted,
  printStatusText,
  printCompletionText,
  printQueueObservationText,
  printQueueNoticeClass,
  printNeedsAttention,
} from "../../domain/print-display";
import {
  warehouses,
  warehouse,
  printStatusLabels,
  originLabel,
} from "../../domain/warehouse";
const calendar = useFactoryDate();
const jobs = ref<PrintJob[]>([]),
  total = ref(0),
  page = ref(1),
  kind = ref<Warehouse | "">(""),
  recordId = ref(""),
  status = ref(""),
  period = ref<Period>("全部"),
  date = calendar.date,
  busy = ref(false),
  actionError = ref(""),
  selected = ref<PrintJob>(),
  dialog = ref<"verify" | "reprint" | "">(""),
  result = ref(""),
  queueCancelledAndNotPrinted = ref(false),
  confirmedCopies = ref(0),
  reason = ref(""),
  labelChoice = ref(""),
  latestLabelId = ref(""),
  filters = [
    ["", "全部状态"],
    ["WAITING_LABEL", "等待标签"],
    ["QUEUED", "排队"],
    ["WAITING_PRINTER", "等待打印机"],
    ["PREPARING", "准备中"],
    ["SENDING", "发送中"],
    ["SUBMITTED", "已提交，等待结果"],
    ["UNKNOWN", "待核验"],
    ["FAILED", "发送前失败"],
    ["COMPLETED", "已完成处理（含已提交打印）"],
    ["CANCELLED", "已取消"],
  ];
const deviceId = ref(""), warehouseId = ref("");
const opened = ref(""), waiting = ref(0), attention = ref(0), from = ref(""), to = ref("");
const openedJob = computed(()=>jobs.value.find(j=>j.id===opened.value));
const dateRange = computed(()=>from.value||to.value ? {startDate:from.value||undefined,endDate:to.value||undefined} : periodRange(period.value,date.value));
const waitingStates = ["WAITING_LABEL","QUEUED","WAITING_PRINTER"], attentionStates=["UNKNOWN","FAILED"];
const place = (job:PrintJob) => session.locations.find(w=>String(w.id)===String(job.warehouseId));
const canManageJob = (job:PrintJob) => session.manager && !!place(job)?.actions?.includes("REPRINT");
async function taskCounts(rows:PrintJob[], total:number, snapshot:Record<string,unknown>) {
  if(snapshot.status) return [waitingStates.includes(String(snapshot.status))?total:0, attentionStates.includes(String(snapshot.status))?total:0];
  if(rows.length===total) return [rows.filter(j=>waitingStates.includes(j.status)).length, rows.filter(j=>attentionStates.includes(j.status)).length];
  const counts=await Promise.all([...waitingStates,...attentionStates].map(status=>api.jobs({...snapshot,status,pageNum:1,pageSize:1}).then(r=>r.total)));
  return [counts[0]+counts[1]+counts[2],counts[3]+counts[4]];
}
const locations = computed(() => session.locations.filter(w => w.actions?.includes("PRINT") && (!kind.value || w.warehouseType === kind.value)));
const options = computed(() => [{ code: "", name: "全部授权仓库" }, ...warehouses.filter(w => session.printTypes.includes(w.code))]);
const filtersOpen = ref(false);
const filterCount = computed(
  () =>
    Number(!!kind.value) + Number(!!warehouseId.value) + Number(!!deviceId.value) +
    Number(!!status.value) +
    Number(period.value !== "全部" || !!from.value || !!to.value),
);
const filterSummary = computed(() => {
  const range = dateRange.value;
  const dates = !range.startDate
    ? "全部日期"
    : range.startDate === range.endDate
      ? chineseDate(range.startDate)
      : `${chineseDate(range.startDate)} — ${(range.endDate ? chineseDate(range.endDate) : "至今")}`;
  return [
    options.value.find((option) => option.code === kind.value)?.name,
    locations.value.find(w => w.id === warehouseId.value)?.warehouseName,
    deviceId.value ? session.production?.devices.find(d => d.id === deviceId.value)?.name || deviceId.value : "",
    filters.find(([value]) => value === status.value)?.[1],
    dates,
  ].filter(Boolean).join(" · ");
});
const emptyTitle = computed(() =>
  filterCount.value
    ? "没有符合筛选条件的任务"
    : recordId.value
      ? "本批次暂无打印任务"
      : "暂无打印任务",
);
const emptyDescription = computed(() =>
  filterCount.value
    ? `${recordId.value ? "当前批次下未找到匹配的任务。" : ""}试试调整仓库、任务状态或创建日期。`
    : recordId.value
      ? "前往批次详情查看或生成电脑标签，由后台分配到工厂电脑打印。"
      : "所有仓库的打印任务由后台统一分配，执行状态和核验记录会显示在这里。",
);
async function resetFilters() {
  kind.value = "";
  warehouseId.value = "";
  deviceId.value = "";
  status.value = "";
  period.value = "全部";
  from.value=""; to.value="";
  calendar.reset();
  await refresh();
}
async function viewAllTasks() {
  recordId.value = "";
  await resetFilters();
}
function startPrint() {
  if (filterCount.value) {
    resetFilters();
  } else if (recordId.value) {
    go("detail", "id=" + encodeURIComponent(recordId.value));
  } else {
    go("records");
  }
}
const historyOpen = ref(false),
  historyLoading = ref(false),
  historyError = ref(""),
  historyJob = ref<PrintJob>();
const phases: Record<string, string> = {
  BEFORE_SEND: "明确发送前",
  MAY_HAVE_SENT: "可能已经发送",
  ACCEPTED: "远端已接受",
  CONFIRMED: "有完成依据",
};
const historyOperations: Record<string, string> = {
  PRINT_RETRY: "重试原打印任务",
  PRINT_CANCEL: "取消待发任务",
  PRINT_VERIFY: "核验纸张结果",
};
let historyGeneration = 0;
onUnmounted(() => {
  historyGeneration++;
});
async function showHistory(job: PrintJob) {
  const generation = ++historyGeneration,
    scope = session.currentScope();
  historyOpen.value = true;
  historyLoading.value = true;
  historyError.value = "";
  historyJob.value = undefined;
  try {
    const detail = await api.job(job.id);
    if (generation === historyGeneration && scope === session.currentScope())
      historyJob.value = {
        ...job,
        ...detail,
        recordNo: detail.recordNo || job.recordNo,
        warehouseType: detail.warehouseType || job.warehouseType,
      };
  } catch (e) {
    if (generation === historyGeneration && scope === session.currentScope())
      historyError.value = errorText(e);
  } finally {
    if (generation === historyGeneration) historyLoading.value = false;
  }
}
onLoad((q) => {
  recordId.value = String(q?.recordId || "");
});
const session = useSession();
onUnmounted(registerWork({
  kind: "verify", scope: () => session.currentScope(), id: () => selected.value?.id || "",
  active: () => dialog.value === "verify" && !!selected.value,
}));
const dirty = computed(
  () =>
    !!dialog.value &&
    (!!reason.value ||
      !!result.value ||
      queueCancelledAndNotPrinted.value ||
      (dialog.value === "reprint" &&
        labelChoice.value !== selected.value?.labelId)),
);
const exit = useUnsavedExit(dirty, busy);
async function closeDialog() {
  if (!(await exit.allowLeave())) return;
  dialog.value = "";
  exit.reset();
}
const back = useGuardedBack(exit, dirty, busy, {
  isOpen: () => !!dialog.value || historyOpen.value || !!opened.value,
  close: async () => {
    if (historyOpen.value) {
      historyOpen.value = false;
      historyGeneration++;
    } else if(dialog.value) await closeDialog();
    else opened.value="";
  },
});
const gpMultiCopy = computed(() => selected.value?.protocol === "GPRINTER_TSPL" && selected.value.copies > 1);
const confirmedCopyChoices = computed(() => {
  if (!selected.value || !gpMultiCopy.value) return [];
  const minimum = gpConfirmedCopies(selected.value);
  return Array.from({ length: Math.max(0, selected.value.copies - minimum) }, (_, index) => minimum + index);
});
const verificationChoices = computed(() =>
  [
    ["PRINTED", "确认全部出纸"],
    ["NOT_PRINTED", gpMultiCopy.value ? "有缺印份数" : "确认未出纸"],
    ["UNRESOLVED", "仍不明确"],
  ].filter(
    ([value]) =>
      selected.value?.status !== "SUBMITTED" ||
      value !== "NOT_PRINTED" ||
      canConfirmPcNotPrinted(selected.value),
  ),
);
const reasonRequired = computed(
  () => dialog.value !== "verify" || result.value !== "PRINTED",
);
const query = () => ({
  warehouseId: warehouseId.value || undefined,
  warehouseType: kind.value || undefined,
  deviceId: deviceId.value || undefined,
  recordId: recordId.value || undefined,
  status: status.value || undefined,
  ...dateRange.value,
});
let appliedQuery = query();
const { loading, error, refresh, revision } = usePage(async () => {
  if (!session.printTypes.length) throw new Error("当前岗位没有打印队列权限");
  calendar.sync(session.currentScope(), session.factory?.timezone);
  if (exit.accepted) {
    dialog.value = "";
    reason.value = "";
    result.value = "";
  }
  exit.reset();
  page.value = 1;
  if(Boolean(from.value)!==Boolean(to.value)) throw new Error("请同时选择开始日期和结束日期");
  if(from.value && to.value && from.value>to.value) throw new Error("开始日期不能晚于结束日期");
  appliedQuery = query();
  const r = await api.jobs(appliedQuery);
  [waiting.value, attention.value] = await taskCounts(r.rows,r.total,appliedQuery);
  jobs.value = r.rows;
  if(opened.value && !jobs.value.some(job=>job.id===opened.value)) opened.value="";
  total.value = r.total;
});
async function more() {
  if (busy.value) return;
  const generation = revision.value;
  busy.value = true;
  try {
    const r = await api.jobs({
      ...appliedQuery,
      pageNum: page.value + 1,
    });
    if (generation !== revision.value) return;
    jobs.value.push(...r.rows);
    page.value++;
  } catch (e) {
    if (generation === revision.value) actionError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function act(job: PrintJob, action: "retry" | "cancel") {
  if (busy.value) return;
  if (
    !(await confirm(
      action === "retry" ? "重试发送前失败任务" : "取消尚未发送任务",
      action === "retry"
        ? "保留原任务和发送证据，由服务器检查是否确实未发送。确认继续？"
        : "取消仅限服务器确认尚未进入发送的任务。确认继续？",
    ))
  )
    return;
  busy.value = true;
  actionError.value = "";
  try {
    if (action === "retry") await retryPrintJob(job);
    else await api.jobAction(job, action);
    toast("操作已确认");
    await refresh();
  } catch (e) {
    actionError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function open(job: PrintJob, type: "verify" | "reprint") {
  if (busy.value) return;
  actionError.value = "";
  if (type === "verify" || job.protocol === "GPRINTER_TSPL") {
    // Use the current attempt and its per-copy receipts when making a recovery decision.
    const scope = session.currentScope();
    busy.value = true;
    try {
      job = await api.job(job.id);
      if (scope !== session.currentScope()) return;
    } catch (e) {
      actionError.value = errorText(e);
      return;
    } finally {
      busy.value = false;
    }
    if (type === "reprint" && gpCopyBlocked(job)) {
      await refresh();
      actionError.value = "原任务正在处理或等待核验，暂不能补打";
      return;
    }
    if (type === "verify" && !canVerifyJob(job)) {
      await refresh();
      actionError.value = "任务状态已更新，当前无需人工核验";
      return;
    }
  }
  exit.reset();
  selected.value = job;
  confirmedCopies.value = gpConfirmedCopies(job);
  dialog.value = type;
  reason.value = "";
  result.value = "";
  queueCancelledAndNotPrinted.value = false;
  labelChoice.value = job.labelId || "";
  latestLabelId.value = "";
  actionError.value = "";
  if (type === "reprint" && !(job.protocol === "GPRINTER_TSPL" && job.status === "UNKNOWN")) {
    busy.value = true;
    const scope = session.currentScope();
    try {
      const label = await api.latestLabel(job.recordId);
      if (scope !== session.currentScope() || selected.value?.id !== job.id) return;
      if (label.status === "RECYCLED") {
        dialog.value = "";
        selected.value = undefined;
        actionError.value = "原标签图片已回收。如批次已恢复在库，请从批次详情生成新版本。";
      } else if (label.status === "READY") latestLabelId.value = label.id;
    } catch {
      /* Original immutable label can still be explicitly chosen. */
    } finally {
      busy.value = false;
    }
  }
}
async function submit() {
  if (!selected.value || busy.value) return;
  if (dialog.value === "verify" && !result.value) {
    actionError.value = "请选择纸张核验结果";
    return;
  }
  if (reasonRequired.value && !reason.value.trim()) {
    actionError.value =
      dialog.value === "verify" ? "请填写核验依据" : "请填写补打原因";
    return;
  }
  busy.value = true;
  actionError.value = "";
  try {
    if (dialog.value === "reprint") {
      await reprintJob(selected.value, labelChoice.value, reason.value.trim());
    } else
      await verifyPrintJob(
        selected.value,
        result.value,
        reason.value,
        queueCancelledAndNotPrinted.value,
        confirmedCopies.value,
      );
    dialog.value = "";
    toast("操作已确认");
    await refresh();
  } catch (e) {
    actionError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <AppShell :title="openedJob?'打印任务详情':'打印中心'" back :back-handler="back"
    ><template #right
      ><button v-if="session.printTypes.length" class="link" @click="go('printers')">
        工厂打印状态
      </button></template
    ><view v-if="!openedJob && !loading && !error" class="panel"><view class="section-heading"><text class="section-title">打印任务</text></view><view class="report-metrics print-metrics"><view><text>任务总数</text><strong>{{total}}</strong></view><view><text>等待处理</text><strong>{{waiting}}</strong></view><view><text>异常 / 待核验</text><strong>{{attention}}</strong></view></view></view>
    <view v-if="recordId && !openedJob" class="print-scope"
      ><view
        ><text class="print-scope-label">查看范围</text
        ><view class="print-scope-title">当前批次</view></view
      ><button class="link" @click="viewAllTasks">查看全部任务</button></view
    ><view v-if="!openedJob" class="print-list-heading"
      ><view class="print-list-context"
        ><view class="row-start"
          ><text class="print-list-title">任务列表</text
          ><text v-if="!loading && !error" class="print-total"
            >{{ total }} 个</text
          ></view
        ><view class="print-filter-summary">{{ filterSummary }}</view></view
      ><button
        class="print-filter-toggle"
        :class="{ active: filtersOpen || filterCount }"
        :aria-expanded="filtersOpen"
        aria-controls="print-filters"
        @click="filtersOpen = !filtersOpen"
      >
        {{ filtersOpen ? "收起筛选" : "筛选"
        }}{{ filterCount ? ` (${filterCount})` : "" }}
      </button></view
    ><view v-if="filtersOpen && !openedJob" id="print-filters" class="panel print-filters"
      ><view class="row print-filter-heading"
        ><view class="help-heading">
          <text>任务筛选</text>
          <HelpButton title="任务筛选说明" content="按打印任务创建日期筛选，与入库业务日期独立。" />
        </view
        ><button class="link" @click="resetFilters">重置条件</button></view
      ><picker
        aria-label="打印库类"
        :range="options"
        range-key="name"
        :value="options.findIndex((o) => o.code === kind)"
        @change="
          kind = options[Number($event.detail.value)].code as Warehouse | ''; deviceId = ''; warehouseId = '';
          refresh();
        "
        ><view class="input-box picker-value"
          ><text class="picker-label">{{ options.find((o) => o.code === kind)?.name }}</text
          ><AppArrow /></view
        ></picker
      ><picker :range="['全部实体仓', ...locations.map(w => w.warehouseName)]" @change="warehouseId=locations[Number($event.detail.value)-1]?.id || ''; refresh()"><view class="input-box">{{ locations.find(w => w.id===warehouseId)?.warehouseName || '全部实体仓' }}</view></picker><DeviceFilter v-model="deviceId" :warehouse="kind" @change="refresh" /><view class="chip-row"
        ><button
          v-for="[s, label] in filters"
          :key="s"
          class="chip"
          :class="{ active: status === s }"
          @click="
            status = s;
            refresh();
          "
        >
          {{ label }}
        </button></view
      ><PeriodPicker
        v-model:period="period"
        v-model:date="date"
        all-label="全部任务创建日期"
        @change="from='';to='';refresh()"
      />
      <view class="date-pair"><picker mode="date" :end="to||undefined" @change="from=$event.detail.value;refresh()"><view class="input-box">{{from||'创建日期起'}}</view></picker><picker mode="date" :start="from||undefined" @change="to=$event.detail.value;refresh()"><view class="input-box">{{to||'创建日期止'}}</view></picker></view>
      </view
    >
    <AsyncState :loading="loading" :error="error" @retry="refresh"
      ><view v-if="!jobs.length" class="print-empty" role="status"
        ><view class="print-empty-icon" aria-hidden="true"
          ><AppIcon name="print" :size="42" color="#65c7df" /></view
        ><view class="help-heading">
          <text class="print-empty-title">{{ emptyTitle }}</text>
          <HelpButton v-if="!filterCount" title="打印任务说明" :content="emptyDescription" />
        </view
        ><view v-if="filterCount" class="print-empty-description">{{ emptyDescription }}</view
        ><button class="primary print-empty-action" @click="startPrint">
          {{
            filterCount
              ? "清除筛选条件"
              : recordId
                ? "查看批次并打印"
                : "选择入库批次"
          }}
        </button></view
      ><view v-if="!openedJob && jobs.length" class="report-list"><ReportRow v-for="job in jobs" :key="job.id" icon="print" :warm="attentionStates.includes(job.status) || printNeedsAttention(job)"
         :title="job.recordNo" :description="[place(job)?.warehouseName || warehouse(job.warehouseType).name, job.jobKind==='REPRINT'?'补打':'首印',originLabel(job.materialOrigin),job.productionDeviceName,printCreatedAt(job)].filter(Boolean).join(' · ')" :status="printStatusText(job)" @select="opened=job.id"/></view>
      <view v-for="job in openedJob ? [openedJob] : []" :key="job.id" class="panel"
        ><view class="row"
          ><view class="help-heading">
            <text class="record-title safe-word">{{ warehouse(job.warehouseType).name }} · {{ job.recordNo }}</text>
            <PrintHelp v-if="hasPrintHelp(job)" :job="job" />
          </view><text
            class="tag"
            :class="{
              amber: ['UNKNOWN', 'SENDING', 'SUBMITTED'].includes(job.status) || printNeedsAttention(job),
              red: job.status === 'FAILED',
              gray: job.status === 'CANCELLED',
            }"
            >{{ printStatusText(job) }}</text
          ></view
        ><view class="record-meta"
          >{{ job.jobKind === "REPRINT" ? "明确补打" : "首次打印" }} ·
          {{ job.copies }} 份{{
            job.labelRevision ? " · 标签版本" + job.labelRevision : ""
          }}</view
        ><view class="record-meta">任务号　{{job.id}}</view>
        <view v-if="job.materialOrigin" class="record-meta">物料来源　{{ originLabel(job.materialOrigin) }}</view>
        <view v-if="job.productionDeviceId" class="record-meta">生产设备　{{ job.productionDeviceName || job.productionDeviceId }}</view><view class="record-meta">实体仓　{{place(job)?.warehouseName||warehouse(job.warehouseType).name}}</view><view class="record-meta safe-word"
          >目标打印机：{{
            job.printerName ||
            (job.printerId ? "打印机 " + job.printerId : "未提供")
          }}</view
        ><view class="record-meta">纸张：{{ printPaper(job) }}</view
        ><view class="record-meta">创建时间：{{ printCreatedAt(job) }}</view
        ><view v-if="job.lastError" class="notice amber">{{
          job.lastError
        }}</view
        ><view v-if="job.protocol === 'GPRINTER_TSPL' || job.monitorTspl" class="record-meta">
          {{ job.monitorTspl ? '佳博监测' : '佳博直连' }} · 当前设备状态 {{ gpHardwareText(job.hardwareState) }}</view
        ><view v-if="gpCopyProgress(job)" class="record-meta">{{ gpCopyProgress(job) }}</view
        ><view v-if="!hasPrintHelp(job) && (job.protocol === 'GPRINTER_TSPL' || job.monitorTspl || job.status === 'SUBMITTED')" class="subtext">{{
          printSubmissionText(job)
        }}</view
        ><view v-if="printQueueObservationText(job)" class="notice" :class="printQueueNoticeClass(job)"
          >队列跟踪：{{ printQueueObservationText(job) }}</view
        ><view v-if="job.status === 'SENDING' && job.protocol !== 'GPRINTER_TSPL'" class="subtext"
          >任务可能已经发送；断线后应核验结果。</view
        ><view v-if="job.status === 'COMPLETED'" class="subtext"
          >完成依据：{{
            printCompletionText(job)
          }}</view
        ><view class="button-row" style="margin-bottom: 0"
          ><button class="secondary" @click="showHistory(job)">执行记录</button
          ><button
            class="secondary"
            @click="go('detail', 'id=' + job.recordId)"
          >
            查看批次</button
          ><button
            v-if="
              canManageJob(job) && ['WAITING_LABEL', 'QUEUED', 'WAITING_PRINTER', 'FAILED'].includes(
                job.status,
              )
            "
            class="secondary"
            :disabled="busy || mandatoryUpdate"
            @click="act(job, 'cancel')"
          >
            取消任务</button
          ><button
            v-if="canManageJob(job) && job.status === 'FAILED' && job.executionMode === 'PC_AGENT'"
            class="primary"
            :disabled="busy || mandatoryUpdate"
            @click="act(job, 'retry')"
          >
            重试原任务</button
          ><button
            v-if="
              canManageJob(job) && canVerifyJob(job)
            "
            class="primary"
            :disabled="mandatoryUpdate"
            @click="open(job, 'verify')"
          >
            核验纸张结果</button
          ><button
            v-if="
              canManageJob(job) && session.can('inout:print:reprint') &&
              job.executionMode === 'PC_AGENT' && job.jobKind !== 'TEST' && !gpCopyBlocked(job) &&
              (job.status === 'COMPLETED' ||
                job.status === 'CANCELLED' ||
                (job.status === 'UNKNOWN' &&
                  job.verificationResult === 'NOT_PRINTED'))
            "
            class="secondary"
            :disabled="mandatoryUpdate"
            @click="open(job, 'reprint')"
          >
            明确补打
          </button></view
        ></view
      ><button
        v-if="!openedJob && jobs.length < total"
        class="load-more"
        :disabled="busy"
        @click="more"
      >
        加载更多
      </button></AsyncState
    ><view v-if="actionError && !dialog" class="error-box">{{
      actionError
    }}</view
    ><view v-if="dialog" class="modal-mask"
      ><scroll-view scroll-y class="modal" style="max-height: 85vh"
        ><view class="modal-title">{{
          dialog === "verify" ? "核验实际出纸结果" : "明确创建补打任务"
        }}</view
        ><view v-if="selected && gpCopyProgress(selected)" class="subtext">{{ gpCopyProgress(selected) }}</view
        ><template v-if="dialog === 'verify'"
          ><view class="subtext"
            >请结合现场纸张、打印机任务记录和扫码结果选择。</view
          ><view class="chip-row"
            ><button
              v-for="[value, label] in verificationChoices"
              :key="value"
              class="chip"
              :class="{ active: result === value }"
              @click="result = value; queueCancelledAndNotPrinted = false"
            >
              {{ label }}
            </button></view
          ><view v-if="gpMultiCopy && result === 'NOT_PRINTED'" class="field">
            <text class="field-label">现场已出纸合计（含设备已确认份数）</text>
            <view class="chip-row">
              <button v-for="count in confirmedCopyChoices" :key="count" class="chip" :class="{active: confirmedCopies === count}"
                @click="confirmedCopies = count; queueCancelledAndNotPrinted = false">{{ count }} 份</button>
            </view>
            <view v-if="selected" class="subtext">本任务 {{ selected.copies }} 份，缺印 {{ selected.copies - confirmedCopies }} 份</view>
          </view><view v-if="selected?.protocol === 'GPRINTER_TSPL'" class="notice amber">
            请逐张核对。设备仍可能续印或无法确定出纸份数时，请选择“仍不明确”。
          </view><view
            v-else-if="selected && canConfirmPcNotPrinted(selected)"
            class="notice amber"
          >
            确认未出纸前，请在工厂电脑的Windows打印队列中取消本标签所有待打印任务，确认任务已移除，再现场核对纸张。仍在队列中或结果不明确时，请选择“仍不明确”。核验不会自动补打。 </view
          ><view v-else class="notice amber">{{
            selected?.status === "SUBMITTED"
              ? "打印机已接受的任务仍可能排队，不能直接认定未出纸；请先在打印机端取消并由主机核查终态。"
              : "确认未出纸只记录核验结论，需再次明确补打才会创建新任务。取消不改变队列。"
          }}</view
          ><button
            v-if="
              selected &&
              canConfirmPcNotPrinted(selected) &&
              result === 'NOT_PRINTED'
            "
            class="secondary"
            :aria-pressed="queueCancelledAndNotPrinted"
            :disabled="busy"
            @click="queueCancelledAndNotPrinted = !queueCancelledAndNotPrinted"
          >
            {{ queueCancelledAndNotPrinted ? "☑" : "☐" }}
            {{ selected.protocol === 'GPRINTER_TSPL' ? '已确认设备不会续印，剩余份数未出纸' : '已取消Windows队列任务并确认未出纸' }}
          </button></template
        ><template v-else
          ><view class="notice amber"
            >补打关联原任务和同一批次，不重新入库。请先确认现场需要。</view
          ><view class="chip-row"
            ><button
              v-if="selected?.labelId"
              class="chip"
              :class="{ active: labelChoice === selected?.labelId }"
              @click="labelChoice = selected!.labelId || ''"
            >
              原任务标签</button
            ><button
              v-if="latestLabelId && latestLabelId !== selected?.labelId"
              class="chip"
              :class="{ active: labelChoice === latestLabelId }"
              @click="labelChoice = latestLabelId"
            >
              最新就绪标签
            </button></view
          ></template
        ><view class="field"
          ><text class="field-label"
            >{{ dialog === "verify" ? "核验依据" : "补打原因" }}{{
              reasonRequired ? " *" : "（选填）"
            }}</text
          ><view class="input-box">
            <textarea
              v-model="reason"
              auto-height
              maxlength="500"
            /></view></view
        ><view
          v-if="
            selected &&
            canConfirmPcNotPrinted(selected) &&
            result === 'NOT_PRINTED'
          "
          class="subtext"
          >核验依据请填写原任务停止情况、现场纸张核查结果及核对人。确认后如需打印，请另外选择明确补打。</view
        ><view v-if="actionError" class="error-text">{{ actionError }}</view
        ><view class="button-row"
          ><button class="secondary" :disabled="busy" @click="closeDialog">
            取消</button
          ><button
            class="primary"
            :disabled="busy || (dialog === 'verify' && result === 'NOT_PRINTED' && !!selected && canConfirmPcNotPrinted(selected) && !queueCancelledAndNotPrinted)"
            :loading="busy"
            @click="submit"
          >
            确认{{ dialog === "verify" ? "核验" : "补打" }}
          </button></view
        ></scroll-view
      ></view
    ><view v-if="historyOpen" class="modal-mask"
      ><scroll-view
        scroll-y
        class="modal print-history"
        style="max-height: 85vh"
        ><view class="modal-title">打印执行记录</view
        ><AsyncState :loading="historyLoading" :error="historyError"
          ><template v-if="historyJob"
            ><view class="record-title">{{ historyJob.recordNo }}</view
            ><view class="subtext"
              >标签版次：{{ historyJob.labelRevision ?? "未提供" }} ·
              {{ historyJob.copies }} 份</view
            ><view class="subtext safe-word"
              >{{ [originLabel(historyJob.materialOrigin), historyJob.productionDeviceName, "目标打印机"].filter(Boolean).join(" · ") }}：{{
                historyJob.printerName ||
                (historyJob.printerId
                  ? "打印机 " + historyJob.printerId
                  : "未提供")
              }}</view
            ><view class="subtext">纸张：{{ printPaper(historyJob) }}</view
            ><view class="subtext"
              >创建时间：{{ printCreatedAt(historyJob) }}</view
            ><view class="notice"
              >当前状态：{{
                printStatusText(historyJob)
              }}。{{ historyJob.protocol === 'GPRINTER_TSPL' || isWindowsQueueAccepted(historyJob) ? printSubmissionText(historyJob) : '远端接受只表示已提交，纸张完成仍以可靠协议或人工核验依据为准。' }}</view
            ><view v-if="printQueueObservationText(historyJob)" class="notice" :class="printQueueNoticeClass(historyJob)"
              >队列跟踪：{{ printQueueObservationText(historyJob) }}</view
            ><view
              v-for="attempt in historyJob.attempts"
              :key="attempt.id"
              class="panel print-attempt"
              ><view class="row"
                ><text>第 {{ attempt.attemptNo }} 次执行</text
                ><text class="tag">{{
                  attempt.remoteStatus?.deliveryKind === 'GPRINTER_TSPL' && attempt.remoteStatus.physicalCompletionConfirmed ? '已收到打印机回执' :
                    historyJob.executionMode === 'PC_AGENT' && attempt.status === 'SUBMITTED' ? '已提交打印' : printStatusLabels[attempt.status] || attempt.status
                }}</text></view
              ><view v-if="attempt.remoteStatus?.deliveryKind === 'GPRINTER_TSPL' && attempt.remoteStatus.confirmedCopies != null" class="subtext">
                已确认 {{ attempt.remoteStatus.confirmedCopies }} / {{ historyJob.copies }} 份</view
              ><view class="subtext">{{
                phases[attempt.sendPhase] || attempt.sendPhase
              }}</view
              ><view class="detail-row"
                ><text class="detail-key">开始</text
                ><text>{{
                  timeText(attempt.startedAtMs, session.factory?.timezone)
                }}</text></view
              ><view v-if="attempt.sendingAtMs" class="detail-row"
                ><text class="detail-key">进入发送</text
                ><text>{{
                  timeText(attempt.sendingAtMs, session.factory?.timezone)
                }}</text></view
              ><view v-if="attempt.submittedAtMs" class="detail-row"
                ><text class="detail-key">远端接受</text
                ><text>{{
                  timeText(attempt.submittedAtMs, session.factory?.timezone)
                }}</text></view
              ><view v-if="attempt.finishedAtMs" class="detail-row"
                ><text class="detail-key">本次结束</text
                ><text>{{
                  timeText(attempt.finishedAtMs, session.factory?.timezone)
                }}</text></view
              ><view
                v-if="attempt.remoteJobId || attempt.remoteJobUri"
                class="subtext safe-word"
                >远端任务引用 {{ attempt.remoteJobId }}
                {{ attempt.remoteJobUri }}</view
              ><view
                v-if="
                  attempt.remoteStatus?.state || attempt.remoteStatus?.message
                "
                class="notice"
                >远端状态 {{ attempt.remoteStatus.state || "未提供" }} ·
                {{ attempt.remoteStatus.message || "未提供说明" }}</view
              ><view
                v-if="attempt.errorCode || attempt.errorMessage"
                class="notice amber"
                >{{ attempt.errorCode }} · {{ attempt.errorMessage }}</view
              ></view
            ><view v-if="!historyJob.attempts?.length" class="subtext"
              >尚未发生发送尝试</view
            ><view class="section-heading"
              ><text class="section-title">人工操作与核验</text></view
            ><view
              v-for="operation in historyJob.operations"
              :key="operation.id"
              class="detail-row"
              ><view
                ><text>{{
                  historyOperations[operation.operation] || operation.operation
                }}</text
                ><view class="subtext">{{
                  operation.reason || "未填写依据"
                }}</view
                ><view class="subtext">{{
                  operation.actorUserId
                    ? "用户 " + operation.actorUserId
                    : "系统记录"
                }}</view></view
              ><text>{{
                timeText(operation.occurredAtMs, session.factory?.timezone)
              }}</text></view
            ><view v-if="!historyJob.operations?.length" class="subtext"
              >尚无人工核验记录</view
            ></template
          ></AsyncState
        ><button
          class="secondary"
          @click="
            historyOpen = false;
            historyGeneration++;
          "
        >
          关闭执行记录
        </button></scroll-view
      ></view
    ></AppShell
  >
</template>
<style scoped lang="scss">
@import '../../styles/report.scss';
.print-metrics { grid-template-columns:repeat(3,minmax(0,1fr)); }
.report-list :deep(.number) { max-width: 42%; overflow-wrap: anywhere; }
.print-scope {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 22px;
  padding: 13px 16px;
  border: 1px solid #17506b;
  border-radius: 12px;
  background: #062c43;
}
.print-scope-label {
  color: #91b5cc;
  font-size: 11px;
}
.print-scope-title {
  margin-top: 2px;
  font-size: 14px;
  font-weight: 600;
}
.print-scope .link {
  min-height: 44px;
  flex-shrink: 0;
}
.print-list-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 18px;
}
.print-list-context {
  min-width: 0;
  flex: 1;
}
.print-list-title {
  font-size: 16px;
  font-weight: 600;
}
.print-total {
  color: #91b5cc;
  font-size: 12px;
}
.print-filter-summary {
  margin-top: 6px;
  color: #91b5cc;
  font-size: 11px;
  line-height: 1.7;
  overflow-wrap: anywhere;
}
.print-filter-toggle {
  flex-shrink: 0;
  padding: 10px 14px;
  min-height: 44px;
  border: 1px solid #255b70;
  border-radius: 10px;
  background: #062c43;
  color: #b6dbea;
  font-size: 12px;
}
.print-filter-toggle.active {
  border-color: #30c8e8;
  color: #8eefff;
  background: #0a4057;
}
.print-filter-heading {
  margin-bottom: 12px;
  font-size: 13px;
}
.print-filter-heading .link {
  min-height: 44px;
}
.print-filters .chip {
  flex: none;
  min-height: 40px;
}
.print-filters .chip-row {
  justify-content: flex-start;
}
.print-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-height: 350px;
  padding: 44px 18px 30px;
  text-align: center;
  border: 1px dashed #174158;
  border-radius: 16px;
  background: linear-gradient(180deg, #062b4038, #02192f00);
}
.print-empty-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 82px;
  height: 82px;
  margin-bottom: 22px;
  border: 1px solid #20526a;
  border-radius: 25px;
  background: #082d42;
}
.print-empty-title {
  font-size: 18px;
  font-weight: 600;
  line-height: 1.5;
}
.print-empty-description {
  max-width: 310px;
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.9;
  color: #91b5cc;
}
.print-empty-action {
  flex: none;
  width: 100%;
  max-width: 250px;
  margin-top: 26px;
}
@media (min-width: 600px) {
  .print-empty {
    min-height: 400px;
    padding-top: 55px;
  }
}
</style>
