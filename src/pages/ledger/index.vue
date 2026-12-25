<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import ReportRow from "../../components/ReportRow.vue";
import AsyncState from "../../components/AsyncState.vue";
import AppIcon from "../../components/AppIcon.vue";
import { openReportFilter } from "../../composables/report-filter";
import { defaultFilter, filterDescription, filterFields, filterRange } from "../../domain/statistics-filter";
import { recordDetailFields } from "../../domain/record-display";
import { voidReasonError } from "../../domain/forms";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";
import { usePage, go, confirm, toast, errorText } from "../../composables/page";
import { useFactoryDate } from "../../composables/factory-date";
import {
  decimalText,
  periodRange,
  timeText,
  validDate,
  type Period,
} from "../../domain/format";
import { isWarehouse, warehouse, originLabel, isMaterialOrigin } from "../../domain/warehouse";
import type { Direction, LedgerMovement } from "../../domain/types";
const session = useSession(),
  calendar = useFactoryDate();
const filter = reactive(defaultFilter());
const ownDocuments = ref(false);
const searchOpen = ref(false);
const keyword = ref("");
const searchDraft = ref("");
const drilldown = ref(false);
const description = computed(() => [
  session.locations.find(w => w.id === filter.warehouseId)?.warehouseName ||
    (filter.warehouseType ? warehouse(filter.warehouseType).name : ""),
  filterDescription(filter),
  filter.status === "VOID" ? "已作废" : "",
].filter(Boolean).join(" · "));
const rows = ref<LedgerMovement[]>([]),
  total = ref(0),
  page = ref(1),
  moreBusy = ref(false);
const selected = ref<LedgerMovement>(),
  reason = ref(""),
  mode = ref<"DIRECT" | "REQUEST" | "NONE">("NONE"),
  deadline = ref<number | undefined>(),
  recordVersion = ref<number>(),
  working = ref(false),
  actionError = ref("");
const canVoid = computed(() => mode.value === "DIRECT" || mode.value === "REQUEST");
let eligibilityRevision = 0;
const statusLabel: Record<string, string> = {
  VALID: "已生效",
  PENDING: "待审批",
  REJECTED: "申请已驳回",
  VOID: "已作废",
};
const attributes = computed(() => {
  const row = selected.value;
  if (!row?.detail) return [];
  return recordDetailFields(row.warehouseType, row.materialOrigin || row.detail.materialOrigin)
    .filter((f) => f.key !== "materialOrigin" && row.detail![f.key] != null && row.detail![f.key] !== "")
    .map((f) => ({
      key: f.key,
      label: f.label,
      value: String(row.detail![f.key]) + (f.unit ? " " + f.unit : ""),
    }));
});
function destination(row: LedgerMovement) {
  return (
    row.customerName || row.destination || String(row.detail?.destination || "")
  );
}
const deviceId = ref("");
const documentId = ref("");
const directNo = ref("");
const sourceRecordId = ref("");
const effectiveOnly = ref(false);
let unchangedScope: string | undefined;
let linkedActor = false;
let linkedPeriod: { period: Period; date: string } | undefined;
function routeText(text = "") {
  try {
    return decodeURIComponent(text);
  } catch {
    return text;
  }
}
function queryMap(text?: string): Record<string, string> {
  if (!text) return {};
  for (const value of new Set([text, routeText(text)])) {
    try {
      const parsed = JSON.parse(value);
      if (
        parsed &&
        typeof parsed === "object" &&
        !Array.isArray(parsed) &&
        Object.values(parsed).every((entry) => typeof entry === "string")
      )
        return parsed;
    } catch {
      /* uni-app routers can deliver raw or encoded parameters. */
    }
  }
  return {};
}
let applied: Record<string, unknown> = {};
onLoad((q) => {
  if (isWarehouse(q?.warehouse)) filter.warehouseType = q.warehouse;
  filter.warehouseId = q?.warehouseId || "";
  if (isMaterialOrigin(q?.materialOrigin)) filter.materialOrigin = q.materialOrigin;
  deviceId.value = q?.deviceId || "";
  filter.actorId = q?.actorId || "";
  filter.actorName = filter.actorId ? routeText(q?.actorName) : "";
  linkedActor = !!filter.actorId && q?.effectiveOnly !== "true";
  if (Object.prototype.hasOwnProperty.call(statusLabel, String(q?.status))) filter.status = q!.status;
  documentId.value = String(q?.documentId || "");
  sourceRecordId.value = String(q?.recordId || "");
  directNo.value = routeText(q?.documentNo);
  keyword.value = directNo.value;
  searchDraft.value = keyword.value;
  effectiveOnly.value = q?.effectiveOnly === "true";
  if (q?.direction === "IN" || q?.direction === "OUT") filter.direction = q.direction;
  filter.filters = queryMap(q?.filters);
  filter.modes = queryMap(q?.modes);

  const hasDates = validDate(q?.startDate || "") && validDate(q?.endDate || "");
  drilldown.value = !!(documentId.value || directNo.value || sourceRecordId.value || hasDates);
  if (hasDates) {
    filter.period = "自定义";
    filter.startDate = q!.startDate;
    filter.endDate = q!.endDate;
  } else {
    const period = routeText(q?.period);
    if (["日", "周", "月", "年"].includes(period))
      linkedPeriod = { period: period as Period, date: q?.date || "" };
    if (period === "全部" || drilldown.value || effectiveOnly.value) filter.period = "全部日期";
  }
});
const { loading, error, refresh, revision } = usePage(async () => {
  if (unchangedScope === session.currentScope()) {
    unchangedScope = undefined;
    return;
  }
  unchangedScope = undefined;
  eligibilityRevision++;
  selected.value = undefined;
  actionError.value = "";
  calendar.sync(session.currentScope(), session.factory?.timezone);
  const post = !session.statisticsOnly && !session.manager && session.workstation;
  if (post && !filter.warehouseType) filter.warehouseType = post.warehouse;
  if (linkedActor) {
    ownDocuments.value = !!post && filter.actorId === session.context?.userId;
    linkedActor = false;
  }
  if (ownDocuments.value && post) {
    filter.actorId = session.context!.userId;
    filter.actorName = session.context!.username;
    filter.direction = post.direction;
  }
  if (linkedPeriod) {
    const range = periodRange(linkedPeriod.period, linkedPeriod.date || calendar.date.value);
    filter.period = "自定义";
    filter.startDate = range.startDate!;
    filter.endDate = range.endDate!;
    linkedPeriod = undefined;
  }
  applied = {
    actorId: filter.actorId || undefined,
    documentId: documentId.value || undefined,
    recordId: sourceRecordId.value || undefined,
    keyword: keyword.value.trim() || undefined,
    status: filter.status || undefined,
    deviceId: deviceId.value || undefined,
    effectiveOnly: effectiveOnly.value || undefined,
    warehouseType: filter.warehouseType || undefined,
    materialOrigin: filter.materialOrigin || undefined,
    warehouseId: filter.warehouseId || undefined,
    direction: filter.direction || undefined,
    filters: JSON.stringify(filter.filters),
    modes: JSON.stringify(filter.modes),
    ...filterRange(filter, calendar.date.value),
    pageSize: 20,
  };
  const result = await api.ledger({ ...applied, pageNum: 1 });
  if (filter.actorId && !filter.actorName)
    filter.actorName = result.rows.find(row => row.actorName)?.actorName || "";
  const direct = !!(documentId.value || directNo.value);
  rows.value = direct
    ? result.rows.filter(
        (row) =>
          (!documentId.value || String(row.id) === documentId.value) &&
          (!directNo.value ||
            (row.documentNo || row.recordNo) === directNo.value),
      )
    : result.rows;
  total.value = direct ? rows.value.length : result.total;
  page.value = 1;
  if (direct && rows.value.length === 1) await detail(rows.value[0]);
});
function releaseDirect() {
  if (directNo.value) {
    keyword.value = "";
    searchDraft.value = "";
  }
  documentId.value = "";
  directNo.value = "";
  sourceRecordId.value = "";
}
function chooseActor(mine: boolean) {
  if (loading.value || !session.ready) return;
  if (ownDocuments.value === mine && (mine || !filter.actorId)) return;
  ownDocuments.value = mine;
  filter.actorId = mine ? session.context!.userId : "";
  filter.actorName = mine ? session.context!.username : "";
  changeDirection(mine && session.workstation ? session.workstation.direction : "");
}
function changeDirection(value: Direction | "") {
  releaseDirect();
  filter.direction = value;
  const fields = new Set(filterFields(filter).map(f => f.key));
  for (const key of Object.keys(filter.filters)) {
    if (!fields.has(key)) {
      delete filter.filters[key];
      delete filter.modes[key];
    }
  }
  refresh();
}
function openFilter() {
  if (loading.value || !session.ready) return;
  unchangedScope = session.currentScope();
  openReportFilter(filter, {
    context: "ledger",
    validOnly: effectiveOnly.value,
    fixedActor: ownDocuments.value && session.context ? { id: session.context.userId, name: session.context.username } : undefined,
    fixedDirection: ownDocuments.value ? session.workstation?.direction : undefined,
  }, selected => {
    unchangedScope = undefined;
    releaseDirect();
    Object.assign(filter, selected);
  }, () => { unchangedScope = undefined; });
}
function search() {
  const term = searchDraft.value.trim();
  releaseDirect();
  keyword.value = term;
  searchDraft.value = term;
  refresh();
}
async function more() {
  if (moreBusy.value) return;
  moreBusy.value = true;
  const run = revision.value;
  try {
    const result = await api.ledger({ ...applied, pageNum: page.value + 1 });
    if (run === revision.value) {
      rows.value.push(...result.rows);
      total.value = result.total;
      page.value++;
    }
  } catch (e) {
    if (run === revision.value) actionError.value = errorText(e);
  } finally {
    moreBusy.value = false;
  }
}
async function detail(row: LedgerMovement) {
  if (working.value) return;
  const revision = ++eligibilityRevision, scope = session.currentScope();
  const current = () => revision === eligibilityRevision && scope === session.currentScope() &&
    selected.value?.id === row.id && selected.value.direction === row.direction;
  selected.value = row;
  mode.value = "NONE";
  deadline.value = undefined;
  recordVersion.value = undefined;
  reason.value = "";
  actionError.value = "";
  if (
    session.statisticsOnly ||
    !session.locations
      .find((w) => w.id === row.warehouseId)
      ?.actions?.includes(row.direction === "IN" ? "VOID_IN" : "VOID_OUT") ||
    !["VALID", "REJECTED"].includes(row.status || "")
  )
    return;
  try {
    const [result, version] = await Promise.all([
      api.voidEligibility(
        row.recordId,
        row.direction === "OUT" ? row.id : undefined,
      ),
      row.version !== undefined
        ? Promise.resolve(row.version)
        : api.record(row.recordId).then((record) => record.version),
    ]);
    if (current()) {
      recordVersion.value = version;
      mode.value = result.mode;
      deadline.value = result.deadlineMs;
    }
  } catch (e) {
    if (current()) actionError.value = errorText(e);
  }
}
async function submitVoid() {
  const row = selected.value, originalMode = mode.value, scope = session.currentScope();
  if (!row || working.value || (originalMode !== "DIRECT" && originalMode !== "REQUEST")) return;
  actionError.value = voidReasonError(originalMode, reason.value);
  if (actionError.value) return;
  const note = reason.value.trim(), outboundId = row.direction === "OUT" ? row.id : undefined;
  const current = () => selected.value === row && scope === session.currentScope();
  working.value = true;
  try {
    if (!(await confirm(
      originalMode === "DIRECT" ? "确认作废并回滚库存" : "确认提交申请",
      row.documentNo || row.recordNo,
    )) || !current()) return;
    const eligible = await api.voidEligibility(row.recordId, outboundId);
    if (!current()) return;
    if (eligible.mode !== originalMode) {
      mode.value = eligible.mode;
      deadline.value = eligible.deadlineMs;
      actionError.value = "作废资格已变化，请重新核对";
      return;
    }
    const result = await api.voidMovement(
      row.recordId,
      outboundId,
      note,
      recordVersion.value,
      originalMode,
    );
    if (!current()) return;
    toast(result.status === "PENDING" ? "申请已提交" : "单据已作废");
    await refresh();
  } catch (e) {
    if (current()) actionError.value = errorText(e);
  } finally {
    working.value = false;
  }
}
</script>
<template>
  <AppShell
    title="出入库台账"
    active="ledger"
    :nav="!drilldown">
    <template #right>
      <button class="toolbar-link" :aria-expanded="searchOpen" @click="searchOpen = !searchOpen">搜单号</button>
      <button class="toolbar-link" @click="go('records')">查批次</button>
    </template>
    <view class="ledger-toolbar">
      <text>{{ filter.period }} · {{ total }} 笔单据</text>
      <button class="toolbar-link" :disabled="loading || !session.ready" @click="openFilter">
        <AppIcon name="filter" :size="15" color="#33dfff" />条件筛选
      </button>
    </view>
    <view v-if="searchOpen" class="ledger-search">
      <input v-model="searchDraft" class="input-box" placeholder="单号、批号或经办人" confirm-type="search" @confirm="search" />
      <button class="toolbar-link" @click="search">查询</button>
    </view>
    <view v-if="!session.manager && !session.statisticsOnly" class="segments">
      <button :class="{ active: !ownDocuments }" @click="chooseActor(false)">本库全部</button>
      <button :class="{ active: ownDocuments }" @click="chooseActor(true)">本人经办</button>
    </view>
    <view v-if="ownDocuments" class="ledger-note">仅显示{{ session.context?.username }}办理的{{ filter.direction === 'IN' ? '入库' : filter.direction === 'OUT' ? '出库' : '' }}单据。</view>
    <view v-else class="segments">
      <button v-for="opt in ['', 'IN', 'OUT'] as const" :key="opt" :class="{ active: filter.direction === opt }" @click="changeDirection(opt)">
        {{ opt === "IN" ? "入库" : opt === "OUT" ? "出库" : "全部方向" }}
      </button>
    </view>
    <view v-if="description || keyword" class="ledger-note">{{ [description, keyword && '查询 ' + keyword].filter(Boolean).join(' · ') }}</view>
    <view v-if="actionError" class="error-box">{{ actionError }}</view>
    <AsyncState
      :loading="loading"
      :error="error"
      :empty="!rows.length"
      @retry="refresh"
    >
      <view v-if="selected" class="panel">
        <view class="section-heading"
          ><text class="section-title"
            >{{ selected.direction === "IN" ? "入库单" : "出库单" }}详情</text
          ><text class="tag">{{
            statusLabel[selected.status || ""]
          }}</text></view
        >
        <view class="row"
          ><text class="form-heading">{{
            selected.documentNo || selected.recordNo
          }}</text
          ><button class="link" @click="selected = undefined">
            收起
          </button></view
        >
        <view class="detail-row">来源批次　{{ selected.recordNo }}</view>
        <view class="detail-row">实体仓　{{ selected.warehouseName }}</view
        ><view class="detail-row"
          >操作账号　{{ selected.actorName || "历史未登记" }}</view
        >
        <view v-if="selected.materialOrigin" class="detail-row">物料来源　{{ originLabel(selected.materialOrigin) }}</view>
        <view v-if="selected.materialOrigin !== 'PURCHASE'" class="detail-row">生产人　{{ selected.workerName || "未登记" }}</view>
        <view class="detail-row">操作人　{{ selected.operatorWorkerName || "未登记" }}</view>
        <view class="detail-row"
          >数量　{{ selected.quantity }}
          {{ warehouse(selected.warehouseType).unit }}</view
        >
        <view v-if="destination(selected)" class="detail-row"
          >{{ selected.warehouseType === 'DRYING' && selected.direction === 'OUT' ? '成交客户' : '去向' }}　{{ destination(selected) }}</view
        >
        <view class="detail-row"
          >业务时间　{{
            timeText(selected.businessAtMs, session.factory?.timezone, 'YYYY/MM/DD HH:mm')
          }}</view
        >
        <view v-for="f in attributes" :key="f.key" class="reading"
          ><text>{{ f.label }}</text
          ><b>{{ f.value }}</b></view
        >
        <button class="link" @click="go('detail', 'id=' + selected.recordId)">
          查看来源入库批次
        </button>
        <view v-if="deadline && mode === 'REQUEST'" class="notice"
          >直接作废时限已于
          {{ timeText(deadline, session.factory?.timezone) }}
          截止，批准后回滚库存。</view
        >
        <template v-if="canVoid"
          ><input
            class="input-box"
            v-model="reason"
            :disabled="working"
            maxlength="500"
            :placeholder="
              mode === 'REQUEST' ? '申请理由（必填）' : '作废说明（选填）'
            "
          />
          <button class="secondary" :disabled="working" @click="submitVoid">
            {{ mode === "REQUEST" ? "申请作废" : "直接作废" }}
          </button></template
        >
      </view>
      <view class="section-heading"
        ><text class="section-title">单据流水</text
        ><text class="subtext">{{ total }} 笔</text></view
      >
      <view class="report-list"
        ><ReportRow
          v-for="row in rows"
          :key="row.direction + row.id"
          :title="
            (row.warehouseName || warehouse(row.warehouseType).name) +
            ' · ' +
            (row.direction === 'IN' ? '入库' : '出库')
          "
          :reference="row.documentNo || row.recordNo"
          :description="
            [
              timeText(row.businessAtMs, session.factory?.timezone, 'YYYY/MM/DD HH:mm'),
              originLabel(row.materialOrigin),
              row.workerName && '生产 ' + row.workerName,
              row.operatorWorkerName && '操作 ' + row.operatorWorkerName,
              row.actorName && '账号 ' + row.actorName,
              destination(row),
            ]
              .filter(Boolean)
              .join(' · ')
          "
          :icon="row.direction === 'IN' ? 'entry' : 'outbound'"
          :warm="row.direction === 'OUT'"
          :amount="decimalText(row.quantity)"
          :unit="warehouse(row.warehouseType).unit"
          :status="statusLabel[row.status || ''] || row.status"
          @select="detail(row)"
      /></view>
      <button
        v-if="rows.length < total"
        class="load-more"
        :loading="moreBusy"
        @click="more"
      >
        加载更多
      </button>
    </AsyncState>
  </AppShell>
</template>
<style scoped lang="scss">
@import "../../styles/report.scss";
.ledger-toolbar, .ledger-search { display: flex; align-items: center; gap: 8px; }
.ledger-toolbar { justify-content: space-between; color: #91b5cc; font-size: 11px; }
.toolbar-link { display: inline-flex; align-items: center; gap: 4px; padding: 4px 0; font-size: 12px; font-weight: 550; color: #33dfff; background: transparent; border: 0; white-space: nowrap; }
.ledger-search { margin: 8px 0; }
.ledger-search input { flex: 1; min-width: 0; }
.ledger-note { margin: 10px 0; padding: 10px 12px; border-radius: 10px; border: 1px solid #16485f; background: #082e44; color: #a4cadb; font-size: 12px; }
</style>

