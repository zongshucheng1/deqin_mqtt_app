<script setup lang="ts">
import { computed } from "vue";
import { sumQuantities } from "../domain/report-quantity";
import { decimalText } from "../domain/format";
import type { WarehouseStatistics } from "../domain/types";
const props = defineProps<{
  days: NonNullable<WarehouseStatistics["daily"]>;
  unit: string;
}>();
const emit = defineEmits<{ period: [start: string, end: string] }>();
const bars = computed(() => {
  const dates = [...props.days].sort((a, b) => a.date.localeCompare(b.date));
  const count = Math.min(7, dates.length);
  return Array.from({ length: count }, (_, i) => {
    const span = dates.slice(
      Math.floor((i * dates.length) / count),
      Math.floor(((i + 1) * dates.length) / count),
    );
    return {
      from: span[0].date,
      to: span[span.length - 1].date,
      inbound: sumQuantities(span.map((d) => d.inboundQuantity)),
      outbound: sumQuantities(span.map((d) => d.outboundQuantity)),
    };
  });
});
const maximum = computed(() =>
  Math.max(
    1,
    ...bars.value.flatMap((b) => [Number(b.inbound), Number(b.outbound)]),
  ),
);
function height(value: string) {
  const n = Number(value);
  return (n ? Math.max(3, (100 * n) / maximum.value) : 0) + "%";
}
</script>
<template>
  <view v-if="bars.length" class="panel">
    <view class="row"
      ><text class="form-heading">期间出入库趋势</text
      ><text class="subtext"
        ><text class="in">●</text> 入库　<text class="out">●</text> 出库 ·
        {{ unit }}</text
      ></view
    >
    <view class="bars"
      ><button
        v-for="bar in bars"
        :key="bar.from"
        :aria-label="
          bar.from +
          ' 至 ' +
          bar.to +
          ' 入 ' +
          decimalText(bar.inbound) +
          ' 出 ' +
          decimalText(bar.outbound)
        "
        @click="emit('period', bar.from, bar.to)"
      >
        <view class="pair"
          ><view class="bar" :style="{ height: height(bar.inbound) }" /><view
            class="bar orange"
            :style="{ height: height(bar.outbound) }" /></view
        ><text>{{ bar.to.slice(5).replace("-", "/") }}</text>
      </button></view
    >
  </view>
</template>
<style scoped>
.bars {
  display: flex;
  justify-content: space-around;
  gap: 4px;
  margin-top: 12px;
}
.bars button {
  flex: 1;
  min-width: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: #87aabc;
  font-size: 10px;
}
.pair {
  height: 85px;
  display: flex;
  gap: 2px;
  justify-content: center;
  align-items: flex-end;
  border-bottom: 1px solid #245167;
  margin-bottom: 3px;
}
.bar {
  width: 24%;
  max-width: 14px;
  background: #29bbd2;
  border-radius: 2px 2px 0 0;
}
.orange {
  background: #e49b5d;
}
.in {
  color: #29bbd2;
}
.out {
  color: #e49b5d;
}
</style>
