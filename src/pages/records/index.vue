<script setup lang="ts">
import DeviceFilter from "../../components/DeviceFilter.vue";
import AppArrow from "../../components/AppArrow.vue";
import { ref, nextTick, computed, reactive } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import PeriodPicker from "../../components/PeriodPicker.vue";
import RecordCard from "../../components/RecordCard.vue";
import RecordDetail from "../../components/RecordDetail.vue";
import { useWideLayout } from "../../composables/layout";
import { useUnsavedExit, useGuardedBack } from "../../composables/unsaved";
import type { RecordItem, Warehouse } from "../../domain/types";
import { drynessOptions, woodGrades, woodScaleField, densityRatioField, validateField } from "../../domain/forms";
import { warehouses, isWarehouse, sourceFilters, originOptions } from "../../domain/warehouse";
import { periodRange, type Period } from "../../domain/format";
import { useFactoryDate } from "../../composables/factory-date";
import { useSession } from "../../stores/session";
import { api } from "../../services/api";
import { usePage, errorText, toast } from "../../composables/page";
import { usePageVisible } from "../../composables/page-visible";
const pageVisible = usePageVisible();
const session = useSession(),
  calendar = useFactoryDate();
const kind = ref<Warehouse | "">(""),
  status = ref(""),
  source = ref(""),
  origin = ref(""),
  keyword = ref(""),
  rawRecordNo = ref(""), peelingRecordNo = ref(""), customerName = ref(""),
  period = ref<Period>("全部"),
  date = calendar.date,
  records = ref<RecordItem[]>([]),
  total = ref(0),
  page = ref(1),
  moreBusy = ref(false),
  selectedId = ref("");
const wide = useWideLayout();
const detail = ref<{
  dirty: boolean;
  busy: boolean;
  editing: boolean;
  closeEditing: () => Promise<void>;
}>();
const editingBusy = computed(() => !!detail.value?.busy),
  dirty = computed(() => !!detail.value?.dirty);
const exit = useUnsavedExit(dirty, editingBusy);
useGuardedBack(exit, dirty, editingBusy, {
  isOpen: () => !!detail.value?.editing,
  close: async () => {
    await detail.value?.closeEditing();
  },
});
async function selectRecord(id: string) {
  if (id === selectedId.value) return;
  const scope = session.currentScope();
  if (!(await exit.allowLeave())) return;
  if (scope === session.currentScope() && !editingBusy.value) selectedId.value = id;
  exit.reset();
}
const deviceId = ref("");
const storageAreaId = ref("");
const grades = ["全部等级", ...woodGrades], drynessChoices = ["全部干湿度", ...drynessOptions];
const woodGrade = ref(""), dryness = ref(""), woodScalePct = ref("");
const customerCode = ref(""), densityRatio = ref("");
const boards = computed(() => kind.value === "PEELING" || kind.value === "DRYING");
function clearMaterialFilters() {
  origin.value = "";
  storageAreaId.value = "";
  woodGrade.value = "";
  dryness.value = "";
  woodScalePct.value = "";
  customerCode.value = "";
  densityRatio.value = "";
  rawRecordNo.value = "";
  peelingRecordNo.value = "";
  customerName.value = "";
}
const areas = ref<{ id: string; name: string }[]>([]);
const areaError = ref("");
async function loadAreas() {
  areaError.value = "";
  const warehouseType = kind.value;
  if (!warehouseType) return;
  const scope = session.currentScope();
  const places = session.locations.filter(w => w.warehouseType === warehouseType &&
    w.actions?.some(a => a === "HISTORY" || a === "STOCK"));
  const all = [{ id: "", name: "全部存放区域" }, { id: "0", name: "未分区" }];
  try {
    const lists = await Promise.all(places.map(async place =>
      (await api.storageAreas(place.id)).map(area => ({ id: area.id, name: place.warehouseName + " · " + area.areaName }))));
    if (scope !== session.currentScope() || kind.value !== warehouseType) return;
    areas.value = [...all, ...lists.flat()];
    if (!areas.value.some(a => a.id === storageAreaId.value)) storageAreaId.value = "";
  } catch (e) {
    if (scope !== session.currentScope() || kind.value !== warehouseType) return;
    areas.value = all;
    storageAreaId.value = "";
    areaError.value = errorText(e);
  }
}
const warehouseOptions = computed(() => [{ code: "", name: "全部授权仓库" }, ...warehouses.filter(w => session.warehouseTypes.includes(w.code))]);
onLoad((q) => {
  if (isWarehouse(q?.warehouse)) kind.value = q!.warehouse;
});
const query = () => ({
  warehouseType: kind.value || undefined,
  storageAreaId: storageAreaId.value || undefined,
  dryness: dryness.value || undefined,
  woodGrade: woodGrade.value || undefined,
  woodScalePct: woodScalePct.value.trim() || undefined,
  customerCode: customerCode.value.trim() || undefined,
  densityRatio: densityRatio.value.trim() || undefined,
  deviceId: deviceId.value || undefined,
  rawRecordNo: rawRecordNo.value.trim() || undefined,
  peelingRecordNo: peelingRecordNo.value.trim() || undefined,
  customerName: customerName.value.trim() || undefined,
  stockStatus: status.value || undefined,
  quantitySource: source.value || undefined,
  materialOrigin: origin.value || undefined,
  ...periodRange(period.value, date.value),
  keyword: keyword.value.trim(),
  pageSize: 20,
});
let appliedQuery = query();
const filters = reactive({
  kind, status, source, origin, keyword, rawRecordNo, peelingRecordNo, customerName, period, date,
  deviceId, storageAreaId, woodGrade, dryness, woodScalePct, customerCode, densityRatio,
});
let appliedFilters = { ...filters }, appliedScope = "";
async function beforeRefresh(source: "action" | "show" | "pull") {
  if (appliedScope !== session.currentScope()) return true;
  if (!editingBusy.value && !dirty.value) return true;
  if (source === "show") return false;
  const allowed = await exit.allowLeave();
  exit.reset();
  if (allowed && !editingBusy.value) return true;
  if (appliedScope === session.currentScope()) Object.assign(filters, appliedFilters);
  return false;
}
const { loading, error, refresh, revision } = usePage(async () => {
  const invalid = validateField({ ...woodScaleField, required: false }, woodScalePct.value.trim()) ||
    validateField(densityRatioField, densityRatio.value.trim());
  if (invalid) throw new Error(invalid);
  calendar.sync(session.currentScope(), session.factory?.timezone);
  exit.reset();
  page.value = 1;
  await loadAreas();
  appliedQuery = query();
  const r = await api.records({ ...appliedQuery, pageNum: 1 } as any);
  appliedScope = session.currentScope();
  appliedFilters = { ...filters };
  records.value = r.rows;
  total.value = r.total;
  if (!r.rows.some((record) => record.id === selectedId.value))
    selectedId.value = r.rows[0]?.id || "";
}, beforeRefresh);
async function changed() {
  await nextTick();
  refresh();
}
function reset() {
  kind.value = "";
  clearMaterialFilters();
  deviceId.value = "";
  status.value = "";
  source.value = "";
  keyword.value = "";
  period.value = "全部";
  calendar.reset();
  refresh();
}
async function more() {
  if (moreBusy.value) return;
  const generation = revision.value;
  moreBusy.value = true;
  try {
    const r = await api.records({
      ...appliedQuery,
      pageNum: page.value + 1,
    } as any);
    if (generation !== revision.value) return;
    records.value.push(...r.rows);
    total.value = r.total;
    page.value++;
  } catch (e) {
    if (generation === revision.value) {
      if (dirty.value || editingBusy.value) toast(errorText(e));
      else error.value = errorText(e);
    }
  } finally {
    moreBusy.value = false;
  }
}
</script>
<template>
  <AppShell title="记录查询" active="records" :wide="wide"
    ><template #right
      ><button class="link" @click="reset">重置</button></template
    ><view class="input-box"
      ><input
        v-model="keyword"
        aria-label="按单号或业务字段搜索"
        confirm-type="search"
        placeholder="单号 / 供应商 / 机号 / 业务字段"
        placeholder-style="color:#739bb0"
        maxlength="100"
        @confirm="refresh"
      /><button class="link" @click="refresh">搜索</button></view
    ><view class="gap" /><picker
      :range="warehouseOptions"
      range-key="name"
      :value="warehouseOptions.findIndex((w) => w.code === kind)"
      @change="
        clearMaterialFilters(); deviceId = ''; kind = warehouseOptions[Number($event.detail.value)].code as
          | Warehouse
          | '';
        refresh();
      "
      ><view class="input-box picker-value"
        ><text class="picker-label">{{ warehouseOptions.find((w) => w.code === kind)?.name }}</text
        ><AppArrow /></view
      ></picker
    ><template v-if="kind === 'RAW_WOOD'">
      <view class="material-filters">
        <picker aria-label="原木等级" :range="grades" :value="Math.max(0, grades.indexOf(woodGrade))"
          @change="woodGrade = Number($event.detail.value) ? grades[Number($event.detail.value)] : ''; refresh()">
          <view class="input-box picker-value">{{ woodGrade || grades[0] }}<AppArrow /></view>
        </picker>
        <picker aria-label="干湿度" :range="drynessChoices" :value="Math.max(0, drynessChoices.indexOf(dryness))"
          @change="dryness = Number($event.detail.value) ? drynessChoices[Number($event.detail.value)] : ''; refresh()">
          <view class="input-box picker-value">{{ dryness || drynessChoices[0] }}<AppArrow /></view>
        </picker>
      </view>
      <view class="input-box"><input v-model="woodScalePct" aria-label="原木成数" type="digit" placeholder="原木成数（0 至 100）" confirm-type="search" @confirm="refresh" />%</view>
    </template>
    <template v-if="kind">
      <picker :range="areas" range-key="name" :value="Math.max(0, areas.findIndex(a => a.id === storageAreaId))"
        aria-label="存放区域" :disabled="loading" @change="storageAreaId = areas[Number($event.detail.value)].id; refresh()">
        <view class="input-box picker-value">{{ areas.find(a => a.id === storageAreaId)?.name || "全部存放区域" }}<AppArrow /></view>
      </picker>
      <view v-if="areaError" class="error-box">{{ areaError }}</view>
    </template>
    <template v-if="boards || (!kind && session.warehouseTypes.some(w => w === 'DRYING' || w === 'PEELING'))">
      <view class="input-box"><input v-model="rawRecordNo" maxlength="64" placeholder="按原木来源单号查询" confirm-type="search" @confirm="refresh" /></view>
      <view v-if="boards" class="input-box"><input v-model="customerCode" aria-label="客户代码" maxlength="32" placeholder="按客户代码查询" confirm-type="search" @confirm="refresh" /></view>
    </template>
    <template v-if="kind === 'DRYING' || (!kind && session.warehouseTypes.includes('DRYING'))">
      <view class="input-box"><input v-model="peelingRecordNo" maxlength="64" placeholder="按旋切来源单号查询" confirm-type="search" @confirm="refresh" /></view>
      <view v-if="kind === 'DRYING'" class="input-box"><input v-model="densityRatio" aria-label="密度比" type="digit" placeholder="按密度比查询" confirm-type="search" @confirm="refresh" /></view>
      <view class="input-box"><input v-model="customerName" maxlength="100" placeholder="按成交客户查询" confirm-type="search" @confirm="refresh" /></view>
    </template>
    <view class="chip-row"
      ><button
        v-for="[value, label] in [
          ['', '全部状态'],
          ['IN_STOCK', '在库'],
          ['OUTBOUND', '已出库'],
        ]"
        :key="value"
        class="chip"
        :class="{ active: status === value }"
        @click="
          status = value;
          refresh();
        "
      >
        {{ label }}
      </button></view
    ><picker
      :range="sourceFilters.map((x) => x[1])"
      :value="sourceFilters.findIndex((x) => x[0] === source)"
      @change="
        source = sourceFilters[Number($event.detail.value)][0];
        refresh();
      "
      ><view class="input-box picker-value"
        ><text class="picker-label">{{ sourceFilters.find((x) => x[0] === source)?.[1] }}</text
        ><AppArrow /></view
      ></picker
    ><picker :range="originOptions" range-key="label" aria-label="物料来源"
        :value="originOptions.findIndex(o => o.value === origin)" @change="origin = originOptions[Number($event.detail.value)].value; changed()">
      <view class="input-box picker-value">{{ originOptions.find(o => o.value === origin)?.label }}<AppArrow /></view>
    </picker><DeviceFilter v-model="deviceId" :warehouse="kind" @change="changed" /><PeriodPicker
      v-model:period="period"
      v-model:date="date"
      @change="changed"
    /><view class="section-heading"
      ><text class="section-title">查询结果</text
      ><text class="subtext">{{ total }} 批</text></view
    ><view class="records-layout" :class="{ split: wide }"
      ><view class="records-list"
        ><AsyncState
          :loading="loading"
          :error="error"
          :empty="!records.length"
          @retry="refresh"
          ><RecordCard
            v-for="record in records"
            :key="record.id"
            :record="record"
            :select-mode="wide"
            :selected="wide && selectedId === record.id"
            @select="selectRecord"
          /><button
            v-if="records.length < total"
            class="load-more"
            :loading="moreBusy"
            @click="more"
          >
            加载更多
          </button></AsyncState
        ></view
      ><view v-if="wide || detail?.editing || dirty || editingBusy" class="records-detail-pane"
        ><template v-if="!loading && !error && selectedId"
          ><view class="section-heading"
            ><text class="section-title">批次详情</text></view
          ><RecordDetail
            ref="detail"
            :key="revision + ':' + selectedId"
            :record-id="selectedId"
            :active="pageVisible && wide"
            embedded
            @voided="changed" /></template
        ><view v-else-if="!loading && !error" class="panel subtext"
          >选择左侧批次查看详情</view
        ></view
      ></view
    ></AppShell
  >
</template>
<style scoped>
.material-filters {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
</style>
