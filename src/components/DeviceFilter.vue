<script setup lang="ts">
import { supportsProductionDevice } from "../domain/warehouse";
import { computed } from "vue";
import { useSession } from "../stores/session";
import type { Warehouse } from "../domain/types";
const props = defineProps<{ warehouse?: Warehouse | ""; modelValue: string }>();
const emit = defineEmits<{ (e: "update:modelValue", value: string): void; (e: "change"): void }>();
const session = useSession();
const options = computed(() => [{ id: "", name: "全部设备" }, ...(session.production?.devices || []).filter(d => !props.warehouse || supportsProductionDevice(props.warehouse,d.warehouseType))]);
function select(e: any) { emit("update:modelValue", options.value[Number(e.detail.value)]?.id || ""); emit("change"); }
</script>
<template>
  <picker v-if="warehouse !== 'RAW_WOOD' && (options.length > 1 || modelValue)" :range="options" range-key="name" :value="Math.max(0,options.findIndex(d => d.id === modelValue))" @change="select">
    <view class="input-box picker-value">{{ options.find(d => d.id === modelValue)?.name || "全部授权设备" }}</view>
  </picker>
</template>
