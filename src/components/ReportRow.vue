<script setup lang="ts">
import AppIcon from "./AppIcon.vue";
defineProps<{
  title: string;
  description?: string;
  reference?: string;
  icon?: string;
  amount?: string;
  unit?: string;
  warm?: boolean;
  status?: string;
}>();
defineEmits<{ select: [] }>();
</script>
<template>
  <button class="record-card report-row" @click="$emit('select')">
    <view class="symbol" :class="{ warm }"
      ><AppIcon
        :name="icon || 'records'"
        :size="17"
        :color="warm ? '#ffbf79' : '#63d8ee'"
    /></view>
    <view class="main"
      ><text class="title">{{ title }}</text
      ><text v-if="reference" class="subtitle">{{ reference }}</text
      ><text v-if="description" class="subtitle">{{ description }}</text></view
    >
    <view v-if="amount || status" class="number"
      ><text
        >{{ amount }} <text class="unit">{{ unit }}</text></text
      ><text v-if="status" class="subtitle">{{ status }}</text></view
    >
    <AppIcon name="chevron-right" color="#6591a5" :size="13" />
  </button>
</template>
<style scoped>
.report-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 11px 12px;
  margin: 0 !important;
  border: 0;
  border-radius: 0;
  background: transparent;
  line-height: 1.35;
  text-align: left;
  color: #e7f4fc;
  min-height: 46px;
  border-bottom: 1px solid #164052;
}
.report-row:last-child {
  border-bottom: 0;
}
.symbol {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: #0b374a;
  border: 1px solid #1d5265;
}
.warm {
  background: #352f2a;
  border-color: #69513c;
}
.main {
  flex: 1;
  min-width: 0;
}
.title,
.subtitle {
  display: block;
}
.title {
  font-size: 14px;
  font-weight: 650;
  overflow-wrap: anywhere;
}
.subtitle,
.unit {
  color: #94b6c9;
  font-size: 11px;
  font-weight: 400;
}
.subtitle {
  margin-top: 3px;
}
.number {
  font-size: 15px;
  font-weight: 650;
  text-align: right;
  flex-shrink: 0;
}
</style>
