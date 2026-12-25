<script setup lang="ts">
import { computed } from "vue";
import AppIcon from "./AppIcon.vue";
const props = defineProps<{
  label: string;
  modelValue: string;
  options: readonly (readonly [string, string])[];
}>();
const emit = defineEmits<{ "update:modelValue": [value: string] }>();
const index = computed(() =>
  Math.max(
    0,
    props.options.findIndex(([value]) => value === props.modelValue),
  ),
);
function select(event: { detail: { value: string | number } }) {
  const choice = props.options[Number(event.detail.value)];
  if (choice) emit("update:modelValue", choice[0]);
}
</script>
<template>
  <view class="select-field">
    <text class="filter-label">{{ label }}</text>
    <picker
      :aria-label="label"
      :range="options.map(([, name]) => name)"
      :value="index"
      @change="select"
    >
      <view class="select-value"
        ><text>{{ options[index]?.[1] }}</text
        ><AppIcon name="chevron-down" :size="14"
      /></view>
    </picker>
  </view>
</template>
<style scoped>
.select-field {
  min-width: 0;
}
.filter-label {
  display: block;
  color: #b0d8e9;
  font-size: 12px;
  line-height: 17px;
  font-weight: 550;
}
.select-value {
  box-sizing: border-box;
  min-height: 40px;
  margin-top: 5px;
  padding: 8px 10px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: #0a3147;
  border: 1px solid #22556d;
  border-radius: 9px;
  font-size: 13px;
  line-height: 18px;
  color: #edf8ff;
}
.select-value text {
  min-width: 0;
  overflow-wrap: anywhere;
}
</style>
