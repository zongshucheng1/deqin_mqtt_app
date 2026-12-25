<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { Warehouse } from "../domain/types";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import { errorText } from "../composables/page";
const props = defineProps<{
  open?: boolean;
  warehouseType?: Warehouse | "";
  warehouseId: string;
  filters: Record<string, string>;
  modes: Record<string, string>;
}>();
const emit = defineEmits<{
  apply: [
    id: string,
    filters: Record<string, string>,
    modes: Record<string, string>,
  ];
}>();
const session = useSession();
const options = computed(() =>
  session.locations.filter(
    (w) => !props.warehouseType || w.warehouseType === props.warehouseType,
  ),
);
const labels: Record<string, string> = {
  species: "原木种类",
  woodSpeciesCode: "木种编码",
  woodSpeciesName: "原木种类",
  woodScalePct: "原木成数 %",
  dryness: "干湿度",
  grade: "等级",
  woodGrade: "原木等级",
  lengthMm: "长度 mm",
  widthMm: "宽度 mm",
  thicknessMm: "厚度 mm",
  diameterMm: "木芯直径 mm",
  supplier: "供应商",
  supplierName: "供应商",
  storageArea: "存放区域",
  moisturePct: "含水率 %",
  vehiclePlateNo: "车牌号",
  largeDiameterRatioPct: "大码比例 %",
  diameter14RatioPct: "14公分比例 %",
  unitPrice: "单价",
  totalPrice: "总价",
  destination: "出库去向",
  boardAttribute: "板材属性",
  machineNumber: "生产机号",
  team: "班组",
  issuerName: "开单员",
  inspectorName: "质检员",
  boardInStatus: "进板状态",
  qualityRatioPct: "质量比 %",
  customerCode: "客户代码",
  densityRatio: "密度比",
  customer: "收货客户",
  customerName: "收货客户",
};
function label(key: string) {
  if (props.warehouseType === "DRYING" && ["customer", "customerName"].includes(key)) return "成交客户";
  return labels[key] || key;
}
const expanded = ref(!!props.open),
  location = ref(""),
  drafts = ref<Record<string, string>>({}),
  modes = ref<Record<string, string>>({});
const choices = ref<Record<string, string[]>>({}),
  error = ref("");
let revision = 0;
watch(
  () => [props.warehouseType, props.warehouseId, props.filters, props.modes],
  () => {
    location.value = props.warehouseId;
    drafts.value = { ...props.filters };
    modes.value = { ...props.modes };
  },
  { immediate: true },
);
watch(
  () => [
    expanded.value,
    props.warehouseType,
    location.value,
    session.factoryId,
  ],
  async () => {
    const generation = ++revision;
    choices.value = {};
    error.value = "";
    if (!expanded.value || !props.warehouseType) return;
    try {
      const values = await api.filterOptions(
        props.warehouseType,
        location.value || undefined,
      );
      if (generation === revision) {
        choices.value = Object.fromEntries(Object.entries(values).filter(([key]) =>
          key in labels && (props.warehouseType !== "RAW_WOOD" || key !== "moisturePct")));
      }
    } catch (e) {
      if (generation === revision) error.value = errorText(e);
    }
  },
  { immediate: true },
);
function update(key: string, value: string, mode: string) {
  drafts.value[key] = value;
  modes.value[key] = mode;
}
function input(key: string, event: any) {
  update(key, String(event.detail.value), "text");
}
function apply() {
  const values = Object.fromEntries(
    Object.entries(drafts.value).filter(([, value]) => value.trim()),
  );
  emit("apply", location.value, values, { ...modes.value });
  expanded.value = false;
}
</script>
<template>
  <view class="panel">
    <button v-if="!open" class="link" @click="expanded = !expanded">
      实体仓与专属条件{{
        warehouseId || Object.keys(filters).length ? " · 已筛选" : ""
      }}
    </button>
    <template v-if="expanded">
      <picker
        :range="['全部实体仓', ...options.map((w) => w.warehouseName)]"
        @change="location = options[Number($event.detail.value) - 1]?.id || ''"
      >
        <view class="input-box">{{
          options.find((w) => w.id === location)?.warehouseName || "全部实体仓"
        }}</view></picker
      >
      <view v-for="(values, key) in choices" :key="key" class="field"
        ><text class="field-label">{{ label(key) }}</text>
        <view class="input-box"
          ><input
            :value="modes[key] === 'missing' && drafts[key] === '__NULL__' ? '未登记' : drafts[key] || ''"
            :aria-label="label(key)"
            placeholder="输入条件"
            @input="input(key, $event)"
          />
          <picker
            v-if="values.length"
            :range="values"
            @change="update(key, values[Number($event.detail.value)], 'exact')"
            ><text>点选</text></picker
          ></view
        > </view
      ><view v-if="error" class="error-box">{{ error }}</view>
      <view class="button-row"
        ><button
          class="secondary"
          @click="
            location = '';
            drafts = {};
            modes = {};
            apply();
          "
        >
          清除</button
        ><button class="primary" @click="apply">应用条件</button></view
      >
    </template>
  </view>
</template>
