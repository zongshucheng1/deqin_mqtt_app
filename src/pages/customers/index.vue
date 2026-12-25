<script setup lang="ts">
import { computed, ref } from "vue";
import AppShell from "../../components/AppShell.vue";
import AppIcon from "../../components/AppIcon.vue";
import ReportRow from "../../components/ReportRow.vue";
import AsyncState from "../../components/AsyncState.vue";
import { openReportFilter } from "../../composables/report-filter";
import { copyFilter, defaultFilter, filterRange } from "../../domain/statistics-filter";
import { useFactoryDate } from "../../composables/factory-date";
import { errorText, go, usePage } from "../../composables/page";
import {
  decimalText,
  timeText,
  shiftDate,
} from "../../domain/format";
import type {
  CustomerShipment,
  LedgerMovement,
  WarehouseStatistics,
} from "../../domain/types";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";

const session = useSession(),
  calendar = useFactoryDate(),
  date = calendar.date;
const filter = ref(defaultFilter("DRYING"));
filter.value.direction = "OUT";
const selected = ref("");
const range = computed(() => filterRange(filter.value, date.value));
const rows = ref<CustomerShipment[]>([]),
  page = ref(1),
  total = ref(0),
  moreBusy = ref(false),
  actionError = ref("");
const selectedTotal = ref<CustomerShipment>(),
  movements = ref<LedgerMovement[]>([]);
const trend = ref<NonNullable<WarehouseStatistics["daily"]>>([]),
  trendError = ref("");
const maximum = computed(() =>
  Math.max(1, ...trend.value.map((day) => Number(day.outboundQuantity))),
);
const specFields = [
  "boardAttribute",
  "lengthMm",
  "widthMm",
  "thicknessMm",
  "grade",
] as const;
let applied: Record<string, unknown> = {};
let untouchedFilterScope: string | undefined;
const { loading, error, refresh, revision } = usePage(async () => {
  if (!session.canSeeShipments)
    throw new Error("当前账号没有烘干仓出库记录查看权限");
  calendar.sync(session.currentScope(), session.factory?.timezone);
  if (untouchedFilterScope === session.currentScope()) {
    untouchedFilterScope = undefined;
    return;
  }
  untouchedFilterScope = undefined;
  actionError.value = "";
  const f = filter.value;
  const terms = { ...f.filters }, match = { ...f.modes };
  if (selected.value) {
    terms.customerName = selected.value;
    match.customerName = "exact";
  }
  applied = {
    warehouseType: "DRYING",
    warehouseId: f.warehouseId || undefined,
    materialOrigin: f.materialOrigin || undefined,
    direction: "OUT",
    actorId: f.actorId || undefined,
    status: f.status || undefined,
    ...range.value,
    filters: JSON.stringify(terms),
    modes: JSON.stringify(match),
    customerName: selected.value || undefined,
    groupBy: selected.value ? "spec" : undefined,
    pageSize: 20,
  };
  const dates = range.value,
    end = dates.endDate || date.value;
  const first = shiftDate(end, "日", -9);
  trendError.value = "";
  const chart = selected.value
    ? api
        .statistics({
          ...applied,
          startDate:
            dates.startDate && dates.startDate > first
              ? dates.startDate
              : first,
          endDate: end,
        })
        .then(
          (result) =>
            result.warehouses.find((w) => w.warehouseType === "DRYING")
              ?.daily || [],
        )
        .catch((e) => {
          trendError.value = errorText(e);
          return [];
        })
    : Promise.resolve([]);
  const [result, shipments, aggregate, days] = await Promise.all([
    api.customerShipments({ ...applied, pageNum: 1 }),
    selected.value
      ? api.ledger({
          ...applied,
          effectiveOnly: true,
          pageSize: 4,
          pageNum: 1,
        })
      : Promise.resolve({ rows: [] }),
    selected.value
      ? api.customerShipments({
          ...applied,
          groupBy: undefined,
          pageNum: 1,
          pageSize: 1,
        })
      : Promise.resolve({ rows: [] }),
    chart,
  ]);
  trend.value = days;
  selectedTotal.value = aggregate.rows[0];
  movements.value = shipments.rows;
  rows.value = result.rows;
  page.value = 1;
  total.value = result.total;
});
async function more() {
  if (moreBusy.value || loading.value) return;
  moreBusy.value = true;
  const revisionAtRead = revision.value;
  try {
    const result = await api.customerShipments({
      ...applied,
      pageNum: page.value + 1,
    });
    if (revision.value === revisionAtRead) {
      rows.value.push(...result.rows);
      page.value++;
      total.value = result.total;
    }
  } catch (e) {
    if (revision.value === revisionAtRead) actionError.value = errorText(e);
  } finally {
    moreBusy.value = false;
  }
}
function openFilter() {
  const previous = copyFilter(filter.value);
  const customer = selected.value;
  untouchedFilterScope = session.currentScope();
  openReportFilter(previous, { context: "customer", validOnly: true, fixedDirection: "OUT", fixedCustomer: customer || undefined }, value => {
    untouchedFilterScope = undefined;
    if (customer) {
      // A detail page pins its customer independently of the rank's text/exact search.
      delete value.filters.customerName;
      delete value.modes.customerName;
      if (previous.filters.customerName) value.filters.customerName = previous.filters.customerName;
      if (previous.modes.customerName) value.modes.customerName = previous.modes.customerName;
    }
    filter.value = value;
  }, () => { untouchedFilterScope = undefined; });
}
function selectCustomer(name: string) {
  selected.value = name;
  refresh();
}
function drill(
  row: CustomerShipment,
  wholeCustomer = false,
  documentId = "",
  documentNo = "",
  day = "",
) {
  const f = filter.value;
  const terms = { ...f.filters, customerName: row.customerName } as Record<
    string,
    string
  >;
  const match = { ...f.modes, customerName: "exact" } as Record<
    string,
    string
  >;
  for (const key of wholeCustomer ? [] : specFields) {
    const value = row[key];
    terms[key] = value == null || value === "" ? "__NULL__" : String(value);
    match[key] = value == null || value === "" ? "missing" : "exact";
  }
  const params = {
    warehouse: "DRYING",
    warehouseId: f.warehouseId,
    materialOrigin: f.materialOrigin,
    direction: "OUT",
    startDate: day || range.value.startDate || "",
    endDate: day || range.value.endDate || "",
    actorId: f.actorId,
    actorName: f.actorName,
    status: f.status,
    effectiveOnly: "true",
    documentId,
    documentNo,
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
function specText(row: CustomerShipment) {
  return [
    row.boardAttribute || "未登记属性",
    [row.lengthMm, row.widthMm, row.thicknessMm]
      .map((v) => v || "—")
      .join(" × ") + " mm",
    row.grade || "未登记等级",
  ].join(" · ");
}
</script>
<template>
  <AppShell :title="selected || '客户管理'" back>
    <view class="row report-toolbar"
      ><text class="subtext">{{ filter.period }}{{ selected ? "" : " · " + total + " 家往来客户" }}</text
      ><button class="filter-link" @click="openFilter"><AppIcon name="filter" :size="14" color="#33dfff" />条件筛选</button></view
    >
    <button v-if="selected" class="link" @click="selectCustomer('')">返回客户</button>
    <AsyncState
      :loading="loading"
      :error="error"
      :empty="!rows.length"
      empty-text="当前条件下没有有效的烘干出库单"
      @retry="refresh"
    >
      <view v-if="selected && selectedTotal" class="panel"
        ><view class="report-metrics"
          ><view
            ><text>出货张数</text
            ><strong>{{ decimalText(selectedTotal.quantity) }} 张</strong></view
          ><view
            ><text>出货批数</text
            ><strong>{{ selectedTotal.batches }} 批</strong></view
          ></view
        ></view
      >
      <view v-if="selectedTotal && trend.length" class="customer-trend"
        ><text class="subtext">最近 {{ trend.length }} 天出货 · 张</text
        ><view class="spark"
          ><button
            v-for="d in trend"
            :key="d.date"
            :aria-label="d.date + ' 出货 ' + d.outboundQuantity + ' 张'"
            @click="drill(selectedTotal!, true, '', '', d.date)"
          >
            <view
              :style="{
                height:
                  Number(d.outboundQuantity) > 0
                    ? Math.max(
                        4,
                        Math.round(
                          (100 * Number(d.outboundQuantity)) / maximum,
                        ),
                      ) + '%'
                    : '1px',
              }"
            /></button></view
      ></view>
      <view v-if="trendError" class="subtext"
        >出货趋势读取失败 · {{ trendError }}</view
      >
      <view class="section-heading"
        ><text class="section-title">{{
          selected ? "出货规格" : "客户出货排行"
        }}</text
        ><text class="subtext"
          >共 {{ total }} {{ selected ? "项" : "家" }}</text
        ></view
      >
      <view class="report-list"
        ><ReportRow
          v-for="(row, index) in rows"
          :key="index"
          :title="selected ? specText(row) : row.customerName"
          :icon="selected ? 'PEELING' : 'mine'"
          :description="
            '最近出货 ' + timeText(row.latestAtMs, session.factory?.timezone)
          "
          :amount="decimalText(row.quantity)"
          unit="张"
          :status="row.batches + ' 批'"
          @select="selected ? drill(row) : selectCustomer(row.customerName)"
      /></view>
      <button
        v-if="rows.length < total"
        class="secondary"
        :disabled="moreBusy"
        @click="more"
      >
        加载更多
      </button>
      <template v-if="selected && selectedTotal"
        ><view class="section-heading"
          ><text class="section-title">最近出货单</text
          ><button class="link" @click="drill(selectedTotal, true)">
            全部出货单
          </button></view
        >
        <view class="report-list"
          ><ReportRow
            v-for="r in movements"
            :key="r.id"
            :title="r.documentNo || r.recordNo"
            :description="
              r.warehouseName +
              ' · ' +
              timeText(r.businessAtMs, session.factory?.timezone, 'YYYY/MM/DD HH:mm')
            "
            :amount="decimalText(r.quantity)"
            unit="张"
            warm
            @select="
              drill(selectedTotal!, true, r.id, r.documentNo || r.recordNo)
            " /></view
      ></template>
    </AsyncState>
    <view v-if="actionError" class="error-box">{{ actionError }}</view>
  </AppShell>
</template>
<style scoped lang="scss">
@import "../../styles/report.scss";
.filter-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin: 0;
  padding: 2px 0;
  border: 0;
  background: transparent;
  color: #33dfff;
  font-size: 12px;
  line-height: 20px;
}
.filter-link::after { border: 0; }
.customer-trend {
  padding: 7px 12px;
  background: #093344;
  border: 1px solid #1f5265;
  border-radius: 10px;
}
.spark {
  display: flex;
  gap: 4px;
  height: 35px;
  margin-top: 6px;
}
.spark button {
  display: flex;
  flex: 1;
  align-items: flex-end;
  padding: 0;
  margin: 0;
  border: 0;
  background: transparent;
}
.spark button view {
  width: 100%;
  background: #27c2dd;
  border-radius: 3px 3px 0 0;
}
</style>
