<script setup lang="ts">
import { computed, getCurrentInstance, reactive, ref, toRefs } from "vue";
import { onBackPress, onLoad } from "@dcloudio/uni-app";
import { usePageHelp } from "../../composables/page-help";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import AppIcon from "../../components/AppIcon.vue";
import HelpButton from "../../components/HelpButton.vue";
import { copyFilter, defaultFilter, filterDescription, filterRange, type Period, type StatisticsFilter } from "../../domain/statistics-filter";
import ReportRow from "../../components/ReportRow.vue";
import { sumQuantities } from "../../domain/report-quantity";
import ReportTrend from "../../components/ReportTrend.vue";
import { api } from "../../services/api";
import { openReportFilter } from "../../composables/report-filter";
import { go, usePage } from "../../composables/page";
import { useFactoryDate } from "../../composables/factory-date";
import { useSession } from "../../stores/session";
import { warehouse, isWarehouse, isMaterialOrigin, originLabel, sourceLabels } from "../../domain/warehouse";
import {
  batchShare,
  decimalText,
  timeText,
} from "../../domain/format";
import type {
  Warehouse,
  Statistics,
  WarehouseStatistics,
  LedgerMovement,
} from "../../domain/types";
onBackPress(usePageHelp());
const session = useSession(),
  calendar = useFactoryDate(),
  data = ref<Statistics>(),
  records = ref<LedgerMovement[]>([]);
const drilldown = ref(false);
const applied = reactive(defaultFilter());
const { warehouseType: kind, warehouseId, direction: movementDirection, status: movementStatus,
  actorId, period, filters, modes } = toRefs(applied);
const quickPeriods = ["今日", "近7日", "本月", "自定义"] as const;
const stockNotes = [
  { label: "当前在库", detail: "按全部日期及所选物料属性结存。" },
  { label: "期间收发", detail: "按所选条件统计，成交客户与去向仅筛出库。" },
];
const description = computed(() => filterDescription(applied));
const lockedKind = computed(() => !session.manager && !session.statisticsOnly && session.workstation ? session.workstation.warehouse : "");
let openOnArrival = false;
let untouchedFilterScope: string | undefined;
const sizeFields = { lengthMm: "长度", widthMm: "宽度", thicknessMm: "厚度" };
const sizeField = ref<keyof typeof sizeFields>("lengthMm"),
  dimensionKey = ref(""),
  daysOpen = ref(false);
type GroupField = { key: string; label: string; suffix?: string };
const grouping: Partial<Record<Warehouse, GroupField[]>> = {
  RAW_WOOD: [
    { key: "dryness", label: "干湿度" },
    { key: "woodGrade", label: "原木等级" },
    { key: "woodScalePct", label: "原木成数", suffix: "%" },
  ],
  PEELING: [
    { key: "grade", label: "旋切等级" },
    { key: "productionWorker", label: "生产人员" },
    { key: "customerCode", label: "客户代码" },
  ],
  DRYING: [
    { key: "customerCode", label: "客户代码" },
    { key: "densityRatio", label: "密度比" },
    { key: "productionWorker", label: "生产人员" },
  ],
  WOOD_CORE: [
    { key: "lengthMm", label: "木芯长度", suffix: " mm" },
    { key: "diameterMm", label: "木芯直径", suffix: " mm" },
  ],
};
const groupingFields = computed(() => kind.value ? grouping[kind.value] || [] : []);
const group = computed(() => groupingFields.value.find(g => g.key === dimensionKey.value) || groupingFields.value[0]);
const current = computed(() =>
  data.value?.warehouses.find((w) => w.warehouseType === kind.value),
);
const unit = computed(() => (kind.value ? warehouse(kind.value).unit : ""));
const placeName = computed(
  () =>
    session.locations.find((w) => w.id === warehouseId.value)?.warehouseName,
);
const hasHistory = computed(() =>
  session.locations.some(
    (w) =>
      (!kind.value || w.warehouseType === kind.value) &&
      (!warehouseId.value || w.id === warehouseId.value) &&
      w.actions?.includes("HISTORY"),
  ),
);
const pretty = (v: string | number | null | undefined) =>
  v == null
    ? "—"
    : decimalText(
        String(v)
          .replace(/(\.\d*?)0+$/, "$1")
          .replace(/\.$/, ""),
      );
const range = computed(() => filterRange(applied, calendar.date.value));
const instance = getCurrentInstance()?.proxy as { getOpenerEventChannel?: () => { on: (name: string, listener: (f: StatisticsFilter) => void) => void } } | null;
onLoad((q) => {
  openOnArrival = q?.filter === "1";
  if (isWarehouse(q?.warehouse)) {
    kind.value = q.warehouse;
    drilldown.value = true;
  }
  warehouseId.value = q?.warehouseId || "";
  if (isMaterialOrigin(q?.materialOrigin)) applied.materialOrigin = q.materialOrigin;
  instance?.getOpenerEventChannel?.().on("initial", f => Object.assign(applied, copyFilter(f)));
});
function query() {
  return {
    ...range.value,
    warehouseType: kind.value || undefined,
    warehouseId: warehouseId.value || undefined,
    materialOrigin: applied.materialOrigin || undefined,
    direction: movementDirection.value || undefined,
    status: movementStatus.value || undefined,
    actorId: actorId.value.trim() || undefined,
    filters: JSON.stringify(filters.value),
    modes: JSON.stringify(modes.value),
  };
}
const { loading, error, refresh } = usePage(async () => {
  if (lockedKind.value && kind.value !== lockedKind.value) Object.assign(applied, defaultFilter(lockedKind.value));
  if (untouchedFilterScope === session.currentScope() && data.value) {
    untouchedFilterScope = undefined;
    return;
  }
  untouchedFilterScope = undefined;
  calendar.sync(session.currentScope(), session.factory?.timezone);
  if (
    range.value.startDate &&
    range.value.endDate &&
    range.value.startDate > range.value.endDate
  )
    throw new Error("开始日期不能晚于结束日期");
  const [totals, flow] = await Promise.all([
    api.statistics(query()),
    hasHistory.value
      ? api.ledger({ ...query(), effectiveOnly: true, pageNum: 1, pageSize: 4 })
      : Promise.resolve({ rows: [] }),
  ]);
  data.value = totals;
  records.value = flow.rows;
  if (openOnArrival) {
    openOnArrival = false;
    openFilter();
  }
});
function choose(type: Warehouse | "", id = "") {
  if (kind.value === type && warehouseId.value === id) return;
  if (kind.value !== type) {
    applied.materialOrigin = "";
    filters.value = {};
    modes.value = {};
  }
  kind.value = type;
  warehouseId.value = id;
  applied.actorId = "";
  applied.actorName = "";
  sizeField.value = "lengthMm";
  dimensionKey.value = "";
  daysOpen.value = false;
  refresh();
}
function openFilter(override?: Period) {
  const initial = copyFilter(applied);
  const scope = session.currentScope();
  if (override) initial.period = override;
  untouchedFilterScope = scope;
  openReportFilter(initial, { context: "statistics" }, selected => {
    untouchedFilterScope = undefined;
    Object.assign(applied, selected);
  }, () => { untouchedFilterScope = undefined; });
}
function setPeriod(p: Period) {
  if (p === "自定义") return openFilter(p);
  if (p === period.value) return;
  period.value = p;
  refresh();
}
function ledger(
  type: Warehouse | "",
  direction = "",
  field = "",
  value = "",
  from = range.value.startDate,
  to = range.value.endDate,
  documentNo = "",
) {
  const terms = { ...filters.value },
    match = { ...modes.value };
  if (field) {
    terms[field] = value || "__NULL__";
    match[field] = value ? "exact" : "missing";
  }
  const params = {
    warehouse: type,
    direction: direction || movementDirection.value,
    status: movementStatus.value,
    actorId: actorId.value.trim(),
    actorName: applied.actorName,
    warehouseId: warehouseId.value,
    materialOrigin: applied.materialOrigin,
    effectiveOnly: "true",
    documentNo,
    startDate: from || "",
    endDate: to || "",
    filters: JSON.stringify(terms),
    modes: JSON.stringify(match),
  };
  go(
    "ledger",
    Object.entries(params)
      .filter(([, v]) => v)
      .map(([k, v]) => k + "=" + encodeURIComponent(v))
      .join("&"),
  );
}
function scopeDays(v: WarehouseStatistics) {
  return [...(v.daily || [])].sort((a, b) => b.date.localeCompare(a.date));
}
function sources(s: WarehouseStatistics, machine: boolean) {
  return pretty(
    sumQuantities(
      (s.sources || [])
        .filter((r) => (r.quantitySource !== "APP_INPUT") === machine)
        .map((r) => r.inboundQuantity),
    ),
  );
}
const measures = computed(() => current.value?.measures);
const moistureBasis = computed(() => {
  const basis = measures.value?.moistureBasis;
  return basis === "DRY" ? "干基" : basis === "WET" ? "湿基" : "口径待核实";
});
const metrics = computed(() => {
  const s = current.value;
  if (!s) return [];
  return [
    ["当前在库", s.currentStock],
    ["在库批次", s.currentBatches],
    ["期间入库", s.periodInbound],
    ["入库批次", s.periodInboundBatches],
    ["期间出库", s.periodOutbound],
    ["出库批次", s.periodOutboundBatches],
  ] as const;
});
</script>
<template>
  <AppShell title="分仓统计" active="statistics" :nav="!drilldown">
    <view class="stats-toolbar">
      <text class="subtext">{{ placeName || (kind ? warehouse(kind).name : "全部授权仓库") }} · {{ period }}</text>
      <button class="filter-link" :disabled="!session.ready" @click="openFilter()"><AppIcon name="filter" :size="14" color="#33dfff" />条件筛选</button>
    </view>
    <view class="quick-periods">
      <button v-for="p in quickPeriods" :key="p" :class="{ active: period === p }" @click="setPeriod(p)">{{ p }}</button>
    </view>
    <view v-if="description" class="subtext note applied-filter">{{ description }}</view>
    <AsyncState
      :loading="loading"
      :error="error"
      :empty="!data?.warehouses.length"
      empty-text="当前范围无授权仓库"
      @retry="refresh"
    >
      <view class="section-heading">
        <view class="help-heading">
          <text class="section-title">收发与结存</text>
          <HelpButton v-if="!current || !kind" title="收发与结存说明">
            <view v-for="note in stockNotes" :key="note.label" class="stock-note">
              <text class="stock-note-label">{{ note.label }}</text>{{ note.detail }}
            </view>
          </HelpButton>
        </view>
        <button v-if="kind && !lockedKind" class="link" @click="choose('')">全部库类</button>
        <text v-else class="subtext">右侧为当前在库</text>
      </view>
      <view class="report-list"
        ><ReportRow
          v-for="s in data?.warehouses"
          :key="s.warehouseType"
          :icon="s.warehouseType"
          :title="warehouse(s.warehouseType).name"
          :description="
            s.periodInbound.available
              ? '入 ' +
                pretty(s.periodInbound.value) +
                '　出 ' +
                pretty(s.periodOutbound.value) +
                ' ' +
                warehouse(s.warehouseType).unit
              : '流水未授权'
          "
          :status="
            s.warehouseType === 'RAW_WOOD' && s.currentVolumeM3 != null
              ? pretty(s.currentVolumeM3) + ' m³'
              : ''
          "
          :amount="pretty(s.currentStock.value)"
          :unit="warehouse(s.warehouseType).unit"
          @select="choose(s.warehouseType)"
      /></view>
      <template v-if="current && kind">
        <view class="panel"
          ><view class="section-heading"
            ><text class="section-title"
              >{{ warehouse(kind).name }}入库统计</text
            ><text class="subtext">{{ period }}</text></view
          >
          <view class="report-metrics"
            ><template v-for="[name, m] in metrics" :key="name"
              ><view v-if="m.available"
                ><text>{{ name }}</text
                ><strong>{{ pretty(m.value) }} {{ m.unit }}</strong></view
              ></template
            ></view
          ></view
        >
        <template v-if="hasHistory">
          <template v-if="group">
            <view class="section-heading">
              <text class="section-title">{{ group.label }} · 入库分布</text>
              <text class="subtext">数量 / 批次</text>
            </view>
            <view class="segments">
              <button v-for="field in groupingFields" :key="field.key"
                :class="{ active: group.key === field.key }" @click="dimensionKey = field.key">
                {{ field.label }}
              </button>
            </view>
            <view class="report-list">
              <ReportRow
                v-for="g in current.dimensions?.[group.key]"
                :key="g.value"
                :title="g.value ? g.value + (group.suffix || '') : '未登记'"
                :description="g.batches + ' 批'"
                :amount="pretty(g.quantity)"
                :unit="unit"
                @select="ledger(kind, 'IN', group.key, g.value)"
              />
              <view v-if="!current.dimensions?.[group.key]?.length" class="empty-row">{{ group.key === 'productionWorker' ? '当前期间暂无已确认的生产人员' : '当前期间暂无有效入库单' }}</view>
            </view>
          </template>
          <template v-if="kind === 'PEELING' || kind === 'DRYING'">
            <view class="section-heading"
              ><text class="section-title">板材尺寸分项统计</text
              ><text class="subtext">入库张数 / 批次</text></view
            >
            <view class="segments"
              ><button
                v-for="(name, f) in sizeFields"
                :key="f"
                :class="{ active: sizeField === f }"
                @click="sizeField = f"
              >
                {{ name }}
              </button></view
            >
            <view class="report-list"
              ><ReportRow
                v-for="g in current.dimensions?.[sizeField]"
                :key="g.value"
                icon="PEELING"
                :title="g.value ? g.value + ' mm' : '未登记'"
                :description="g.batches + ' 批'"
                :amount="pretty(g.quantity)"
                unit="张"
                @select="ledger(kind, 'IN', sizeField, g.value)"
              /><view
                v-if="!current.dimensions?.[sizeField]?.length"
                class="empty-row"
                >当前期间暂无有效入库单</view
              ></view
            >
          </template>
          <view class="panel">
            <view class="section-heading">
              <view class="help-heading">
                <text class="section-title">本期入库来源</text>
                <HelpButton
                  title="本期入库来源说明"
                  :content="[
                    '人工入库和机器入库按录入方式统计，同一批次只计入一种录入方式。',
                    '占比按本期入库批数计算，设备人工打码计入机器入库。',
                  ]"
                />
              </view>
            </view>
            <template v-if="current.materialOrigins?.length">
              <view v-for="o in current.materialOrigins" :key="o.materialOrigin" class="reading">
                <text>{{ originLabel(o.materialOrigin) }}</text><b>{{ pretty(o.inboundQuantity) }} {{ unit }} · {{ o.inboundBatches }} 批</b>
              </view>
            </template>
            <view class="report-metrics"
              ><view
                ><text>人工入库</text
                ><strong>{{ sources(current, false) }} {{ unit }}</strong></view
              ><view
                ><text>机器入库</text
                ><strong>{{ sources(current, true) }} {{ unit }}</strong></view
              ></view
            >
            <view
              v-for="s in current.sources?.filter((r) => r.inboundBatches > 0)"
              class="reading"
              :key="s.quantitySource"
              ><text>{{ sourceLabels[s.quantitySource] }}</text
              ><b
                >{{ pretty(s.inboundQuantity) }} {{ unit }} ·
                {{ s.inboundBatches }} 批 ·
                {{
                  batchShare(
                    s.inboundBatches,
                    current.periodInboundBatches.value,
                  )
                }}</b
              ></view
            >
          </view>
          <template
            v-if="measures && ['RAW_WOOD', 'PEELING', 'DRYING'].includes(kind)"
          >
            <view class="panel" v-if="kind !== 'RAW_WOOD'"
              ><view class="section-heading"
                ><text class="section-title">本期入库含水率</text></view
              >
              <view class="reading"
                ><text>已测 / 未测</text
                ><b
                  >{{
                    Number(measures.moistureSamples || 0) +
                    Number(measures.moistureUnverified || 0) +
                    Number(measures.moistureOtherBasis || 0)
                  }}
                  批 / {{ measures.moistureMissing }} 批</b
                ></view
              >
              <view class="reading"
                ><text>{{ moistureBasis }} · 同口径参与统计</text
                ><b>{{ measures.moistureSamples || 0 }} 批</b></view>
              <view class="reading"
                ><text>平均 / 最低 / 最高</text
                ><b v-if="!Number(measures.moistureSamples)">暂无同口径样本</b
                ><b v-else
                  >{{ pretty(measures.moistureAvg) }} /
                  {{ pretty(measures.moistureMin) }} /
                  {{ pretty(measures.moistureMax) }} %</b
                ></view
              ><view class="subtext"
                >口径待核实 {{ measures.moistureUnverified || 0 }} 批 · 其他口径
                {{ measures.moistureOtherBasis || 0 }} 批</view
              ></view
            >
            <view class="panel"
              ><view class="section-heading"
                ><text class="section-title">{{
                  kind === "RAW_WOOD" ? "本期原木方量" : "本期板材方量"
                }}</text></view
              >
              <template v-if="kind === 'RAW_WOOD'"
                ><view class="reading"
                  ><text>六公分及以上</text
                  ><b>{{ pretty(measures.volumeGe6M3) }} m³</b></view
                ><view class="reading"
                  ><text>六公分以下</text
                  ><b>{{ pretty(measures.volumeLt6M3) }} m³</b></view
                ></template
              ><view class="reading"
                ><text>合计</text
                ><b>{{ pretty(measures.volumeM3) }} m³</b></view
              ><view v-if="measures.volumeMissing" class="subtext"
                >缺少方量或尺寸 {{ measures.volumeMissing }} 批</view
              ></view
            >
          </template>
          <view class="panel"
            ><button class="disclosure" @click="daysOpen = !daysOpen">
              {{ daysOpen ? "▾" : "▸" }} 每日收发明细 ·
              {{ current.daily?.length || 0 }} 天</button
            ><template v-if="daysOpen"
              ><button
                v-for="d in scopeDays(current)"
                class="reading"
                :key="d.date"
                @click="ledger(kind, '', '', '', d.date, d.date)"
              >
                <text>{{ d.date }}</text
                ><b
                  >入 {{ pretty(d.inboundQuantity) }} · 出
                  {{ pretty(d.outboundQuantity) }} {{ unit }}</b
                >
              </button></template
            ></view
          >
        </template>
        <view class="section-heading">
          <view class="help-heading">
            <text class="section-title">实体仓明细</text>
            <HelpButton title="实体仓统计说明">
              <view v-for="note in stockNotes" :key="note.label" class="stock-note">
                <text class="stock-note-label">{{ note.label }}</text>{{ note.detail }}
              </view>
            </HelpButton>
          </view>
        </view>
        <view class="report-list"
          ><ReportRow
            v-for="w in current.physicalWarehouses"
            :key="w.warehouseId"
            :icon="kind"
            :title="w.warehouseName"
            :description="
              '期间入 ' +
              pretty(w.inboundQuantity) +
              ' · 出 ' +
              pretty(w.outboundQuantity) +
              ' ' +
              unit
            "
            :status="
              kind === 'RAW_WOOD' && w.currentVolumeM3 != null
                ? pretty(w.currentVolumeM3) + ' m³'
                : ''
            "
            :amount="pretty(w.currentQuantity)"
            :unit="unit"
            @select="choose(kind, w.warehouseId)"
        /></view>
        <ReportTrend
          v-if="warehouseId && hasHistory"
          :days="current.daily || []"
          :unit="unit"
          @period="(from, to) => ledger(kind, '', '', '', from, to)"
        />
      </template>
      <template v-if="hasHistory"
        ><view class="section-heading"
          ><text class="section-title">期间单据</text
          ><button class="link" @click="ledger(kind)">查看全部</button></view
        ><view class="report-list"
          ><ReportRow
            v-for="r in records"
            :key="r.direction + r.id"
            :title="
              warehouse(r.warehouseType).name +
              ' · ' +
              (r.direction === 'IN' ? '入库' : '出库')
            "
            :description="
              r.warehouseName +
              ' · ' +
              timeText(r.businessAtMs, session.factory?.timezone, 'YYYY/MM/DD HH:mm')
            "
            :amount="pretty(r.quantity)"
            :unit="warehouse(r.warehouseType).unit"
            :warm="r.direction === 'OUT'"
            @select="
              ledger(
                r.warehouseType,
                r.direction,
                '',
                '',
                range.startDate,
                range.endDate,
                r.documentNo || r.recordNo,
              )
            "
          /><view v-if="!records.length" class="empty-row"
            >当前条件无单据</view
          ></view
        ></template
      >
      <button
        v-if="session.canSeeShipments"
        class="link"
        @click="go('customers')"
      >
        查看客户出货
      </button>
    </AsyncState>
  </AppShell>
</template>
<style scoped lang="scss">
@import "../../styles/report.scss";
.stock-note + .stock-note { margin-top: 12px; }
.stock-note-label { color: #f0fbff; font-weight: 600; }
.stats-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 7px; margin: 0 0 8px; }
.filter-link { display: inline-flex; align-items: center; gap: 4px; margin: 0; padding: 2px 0; border: 0; background: transparent; color: #33dfff; font-size: 12px; line-height: 20px; }
.filter-link::after { border: 0; }
.stats-toolbar .subtext { font-size: 11px; color: #91b5cc; }
.quick-periods { display: flex; gap: 5px; margin: 12px 0; }
.quick-periods button { flex: 1; margin: 0; text-align: center; border: 1px solid #1a516b; border-radius: 8px; background: #052a42; color: #9ac7da; padding: 6px 3px; min-height: 33px; font-size: 11px; line-height: 1.5; white-space: nowrap; }
.quick-periods button.active { border-color: #30c8e8; background: #0a5068; color: #b3f4ff; font-weight: 600; }
.applied-filter { overflow-wrap: anywhere; border: 1px solid #16485f; background: #082e44; color: #a4cadb; border-radius: 10px; line-height: 1.7; }
</style>
