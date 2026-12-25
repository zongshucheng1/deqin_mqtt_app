<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from "vue";
import type { Warehouse, Direction, StationDuty } from "../domain/types";
import { occupiedPost, postName } from "../domain/production";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import { errorText, go } from "../composables/page";

const props = withDefaults(defineProps<{
  warehouse: Warehouse;
  direction: Direction;
  modelValue?: string;
  disabled?: boolean;
  live?: boolean;
}>(), { live: true });
const emit = defineEmits<{ "update:modelValue": [id: string]; confirmed: [duty?: StationDuty] }>();
const session = useSession();
const duty = ref<StationDuty>(), error = ref(""), loading = ref(false);
const other = computed(() => duty.value && occupiedPost(duty.value, props.warehouse, props.direction));
const current = computed(() => other.value ? "" : duty.value?.dutyId || "");
const identity = computed(() => [duty.value?.workerName, duty.value?.workerNo].filter(Boolean).join(" · "));
let sequence = 0, lastId = props.modelValue || "";
let timer: ReturnType<typeof setInterval> | undefined;
function confirmChange() {
  lastId = current.value;
  emit("update:modelValue", lastId);
  emit("confirmed", lastId ? duty.value : undefined);
}
function handover() {
  go("handover", "warehouse=" + (other.value?.warehouse || props.warehouse) +
    "&direction=" + (other.value?.direction || props.direction));
}
async function refresh(silent = false) {
  const rev = ++sequence, scope = session.currentScope();
  if (!scope) return;
  if (!silent) loading.value = true;
  try {
    const response = await api.stationDuty(props.warehouse, props.direction);
    if (rev !== sequence || scope !== session.currentScope()) return;
    duty.value = response;
    error.value = "";
    // A visible draft must not silently move to the next worker during handover.
    if (!lastId) lastId = current.value;
    emit("update:modelValue", current.value === lastId ? lastId : "");
    emit("confirmed", lastId && current.value === lastId ? response : undefined);
  } catch (e) {
    if (rev !== sequence || scope !== session.currentScope()) return;
    duty.value = undefined;
    emit("update:modelValue", "");
    emit("confirmed", undefined);
    error.value = errorText(e);
  } finally {
    if (rev === sequence) loading.value = false;
  }
}
watch(() => [session.currentScope(), props.warehouse, props.direction, props.live], () => {
  clearInterval(timer);
  sequence++;
  if (props.live === false || !session.currentScope()) return;
  void refresh();
  timer = setInterval(() => {
    if (!props.disabled && !loading.value) void refresh(true);
  }, 15000);
}, { immediate: true });
onUnmounted(() => { sequence++; clearInterval(timer); });
defineExpose({ refresh });
</script>
<template>
  <view class="panel">
    <view class="row">
      <text class="form-heading">{{ postName(warehouse, direction) }} · 账号当班</text>
      <button class="link" :disabled="disabled || loading" @click="handover">交接班</button>
    </view>
    <view v-if="loading" class="subtext">正在核对当班人…</view>
    <view v-else-if="error" class="error-box">
      {{ error }} <button class="link" :disabled="disabled" @click="refresh()">重新读取</button>
    </view>
    <view v-else-if="other" class="notice amber">{{ identity }} 在{{ other.label }}，请先到原岗下班。</view>
    <view v-else-if="!current" class="notice amber">{{ duty?.multiPostAllowed ? "当前岗位无人当班，请先接班。" : "当前账号无人当班，请先接班。" }}</view>
    <view v-else>
      <text>{{ identity }}</text>
      <view v-if="current !== modelValue" class="notice amber">
        当班人已变化，请重新核对本单。
        <button class="link" :disabled="disabled" @click="confirmChange">确认当前班次</button>
      </view>
    </view>
  </view>
</template>
