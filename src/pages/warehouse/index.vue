<script setup lang="ts">
import DeviceFilter from "../../components/DeviceFilter.vue";
import AppArrow from "../../components/AppArrow.vue";
import AppIcon from "../../components/AppIcon.vue";
import { ref, computed, nextTick } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import PeriodPicker from "../../components/PeriodPicker.vue";
import ReportRow from "../../components/ReportRow.vue";
import RecordCard from "../../components/RecordCard.vue";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";
import { useFactoryDate } from "../../composables/factory-date";
import { usePage, go } from "../../composables/page";
import type { RecordItem, Warehouse, Statistics } from "../../domain/types";
import {
  warehouses,
  warehouse,
  isWarehouse,
  sourceFilters,
  originOptions,
} from "../../domain/warehouse";
import { periodRange, decimalText, type Period } from "../../domain/format";
const calendar = useFactoryDate();
const kind = ref<Warehouse>("RAW_WOOD"),
  period = ref<Period>("周"),
  date = calendar.date,
  source = ref(""),
  origin = ref<(typeof originOptions)[number]["value"]>(""),
  records = ref<RecordItem[]>([]),
  stats = ref<Statistics>(),
  page = ref(1),
  total = ref(0),
  moreBusy = ref(false),
  session = useSession();
const allowed = computed(() => warehouses.filter(w => session.warehouseTypes.includes(w.code)));
const deviceId = ref(""), warehouseId=ref("");
const scopeQuery=computed(()=>"warehouse="+kind.value+(origin.value ? "&materialOrigin="+origin.value : "")+(warehouseId.value ? "&warehouseId="+encodeURIComponent(warehouseId.value) : ""));
const info = computed(() => warehouse(kind.value)),
  summary = computed(() =>
    stats.value?.warehouses.find((w) => w.warehouseType === kind.value),
  );
onLoad((query) => {
  warehouseId.value=String(query?.warehouseId||"");
  if (isWarehouse(query?.warehouse)) kind.value = query!.warehouse;
});
const { loading, error, refresh, revision } = usePage(async () => {
  calendar.sync(session.currentScope(), session.factory?.timezone);
  if (!allowed.value.some(w => w.code === kind.value)) {
    if (!allowed.value.length) throw new Error("当前账号未分配仓库岗位");
    kind.value = allowed.value[0].code;
    deviceId.value = "";
  }
  page.value = 1;
  const [s, r] = await Promise.all([
    api.statistics({ materialOrigin: origin.value || undefined, ...periodRange(period.value, date.value), warehouseType: kind.value, warehouseId:warehouseId.value||undefined, deviceId: deviceId.value || undefined }),
    session.locations.some(w => w.warehouseType === kind.value && w.actions?.includes("HISTORY")) ? api.records({
      warehouseType: kind.value,
      warehouseId:warehouseId.value||undefined,
      deviceId: deviceId.value || undefined,
      ...periodRange(period.value, date.value),
      quantitySource: source.value as any,
      materialOrigin: origin.value || undefined,
      pageNum: 1,
      pageSize: 20,
    }) : Promise.resolve({ rows:[], total:0 }),
  ]);
  stats.value = s;
  records.value = r.rows;
  total.value = r.total;
});
async function select(e: any) {
  deviceId.value = "";
  warehouseId.value="";
  kind.value = allowed.value[Number(e.detail.value)].code;
  source.value = "";
  origin.value = "";
  await refresh();
}
async function changed() {
  await nextTick();
  refresh();
}
async function more() {
  if (moreBusy.value) return;
  const generation = revision.value;
  moreBusy.value = true;
  try {
    const r = await api.records({
      warehouseType: kind.value,
      warehouseId:warehouseId.value||undefined,
      deviceId: deviceId.value || undefined,
      ...periodRange(period.value, date.value),
      quantitySource: source.value as any,
      materialOrigin: origin.value || undefined,
      pageNum: page.value + 1,
      pageSize: 20,
    });
    if (generation !== revision.value) return;
    records.value.push(...r.rows);
    page.value++;
    total.value = r.total;
  } catch (e) {
    if (generation === revision.value) error.value = (e as Error).message;
  } finally {
    moreBusy.value = false;
  }
}
</script>
<template>
  <AppShell :title="info.name" active="warehouse"
    ><template #right
      ><button class="link" @click="go('ledger', scopeQuery)">
        查记录
      </button></template
    ><picker
      :range="allowed"
      range-key="name"
      :value="allowed.findIndex((w) => w.code === kind)"
      @change="select"
      ><view class="input-box picker-value"
        ><text class="picker-label">{{ info.name }}</text
        ><view class="picker-affordance"
          ><text class="subtext">切换仓库</text><AppArrow /></view
        ></view
      ></picker
    ><picker :range="originOptions" range-key="label" aria-label="物料来源"
      :value="originOptions.findIndex(o => o.value === origin)" @change="origin = originOptions[Number($event.detail.value)].value; changed()">
      <view class="input-box picker-value">{{ originOptions.find(o => o.value === origin)?.label }}<AppArrow /></view>
    </picker><DeviceFilter v-model="deviceId" :warehouse="kind" @change="changed" /><view class="gap" /><view
      v-if="summary && !loading && !error"
      class="panel hero"
      ><view class="label"
        >当前在库数量<text class="subtext" style="float: right"
          >全部日期</text
        ></view
      ><view v-if="summary.currentStock.available" class="big-value"
        >{{
          decimalText(
            summary.currentStock.value!,
            kind === "WHITE_BARK" ? 3 : 0,
          )
        }}<text class="unit">{{ info.unit }}</text></view
      ><view v-if="kind==='RAW_WOOD' && summary.currentVolumeM3!=null" class="subtext">在库方量 {{decimalText(summary.currentVolumeM3)}} m³</view><view class="metric-grid two"
        ><view v-if="summary.currentBatches.available"
          ><text class="metric-label">在库批次</text
          ><text class="metric-value"
            >{{ summary.currentBatches.value
            }}<text class="unit">批</text></text
          ></view
        ><view
          ><text class="metric-label">记录渠道</text
          ><text class="metric-value" style="font-size: 12px">{{
            kind === "PEELING" || kind === "DRYING" ? "人工 / 机器" : "人工录入"
          }}</text></view
        ></view
      ></view
    ><view class="button-row"
        ><button v-if="session.inboundTypes.includes(kind) && (session.manager || (session.workstation?.direction === 'IN' && session.workstation.warehouse === kind))" class="primary" @click="go('entry', 'warehouse=' + kind)">
        ＋ 新增入库</button
      ><button v-if="session.outboundTypes.includes(kind)" class="secondary" @click="go('scan', 'warehouse=' + kind)">
        <AppIcon name="qr-scan" :size="20" color="#c2e7f3" aria-hidden="true" />
        <text>扫码出库</text>
      </button></view
    ><view v-if="summary?.physicalWarehouses?.length" class="section-heading"><text class="section-title">实体仓明细</text><button class="link" @click="go('statistics',scopeQuery)">分仓统计</button></view>
    <view v-if="summary?.physicalWarehouses?.length" class="report-list"><ReportRow v-for="w in summary.physicalWarehouses" :key="w.warehouseId" :icon="kind" :title="w.warehouseName" :description="'期间入 '+(w.inboundQuantity??'—')+' · 出 '+(w.outboundQuantity??'—')+' '+info.unit" :status="kind==='RAW_WOOD' && w.currentVolumeM3!=null?w.currentVolumeM3+' m³':''" :amount="String(w.currentQuantity??'—')" :unit="info.unit" @select="go('statistics','warehouse='+kind+'&warehouseId='+w.warehouseId+'&materialOrigin='+origin)"/></view>
    <PeriodPicker
      v-model:period="period"
      v-model:date="date"
      @change="changed"
    /><view v-if="kind === 'PEELING' || kind === 'DRYING'" class="chip-row"
      ><button
        v-for="[s, label] in sourceFilters.slice(0, 3)"
        :key="s"
        class="chip"
        :class="{ active: source === s }"
        @click="
          source = s;
          refresh();
        "
      >
        {{ label }}
      </button></view
    ><view
      v-if="summary && !loading && !error"
      class="metric-grid"
      style="margin: 16px 0"
      ><view v-if="summary.periodInbound.available"
        ><text class="metric-label">本期入库</text
        ><text class="metric-value"
          >{{ summary.periodInbound.value
          }}<text class="unit">{{ info.unit }}</text></text
        ></view
      ><view v-if="summary.periodOutbound.available"
        ><text class="metric-label">本期出库</text
        ><text class="metric-value"
          >{{ summary.periodOutbound.value
          }}<text class="unit">{{ info.unit }}</text></text
        ></view
      ><view v-if="summary.periodInboundBatches.available"
        ><text class="metric-label">入库批次</text
        ><text class="metric-value"
          >{{ summary.periodInboundBatches.value
          }}<text class="unit">批</text></text
        ></view
      ></view
    ><view class="section-heading"
      ><text class="section-title">本期入库批次</text
      ><text class="subtext">{{ total }} 批</text></view
    ><AsyncState
      :loading="loading"
      :error="error"
      :empty="!records.length"
      @retry="refresh"
      ><RecordCard v-for="r in records" :key="r.id" :record="r" /><button
        v-if="records.length < total"
        class="load-more"
        :loading="moreBusy"
        @click="more"
      >
        加载更多
      </button></AsyncState
    ></AppShell
  >
</template>
<style scoped lang="scss">@import '../../styles/report.scss';</style>
