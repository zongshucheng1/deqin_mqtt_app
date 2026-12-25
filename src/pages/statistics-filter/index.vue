<script setup lang="ts">
import { computed, getCurrentInstance, ref, watch } from "vue";
import { onLoad, onUnload } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AppIcon from "../../components/AppIcon.vue";
import FilterSelect from "../../components/FilterSelect.vue";
import { useSession, requireSession } from "../../stores/session";
import { errorText } from "../../composables/page";
import type { ReportFilterOptions } from "../../composables/report-filter";
import { api } from "../../services/api";
import { warehouse, isMaterialOrigin, originOptions } from "../../domain/warehouse";
import { validDate } from "../../domain/format";
import { validateField, woodScaleField, densityRatioField, customerCodeField } from "../../domain/forms";
import {
  copyFilter,
  defaultFilter,
  directions,
  filterFields,
  periods,
  statuses,
  type StatisticsFilter,
} from "../../domain/statistics-filter";
import type { Direction, Warehouse } from "../../domain/types";

const session = useSession();
const options = ref<ReportFilterOptions>({ context: "statistics" });
const lockedKind = computed(() =>
  options.value.context === "customer"
    ? "DRYING"
    : !session.manager && !session.statisticsOnly && session.workstation
      ? session.workstation.warehouse
      : "",
);
const draft = ref(defaultFilter());
const ready = ref(false);
const visibleWarehouses = computed(() =>
  session.locations.filter(
    (w) =>
      ((options.value.context === "statistics" &&
        w.actions?.includes("STOCK")) ||
        w.actions?.includes("HISTORY")) &&
      (!lockedKind.value || w.warehouseType === lockedKind.value),
  ),
);
const places = computed(() =>
  visibleWarehouses.value.filter(
    (w) =>
      !draft.value.warehouseType ||
      w.warehouseType === draft.value.warehouseType,
  ),
);
const kindOptions = computed<[string, string][]>(() => [
  ["", "全部库类"],
  ...[...new Set(visibleWarehouses.value.map((w) => w.warehouseType))].map(
    (k): [string, string] => [k, warehouse(k).name],
  ),
]);
const placeOptions = computed<[string, string][]>(() => [
  ["", "全部授权实体仓"],
  ...places.value.map((w): [string, string] => [w.id, w.warehouseName]),
]);
const stateOptions = computed<readonly (readonly [string, string])[]>(() =>
  options.value.context === "ledger" && !options.value.validOnly
    ? [["", "全部状态"], ...statuses.slice(1), ["VOID", "已作废"]]
    : statuses,
);
const periodOptions = periods.map((p): [string, string] => [p, p]);
const hasHistory = computed(() =>
  places.value.some(
    (w) =>
      (!draft.value.warehouseId || w.id === draft.value.warehouseId) &&
      w.actions?.includes("HISTORY"),
  ),
);
const fields = computed(() => filterFields(draft.value, hasHistory.value));
const choices = ref<Record<string, string[]>>({});
const actors = ref<{ actorId: string; actorName: string }[]>([]);
const actorOptions = computed<[string, string][]>(() => {
  const options: [string, string][] = actors.value.map((a) => [
    a.actorId,
    a.actorName,
  ]);
  if (
    draft.value.actorId &&
    !options.some(([id]) => id === draft.value.actorId)
  )
    options.push([draft.value.actorId, draft.value.actorName]);
  return [["", "全部经办人"], ...options];
});
const openField = ref("");
const typed = ref("");
const validation = ref("");
const optionsError = ref("");
const actorsError = ref("");
const reloadOptions = ref(0);
const reloadActors = ref(0);
const initError = ref("");
type Channel = {
  on: (
    name: string,
    listener: (f: StatisticsFilter, options?: ReportFilterOptions) => void,
  ) => void;
  emit: (name: string, f: StatisticsFilter) => void;
};
const instance = getCurrentInstance()?.proxy as {
  getOpenerEventChannel?: () => Channel;
} | null;
let channel: Channel | undefined;
async function init() {
  try {
    initError.value = "";
    if (!(await requireSession())) return;
    if (lockedKind.value && draft.value.warehouseType !== lockedKind.value)
      draft.value = defaultFilter(lockedKind.value);
    if (
      draft.value.warehouseId &&
      !places.value.some((w) => w.id === draft.value.warehouseId)
    )
      draft.value.warehouseId = "";
    enforceFixed();
    ready.value = true;
  } catch (e) {
    initError.value = errorText(e);
  }
}
onLoad(() => {
  channel = instance?.getOpenerEventChannel?.();
  channel?.on("initial", (f, config) => {
    if (config) options.value = config;
    draft.value = copyFilter(f);
    enforceFixed();
  });
  void init();
});
onUnload(() => {
  ready.value = false;
});

watch(
  () => [
    ready.value,
    session.factoryId,
    draft.value.warehouseType,
    draft.value.warehouseId,
    reloadOptions.value,
  ],
  async (_, __, invalidate) => {
    let current = true;
    invalidate(() => {
      current = false;
    });
    choices.value = {};
    optionsError.value = "";
    if (!ready.value || !draft.value.warehouseType || !places.value.length)
      return;
    try {
      const result = await api.filterOptions(
        draft.value.warehouseType,
        draft.value.warehouseId || undefined,
      );
      if (current) choices.value = result;
    } catch (e) {
      if (current) optionsError.value = errorText(e);
    }
  },
);
watch(
  () => [
    ready.value,
    session.factoryId,
    draft.value.warehouseType,
    draft.value.warehouseId,
    draft.value.direction,
    reloadActors.value,
  ],
  async (_, __, invalidate) => {
    let current = true;
    invalidate(() => {
      current = false;
    });
    actors.value = [];
    actorsError.value = "";
    if (!ready.value || !hasHistory.value || options.value.fixedActor) return;
    try {
      const result = await api.filterActors(
        draft.value.warehouseType || undefined,
        draft.value.warehouseId || undefined,
        draft.value.direction || undefined,
      );
      if (current) {
        actors.value = result;
        if (draft.value.actorId) {
          const actor = result.find((a) => a.actorId === draft.value.actorId);
          if (actor) draft.value.actorName = actor.actorName;
          else clearActor();
        }
      }
    } catch (e) {
      if (current) actorsError.value = errorText(e);
    }
  },
);

function clearActor() {
  draft.value.actorId = options.value.fixedActor?.id || "";
  draft.value.actorName = options.value.fixedActor?.name || "";
}
function enforceFixed() {
  const fixed = options.value;
  if (fixed.fixedDirection) draft.value.direction = fixed.fixedDirection;
  if (fixed.fixedActor) clearActor();
  if (fixed.fixedCustomer)
    updateField("customerName", fixed.fixedCustomer, "exact");
}
const origins = originOptions.map(option => [option.value, option.label] as const);
function changeOrigin(value: string) {
  draft.value.materialOrigin = isMaterialOrigin(value) ? value : "";
}
function changeKind(value: string) {
  if (draft.value.warehouseType === value) return;
  draft.value.warehouseType = value as Warehouse | "";
  draft.value.materialOrigin = "";
  draft.value.warehouseId = "";
  draft.value.filters = {};
  draft.value.modes = {};
  clearActor();
  openField.value = "";
}
function changePlace(id: string) {
  if (draft.value.warehouseId === id) return;
  const wh = visibleWarehouses.value.find((w) => w.id === id);
  if (wh) changeKind(wh.warehouseType);
  draft.value.warehouseId = id;
  delete draft.value.filters.storageArea;
  delete draft.value.modes.storageArea;
  pruneFields();
  clearActor();
  openField.value = "";
}
function changeDirection(value: string) {
  if (draft.value.direction === value) return;
  draft.value.direction = value as Direction | "";
  pruneFields();
  clearActor();
  openField.value = "";
}
function pruneFields() {
  const allowed = new Set(fields.value.map((f) => f.key));
  for (const key of Object.keys(draft.value.filters))
    if (!allowed.has(key)) {
      delete draft.value.filters[key];
      delete draft.value.modes[key];
    }
}
function changeActor(value: string) {
  draft.value.actorId = value;
  draft.value.actorName =
    actors.value.find((a) => a.actorId === value)?.actorName || "";
}
function updateField(key: string, value: string, mode: string) {
  if (value) {
    draft.value.filters[key] = value;
    draft.value.modes[key] = mode;
  } else {
    delete draft.value.filters[key];
    delete draft.value.modes[key];
  }
}
function startInput(key: string) {
  openField.value = key;
  typed.value = "";
}
function input(key: string, numeric: boolean, event: Event) {
  const value = (event as CustomEvent<{ value: string }>).detail.value;
  openField.value = key;
  typed.value = value;
  updateField(key, value, numeric ? "exact" : "text");
}
function choose(key: string, value: string) {
  updateField(key, value, "exact");
  openField.value = "";
}
function suggestions(key: string) {
  const term = typed.value.trim().toLocaleLowerCase();
  return (choices.value[key] || []).filter((v) =>
    String(v).toLocaleLowerCase().includes(term),
  );
}
function reset() {
  draft.value = defaultFilter(lockedKind.value);
  enforceFixed();
  openField.value = "";
  validation.value = "";
}
function apply() {
  const f = copyFilter(draft.value);
  if (
    f.period === "自定义" &&
    (!validDate(f.startDate) ||
      !validDate(f.endDate) ||
      f.startDate > f.endDate)
  ) {
    validation.value = "请填写有效的起止日期";
    return;
  }
  for (const field of fields.value) {
    const value = f.filters[field.key]?.trim();
    if (!value) {
      delete f.filters[field.key];
      delete f.modes[field.key];
      continue;
    }
    if (f.modes[field.key] === "missing" && value === "__NULL__") continue;
    const receiptField = [woodScaleField, densityRatioField, customerCodeField].find(item => item.key === field.key);
    const message = receiptField && validateField(receiptField, value);
    if (message) {
      validation.value = message;
      return;
    }
    if (field.numeric && !/^[0-9]{1,24}(\.[0-9]{1,9})?$/.test(value)) {
      validation.value = "请填写有效的" + field.label;
      return;
    }
    f.filters[field.key] = value;
  }
  if (getCurrentPages().length > 1 && channel) {
    channel.emit("apply", f);
    uni.navigateBack();
  } else {
    uni.navigateTo({
      url: "/pages/statistics/index",
      success: (res) => {
        res.eventChannel.emit("initial", f);
      },
    });
  }
}
</script>
<template>
  <AppShell title="统计筛选" :nav="false" back>
    <view v-if="initError" class="filter-problem" @click="init"
      >{{ initError }} · 重试</view
    >
    <view v-if="ready" class="filter-form" @click="openField = ''">
      <view class="filter-card">
        <view v-if="lockedKind" class="fixed-kind"
          ><text>库类</text><text>{{ warehouse(lockedKind).name }}</text></view
        >
        <FilterSelect
          v-else
          label="库类"
          :model-value="draft.warehouseType"
          :options="kindOptions"
          @update:model-value="changeKind"
        />
        <FilterSelect
          label="实体仓"
          :model-value="draft.warehouseId"
          :options="placeOptions"
          @update:model-value="changePlace"
        />
        <FilterSelect label="物料来源" :model-value="draft.materialOrigin" :options="origins" @update:model-value="changeOrigin" />
      </view>
      <view v-if="draft.warehouseType" class="filter-section">
        <text class="filter-heading"
          >{{ warehouse(draft.warehouseType).name }}筛选</text
        >
        <view class="filter-card">
          <view class="filter-grid">
            <view
              v-for="field in fields"
              :key="field.key"
              class="filter-field"
              @click.stop
            >
              <text class="filter-label">{{ field.label }}</text>
              <text
                v-if="field.key === 'customerName' && options.fixedCustomer"
                class="fixed-customer"
                >{{ options.fixedCustomer }}</text
              >
              <view v-else class="combo">
                <input
                  :value="
                    draft.modes[field.key] === 'missing' &&
                    draft.filters[field.key] === '__NULL__'
                      ? '未登记'
                      : draft.filters[field.key] || ''
                  "
                  :aria-label="field.label"
                  role="combobox"
                  :aria-expanded="openField === field.key"
                  :inputmode="field.numeric ? 'decimal' : 'text'"
                  placeholder="输入或选择"
                  :maxlength="field.key === 'customerCode' ? 32 : 256"
                  confirm-type="done"
                  @focus="startInput(field.key)"
                  @input="input(field.key, field.numeric, $event)"
                  @confirm="openField = ''"
                />
                <button
                  class="toggle"
                  :aria-label="'选择' + field.label"
                  :aria-expanded="openField === field.key"
                  @click="
                    openField === field.key
                      ? (openField = '')
                      : startInput(field.key)
                  "
                >
                  <AppIcon
                    :name="
                      openField === field.key ? 'chevron-up' : 'chevron-down'
                    "
                    :size="15"
                  />
                </button>
              </view>
              <scroll-view
                v-if="openField === field.key"
                class="combo-options"
                scroll-y
                role="listbox"
                :aria-label="field.label + '候选'"
              >
                <button
                  v-for="v in suggestions(field.key)"
                  :key="v"
                  class="choice"
                  role="option"
                  @click="choose(field.key, v)"
                >
                  {{ v }}
                </button>
                <text
                  v-if="!suggestions(field.key).length"
                  class="empty-options"
                  >暂无匹配候选，可直接输入</text
                >
              </scroll-view>
            </view>
          </view>
          <text
            v-if="optionsError"
            class="filter-problem"
            @click="reloadOptions++"
            >{{ optionsError }} · 重试候选</text
          >
        </view>
      </view>
      <view class="filter-section">
        <text class="filter-heading">通用条件</text>
        <view class="filter-card">
          <FilterSelect
            label="业务期间"
            v-model="draft.period"
            :options="periodOptions"
          />
          <view v-if="draft.period === '自定义'" class="filter-grid">
            <view
              v-for="[key, label] in [
                ['startDate', '开始日期'],
                ['endDate', '结束日期'],
              ] as const"
              :key="key"
            >
              <text class="filter-label">{{ label }}</text>
              <picker
                mode="date"
                :aria-label="label"
                :value="draft[key]"
                @change="
                  draft[key] = $event.detail.value;
                  validation = '';
                "
              >
                <view class="date-value"
                  ><text>{{ draft[key] || "请选择" }}</text
                  ><AppIcon name="calendar" :size="15"
                /></view>
              </picker>
            </view>
          </view>
          <view v-if="options.fixedDirection" class="fixed-kind"
            ><text>业务方向</text
            ><text>{{
              options.fixedDirection === "IN" ? "入库" : "出库"
            }}</text></view
          >
          <FilterSelect
            v-else
            label="收发方向"
            :model-value="draft.direction"
            :options="directions"
            @update:model-value="changeDirection"
          />
          <view v-if="options.fixedActor" class="fixed-kind"
            ><text>经办人</text><text>{{ options.fixedActor.name }}</text></view
          >
          <FilterSelect
            v-else
            label="经办人"
            :model-value="draft.actorId"
            :options="actorOptions"
            @update:model-value="changeActor"
          />
          <text
            v-if="actorsError"
            class="filter-problem"
            @click="reloadActors++"
            >{{ actorsError }} · 重试经办人</text
          >
          <FilterSelect
            label="单据状态"
            v-model="draft.status"
            :options="stateOptions"
          />
        </view>
      </view>
    </view>
    <view v-if="ready" class="filter-actions">
      <text v-if="validation" class="validation" role="alert">{{
        validation
      }}</text>
      <view class="action-row"
        ><button class="reset-filter" @click="reset">重置</button
        ><button class="apply-filter" @click="apply">应用筛选</button></view
      >
    </view>
  </AppShell>
</template>
<style scoped>
.filter-form {
  padding-bottom: calc(78px + env(safe-area-inset-bottom, 0px));
}
.filter-card {
  box-sizing: border-box;
  padding: 14px;
  border: 1px solid #17506b;
  border-radius: 15px;
  background: #062c43;
  display: grid;
  gap: 12px;
}
.filter-section {
  margin-top: 12px;
}
.filter-heading {
  display: block;
  margin: 0 0 8px;
  border-left: 3px solid #33dfff;
  padding-left: 8px;
  font-size: 14px;
  font-weight: 600;
  line-height: 19px;
}
.fixed-kind,
.date-value {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 13px;
}
.fixed-customer {
  font-size: 13px;
  overflow-wrap: anywhere;
}
.fixed-kind text:first-child,
.filter-label {
  color: #b0d8e9;
  font-size: 12px;
  font-weight: 550;
  line-height: 17px;
}
.filter-label {
  display: block;
}
.filter-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px 10px;
  align-items: start;
}
.filter-field {
  min-width: 0;
}
.combo,
.date-value {
  margin-top: 5px;
  background: #0a3147;
  border: 1px solid #22556d;
  border-radius: 9px;
}
.date-value {
  box-sizing: border-box;
  min-height: 40px;
  padding: 8px;
}
.combo {
  display: flex;
  align-items: stretch;
  overflow: hidden;
}
.combo:focus-within {
  border-color: #33dfff;
}
.combo input {
  min-width: 0;
  flex: 1;
  min-height: 40px;
  padding: 0 7px;
  color: #edf8ff;
  font-size: 13px;
}
.toggle,
.choice,
.action-row button {
  margin: 0;
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
}
.toggle::after,
.choice::after,
.action-row button::after {
  border: 0;
}
.toggle {
  flex: 0 0 34px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-left: 1px solid #22556d;
}
.combo-options {
  box-sizing: border-box;
  max-height: 155px;
  margin-top: 4px;
  border: 1px solid #297591;
  border-radius: 8px;
  background: #082e44;
  overflow: auto;
}
.choice {
  width: 100%;
  min-height: 36px;
  padding: 8px;
  color: #d7f5ff;
  font-size: 12px;
  line-height: 18px;
  text-align: left;
  overflow-wrap: anywhere;
}
.choice + .choice {
  border-top: 1px solid #17465c;
}
.empty-options {
  display: block;
  padding: 7px;
  color: #99b5c5;
  font-size: 11px;
}
.filter-actions {
  box-sizing: border-box;
  max-width: 900px;
  margin: auto;
  position: fixed;
  z-index: 5;
  bottom: 0;
  left: 0;
  right: 0;
  background: #03243a;
  border-top: 1px solid #164b64;
  padding: 9px 16px calc(12px + env(safe-area-inset-bottom, 0px));
}
.action-row {
  display: flex;
  gap: 8px;
}
.action-row button {
  flex: 1;
  min-width: 0;
  height: 44px;
  border-radius: 12px;
  font-size: 14px;
  line-height: 1.5;
  font-weight: 600;
  display: flex;
  align-items: center;
  justify-content: center;
}
.action-row .reset-filter {
  background: #103d52;
  color: #c2e7f3;
  border: 1px solid #255b70;
}
.action-row .apply-filter {
  background: #33dfff;
  color: #022c40;
}
.filter-problem,
.validation {
  display: block;
  color: #ffc195;
  font-size: 12px;
}
.validation {
  margin-bottom: 6px;
}
</style>
