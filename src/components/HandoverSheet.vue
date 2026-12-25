<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from "vue";
import AppArrow from "./AppArrow.vue";
import { timeText } from "../domain/format";
import { currentStationDuty, workerOptions, type Duty } from "../domain/production";
import type { Warehouse, Direction, StationDuty } from "../domain/types";
import { supportsProductionDevice, requiresDevice, warehouse } from "../domain/warehouse";
import { api } from "../services/api";
import { ApiError } from "../services/http";
import { useSession } from "../stores/session";
import { errorText } from "../composables/page";

const props = defineProps<{ warehouse: Warehouse; fixedDeviceId: string; entityStation?: {warehouseId: string; direction: Direction}; duty: Duty | null }>();
const emit = defineEmits<{ close: []; changed: [duty: Duty | null] }>();
const session = useSession();
const openedScope = session.currentScope(), kind = props.warehouse, deviceId = props.fixedDeviceId;
const deviceJob = !props.entityStation && requiresDevice(kind);
const device = session.production?.devices.find(d => d.id === deviceId && supportsProductionDevice(kind, d.warehouseType));
const stationName = warehouse(kind).name + (deviceJob ? " · " + (device?.name || deviceId)
  : props.entityStation?.direction === "OUT" ? " · 出库岗" : " · 入库岗");
const current = ref<Duty | null>(props.duty), selectedId = ref(""), ending = ref(false);
const busy = ref(false), reading = ref(false), readFailed = ref(false), error = ref("");
const candidates = ref<StationDuty["candidates"]>([]), note = ref("");
const workers = computed(() => workerOptions(deviceJob ? session.production?.workers : candidates.value.map(w => ({ id:w.workerId,name:w.workerName,code:w.workerNo }))));
onMounted(() => { if (!deviceJob) refreshDuty(); });
const canHandover = ref(true);
const available = computed(() => workers.value.filter(w => w.id !== current.value?.workerId));
const selected = computed(() => available.value.find(w => w.id === selectedId.value));
const workerCode = computed(() => current.value?.workerNo || workers.value.find(w => w.id === current.value?.workerId)?.code);
const startedAt = computed(() => {
  if (!current.value || !session.factory?.timezone) return "";
  return timeText(current.value.startedAtMs, session.factory.timezone, "HH:mm");
});
const actionLabel = computed(() => {
  if (ending.value) return "确认下班";
  if (selected.value) return (current.value ? "确认交给 " : "确认接班 · ") + selected.value.displayName;
  return current.value ? "确认交接" : "确认接班";
});
let active = true;
function inSameStation() {
  return active && openedScope === session.currentScope() && session.workstation?.warehouse === kind &&
    session.workstation.deviceId === deviceId;
}
function requestClose() {
  if (!busy.value) emit("close");
}
defineExpose({ requestClose });
function toggleEnding() {
  selectedId.value = "";
  ending.value = !ending.value;
  error.value = "";
}
async function refreshDuty() {
  reading.value = true;
  try {
    let latest: Duty | null;
    if (deviceJob) latest = await api.duty(deviceId);
    else {
      if (!props.entityStation) throw new Error("请选择实体仓和岗位");
      const result = await api.stationDuty(kind, props.entityStation.direction);
      candidates.value = result.candidates;
      canHandover.value = result.canHandover !== false;
      latest = currentStationDuty(result);
    }
    if (!inSameStation()) return;
    current.value = latest;
    readFailed.value = false;
    emit("changed", latest);
  } catch (e) {
    if (!inSameStation()) return;
    readFailed.value = true;
    error.value = "读取当前班次失败，" + errorText(e);
  } finally {
    reading.value = false;
  }
}
async function save() {
  if (busy.value || reading.value || readFailed.value || !canHandover.value || (ending.value ? !current.value : !selected.value)) return;
  if (!inSameStation()) {
    emit("close");
    return;
  }
  const expected = current.value?.dutyId || null;
  const worker = ending.value ? null : selected.value!.id;
  busy.value = true;
  error.value = "";
  try {
    let latest: Duty | null;
    if (deviceJob) {
      const result = await api.changeDuty(deviceId, expected, worker);
      latest = result.ended ? null : result;
    } else {
        latest = currentStationDuty(await api.handoverStation(kind, props.entityStation!.direction, expected, worker, note.value.trim()));
    }
    if (!inSameStation()) return;
    emit("changed", latest);
    emit("close");
  } catch (e) {
    if (!inSameStation()) return;
    selectedId.value = "";
    ending.value = false;
    error.value = e instanceof ApiError && String(e.code) === "409"
      ? "班次已变化，请核对当前当班人后重新选择。"
      : errorText(e);
    await refreshDuty();
  } finally {
    busy.value = false;
  }
}
onUnmounted(() => { active = false; });

// #ifdef H5
let opener: HTMLElement | null = null;
const background: HTMLElement[] = [];
function onEscape(event: KeyboardEvent) {
  if (event.key !== "Escape") return;
  if (Array.from(document.querySelectorAll<HTMLElement>(".uni-picker-container")).some(el => el.offsetHeight > 0)) return;
  event.preventDefault();
  requestClose();
}
onMounted(async () => {
  opener = document.activeElement as HTMLElement | null;
  document.addEventListener("keydown", onEscape);
  await nextTick();
  let layer = document.querySelector<HTMLElement>(".handover-mask");
  while (layer && !layer.classList.contains("screen") && layer.parentElement?.closest(".screen")) {
    for (const sibling of Array.from(layer.parentElement.children)) {
      if (sibling !== layer && sibling instanceof HTMLElement && !sibling.inert) {
        sibling.inert = true;
        background.push(sibling);
      }
    }
    layer = layer.parentElement;
  }
  document.querySelector<HTMLElement>(".handover-close")?.focus();
});
onUnmounted(() => {
  document.removeEventListener("keydown", onEscape);
  for (const element of background) element.inert = false;
  if (opener?.isConnected) opener.focus();
});
// #endif
</script>

<template>
  <view class="handover-mask">
    <view class="handover-backdrop" aria-hidden="true" @click="requestClose" @touchmove.stop.prevent />
    <view class="handover-sheet" role="dialog" aria-modal="true" aria-labelledby="handover-title">
      <view class="handover-header">
        <view class="handover-heading">
          <text class="handover-label">{{ stationName }}</text>
          <text id="handover-title" class="handover-title">{{ ending ? "结束当前班次？" : "交接班" }}</text>
        </view>
        <button class="handover-close" aria-label="关闭交接班" tabindex="0" :disabled="busy" @click="requestClose">×</button>
      </view>
      <view class="handover-current" aria-live="polite">
        <text class="handover-label">当前当班</text>
        <text class="handover-person">{{ reading ? "正在读取班次…" : readFailed ? "待核对" : current?.workerName || "暂无当班工人" }}</text>
        <view v-if="current && !reading && !readFailed" class="handover-meta handover-label">
          <text v-if="workerCode">工号 {{ workerCode }}</text>
          <text v-if="workerCode && startedAt">·</text>
          <text v-if="startedAt">{{ startedAt }} 接班</text>
        </view>
      </view>
      <view v-if="!canHandover" class="handover-label">当前账号无法在此岗位交接班</view>
      <view v-if="canHandover && !ending" class="handover-field">
        <text>接班工人</text>
        <picker aria-label="接班工人" :range="available" range-key="displayName"
          :value="Math.max(0, available.findIndex(w => w.id === selectedId))"
          :disabled="busy || reading || readFailed || !available.length"
          @change="selectedId = available[Number($event.detail.value)]?.id || ''">
          <view class="handover-picker">
            <text>{{ selected?.displayName || (available.length ? "选择姓名和工号" : "暂无可接班工人") }}</text>
            <AppArrow variant="plain" :size="17" />
          </view>
        </picker>
      </view>
      <view v-if="ending" class="handover-label">下班后{{ deviceJob ? "本设备" : "此岗位" }}将无人当班，账号保持登录。</view>
      <textarea v-if="!deviceJob && canHandover" class="input-box" v-model="note" :disabled="busy" maxlength="500" placeholder="交接事项（选填）" />
      <view v-if="error" class="handover-error" role="alert">
        <text>{{ error }}</text>
        <button v-if="readFailed" class="link" :disabled="reading || busy" @click="error = ''; refreshDuty()">重新读取班次</button>
      </view>
      <button v-if="canHandover" class="handover-confirm" :class="{ 'handover-end-confirm': ending }"
        :loading="busy" :disabled="busy || reading || readFailed || (!ending && !selected)" @click="save">{{ actionLabel }}</button>
      <button v-if="canHandover && current && !readFailed" class="handover-end" :disabled="busy || reading" @click="toggleEnding">{{ ending ? "返回交接班" : "只结束当前班次" }}</button>
    </view>
  </view>
</template>

<style scoped>
.handover-mask {
  position: fixed; inset: 0; z-index: 60; display: flex; align-items: flex-end; justify-content: center;
  background: #0009;
}
.handover-backdrop { position: absolute; inset: 0; }
.handover-sheet {
  position: relative; overscroll-behavior: contain;
  width: 100%; max-width: 520px; max-height: 94vh; overflow-y: auto; box-sizing: border-box;
  padding: 17px 18px 13px; padding-bottom: calc(13px + env(safe-area-inset-bottom));
  background: #082e45; color: #e9f7ff; border: 1px solid #2b637d; border-bottom: 0;
  border-radius: 20px 20px 0 0; box-shadow: 0 -8px 28px #0004; text-align: left;
}
.handover-header, .handover-picker, .handover-meta { display: flex; align-items: center; gap: 8px; }
.handover-header, .handover-picker { justify-content: space-between; }
.handover-heading { flex: 1; min-width: 0; }
.handover-label { font-size: 12px; color: #91b5cc; }
.handover-title { display: block; font-size: 19px; font-weight: 650; letter-spacing: .02em; }
.handover-close, .handover-end { background: transparent; border: 0; }
.handover-close { flex: none; margin: 0; padding: 0; width: 44px; height: 44px; color: #b0d8e9; font-size: 25px; line-height: 44px; }
.handover-current { margin: 13px 0 16px; padding: 11px 13px; border-radius: 9px; background: #052a42; }
.handover-person { display: block; font-size: 15px; font-weight: 650; margin: 2px 0; overflow-wrap: anywhere; }
.handover-meta { flex-wrap: wrap; }
.handover-field { font-size: 13px; color: #b0d8e9; }
.handover-picker {
  min-height: 46px; margin-top: 6px; padding: 0 10px; background: #0a3147;
  border: 1px solid #22556d; border-radius: 8px; color: #e9f7ff; overflow-wrap: anywhere;
}
.handover-confirm {
  width: 100%; min-height: 45px; margin-top: 14px; padding: 8px 12px; border-radius: 9px;
  color: #022c40; background: #33dfff; font-size: 15px; font-weight: 650; line-height: 1.45;
}
.handover-confirm[disabled] { opacity: 1; color: #91b5cc; background: #103d52; }
.handover-end-confirm { color: #c2e7f3; background: #103d52; border: 1px solid #255b70; }
.handover-end { display: block; min-height: 44px; margin: 4px auto 0; padding: 0 12px; color: #91b5cc; font-size: 13px; }
.handover-error { font-size: 13px; color: #ffadb0; margin-top: 10px; }
</style>
