<script setup lang="ts">
import AppIcon from "./AppIcon.vue";

defineProps<{
  icon: string;
  title: string;
  description: string;
  tone?: "warm" | "cool";
  arrow?: string;
}>();
</script>

<template>
  <view class="service-content">
    <view class="service-icon" :class="tone" aria-hidden="true">
      <AppIcon
        :name="icon"
        :size="18"
        :color="
          tone === 'warm' ? '#ffbf76' : tone === 'cool' ? '#92d8ff' : '#65e1f4'
        "
      />
    </view>
    <view class="service-copy">
      <text class="service-title">{{ title }}</text>
      <text class="service-description">{{ description }}</text>
    </view>
    <slot />
    <view aria-hidden="true"
      ><AppIcon :name="arrow || 'chevron-right'" :size="13" color="#82bdd1"
    /></view>
  </view>
</template>

<style scoped>
.service-content {
  display: flex;
  align-items: center;
  width: 100%;
  min-height: 51px;
  gap: 10px;
  padding: 9px 12px;
  text-align: left;
}
.service-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 32px;
  height: 32px;
  border: 1px solid #1a516b;
  border-radius: 9px;
  background: #07394e;
}
.warm {
  background: #3c352c;
  border-color: #665039;
}
.cool {
  background: #103a54;
  border-color: #1b516c;
}
.service-copy {
  flex: 1;
  min-width: 0;
}
.service-title {
  display: block;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.5;
  color: #e9f7ff;
}
.service-description {
  display: block;
  font-size: 11px;
  line-height: 1.5;
  color: #91b5cc;
  overflow-wrap: anywhere;
}
</style>
