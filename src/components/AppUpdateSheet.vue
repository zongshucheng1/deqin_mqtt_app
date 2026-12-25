<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from "vue";
import appManifest from "../manifest.json";
import { update } from "../services/app-update";
import { mandatoryUpdate } from "../services/update-gate";
import AppIcon from "./AppIcon.vue";

const props = defineProps<{ latest: boolean; progress: string; disabled: boolean }>();
const emit = defineEmits<{ close: []; check: [] }>();
const heading = computed(() => {
  if (!update.enabled) return "暂时无法检查更新";
  if (props.progress) return props.progress;
  if (update.version)
    return (mandatoryUpdate.value ? "请更新至 " : "发现新版本 ") + update.version;
  if (mandatoryUpdate.value) return "需要更新";
  return props.latest ? update.message : "检查应用更新";
});
function copyInstallId() {
  uni.setClipboardData({ data: update.installId });
}
// #ifdef H5
// uni-app 包装的按键事件不保留 Shift 状态，直接处理浏览器的 Tab 和 Shift+Tab。
function dialogKey(event: KeyboardEvent) {
  if (event.key === "Escape") {
    event.preventDefault();
    emit("close");
  } else if (event.key === "Tab") {
    const buttons = document.querySelectorAll<HTMLElement>('.update-sheet [tabindex="0"]');
    const first = buttons[0], last = buttons[buttons.length - 1];
    if (document.activeElement === (event.shiftKey ? first : last)) {
      event.preventDefault();
      (event.shiftKey ? last : first)?.focus();
    }
  }
}
onMounted(() => {
  document.addEventListener("keydown", dialogKey);
  document.getElementById("update-close")?.focus();
});
onBeforeUnmount(() => document.removeEventListener("keydown", dialogKey));
// #endif
</script>

<template>
  <view class="update-mask">
    <view class="update-backdrop" aria-hidden="true" @click="emit('close')" @touchmove.stop.prevent />
    <view class="update-sheet" role="dialog" aria-modal="true" aria-labelledby="update-title">
      <view class="row update-header">
        <text id="update-title">应用更新</text>
        <button id="update-close" class="update-close" aria-label="关闭应用更新" tabindex="0" @click="emit('close')">
          <AppIcon name="close" :size="22" color="#98bfd4" />
        </button>
      </view>
      <view class="update-body" @touchmove.stop>
        <view class="row-start">
          <view class="update-icon" aria-hidden="true">
            <AppIcon name="upgrade" :size="26" color="#33dfff" />
          </view>
          <view class="update-summary">
            <view class="update-heading" role="status">{{ heading }}</view>
            <view>
              当前版本 {{ appManifest.versionName }}
              <text v-if="update.version"> · {{ update.action === "APK" ? "完整安装包" : "资源更新" }}</text>
            </view>
          </view>
        </view>
        <view v-if="mandatoryUpdate" class="update-required">可先完成当前单据或核对已提交的结果。开始新作业前，请完成更新。</view>
        <view v-if="!update.enabled" class="update-message" role="status">{{ update.unavailableReason }}</view>
        <view v-else-if="!progress && !latest && update.message" class="update-message" role="status">{{ update.message }}</view>
        <view v-if="update.notes" class="update-notes">
          <view>更新说明</view>
          <view>{{ update.notes }}</view>
        </view>
        <view v-if="update.enabled" class="update-details">
          <view class="row"><text>安装包版本</text><text>{{ update.apkCode || "—" }}</text></view>
          <view class="row"><text>资源版本</text><text>{{ update.resourceCode || "—" }}</text></view>
          <view v-if="update.installId" class="row">
            <text>安装编号</text>
            <button class="link update-copy" aria-label="复制完整安装编号" tabindex="0" @click="copyInstallId">
              <text class="update-id">{{ update.installId.slice(0, 12) }}…</text>
              <AppIcon name="copy" :size="15" color="#33dfff" />复制
            </button>
          </view>
        </view>
      </view>
      <button
        v-if="update.enabled"
        class="primary"
        :disabled="disabled || !!progress"
        :loading="!!progress"
        :tabindex="disabled || progress ? -1 : 0"
        @click="emit('check')"
      >{{ progress || (!update.ready ? "检查更新" : update.action === "APK" ? "前往安装" : "立即更新并重启") }}</button>
      <button v-else class="primary" tabindex="0" @click="emit('close')">知道了</button>
    </view>
  </view>
</template>

<style scoped>
.update-mask {
  position: fixed;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  background: #000d1db0;
}
.update-backdrop { position: absolute; inset: 0; }
.update-sheet {
  position: relative;
  display: flex;
  flex-direction: column;
  width: 100%;
  max-width: 520px;
  max-height: 90vh;
  padding: 21px 18px 16px;
  padding-bottom: calc(16px + env(safe-area-inset-bottom, 0px));
  border-radius: 21px 21px 0 0;
  border-top: 1px solid #28617c;
  background: #062c43;
  box-shadow: 0 -14px 45px #0002;
}
.update-header { margin-bottom: 16px; font-size: 17px; font-weight: 600; }
.update-close {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  margin: -9px -11px -9px 0;
  padding: 0;
  background: transparent;
}
.update-body { min-height: 0; overflow-y: auto; overscroll-behavior: contain; overflow-wrap: anywhere; }
.update-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 46px;
  height: 46px;
  border-radius: 13px;
  border: 1px solid #1a516b;
  background: #083e55;
}
.update-summary { min-width: 0; color: #91b5cc; font-size: 12px; line-height: 20px; }
.update-heading { color: #e9f7ff; font-size: 16px; line-height: 24px; font-weight: 600; }
.update-message, .update-notes, .update-required {
  margin-top: 14px;
  color: #bcd7e4;
  font-size: 13px;
  line-height: 1.7;
}
.update-notes { white-space: pre-wrap; }
.update-required { color: #ffcb90; }
.update-details {
  margin-top: 17px;
  padding: 0 13px;
  background: #042339;
  border: 1px solid #16455d;
  border-radius: 12px;
  color: #d7eaf3;
  font-size: 13px;
}
.update-details .row { min-height: 40px; gap: 6px; }
.update-details .row + .row { border-top: 1px solid #123e56; }
.update-details .row > text:first-child { color: #91b5cc; font-size: 12px; }
.update-copy { display: flex; align-items: center; gap: 4px; margin: 0; min-height: 40px; }
.update-id { color: #d7eaf3; margin-right: 5px; }
.update-sheet .primary { flex: none; width: 100%; margin-top: 18px; font-size: 15px; }
</style>
