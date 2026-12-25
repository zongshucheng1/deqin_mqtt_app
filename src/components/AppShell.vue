<script setup lang="ts">
import { computed, inject } from "vue";
import { activeHelpKey } from "../composables/page-help";
import { useSession } from "../stores/session";
import AppIcon from "./AppIcon.vue";
import AppArrow from "./AppArrow.vue";
import { update } from "../services/app-update";
import { mandatoryUpdate, installationLocked } from "../services/update-gate";

const props = withDefaults(
  defineProps<{
    title: string;
    subtitle?: string;
    titleFirst?: boolean;
    brand?: boolean;
    titleIcon?: string;
    active?: string;
    back?: boolean;
    nav?: boolean;
    backHandler?: () => void;
    wide?: boolean;
  }>(),
  { nav: true, brand: true },
);

const session = useSession();
const activeHelp = inject(activeHelpKey, null);
const links = computed(() => {
  const chair = session.statisticsOnly;
  const manager = session.manager;
  const items = [
    [
      "home",
      chair ? "statistics" : "home",
      chair ? "经营总览" : manager ? "管理台" : "工作台",
    ],
  ];
  if (
    manager &&
    (session.inboundTypes.length ||
      session.outboundTypes.length ||
      session.canApprove)
  )
    items.push(["work", "box", "作业"]);
  if (!chair && !manager && session.canHistory)
    items.push(["ledger", "records", "单据"]);
  if (
    session.locations.some(
      (w) => w.actions?.includes("STOCK") || w.actions?.includes("HISTORY"),
    )
  )
    items.push(["statistics", "statistics", "统计"]);
  items.push(["mine", "mine", "我的"]);
  return items;
});
const main = computed(
  () => props.nav && links.value.some(([page]) => page === props.active),
);
const eyebrow = computed(
  () => props.subtitle ?? session.factory?.factoryName ?? "",
);
function go(page: string) {
  if (page !== props.active)
    uni.redirectTo({ url: "/pages/" + page + "/index" });
}
function backPage() {
  if (props.backHandler) return props.backHandler();
  if (getCurrentPages().length > 1) uni.navigateBack();
  else go("home");
}
</script>
<template>
  <view
    class="screen"
    :class="{ 'wide-screen': wide, 'screen-secondary': !main, 'help-open': !!activeHelp }"
  >
    <view class="topbar">
      <button
        v-if="back || !main"
        class="back"
        aria-label="返回"
        @click="backPage"
      >
        <AppArrow direction="left" variant="plain" :size="17" />
      </button>
      <image
        v-if="brand"
        class="topbar-icon"
        src="/static/app-icons/logo-96.png"
        mode="aspectFit"
        aria-hidden="true"
      />
      <view class="topbar-heading">
        <text v-if="eyebrow && !titleFirst" class="topbar-subtitle">{{ eyebrow }}</text>
        <view v-if="$slots.titleHelp" class="help-heading">
          <text class="topbar-title">{{ title }}</text>
          <slot name="titleHelp" />
        </view>
        <text v-else class="topbar-title">{{ title }}</text>
        <text v-if="eyebrow && titleFirst" class="topbar-subtitle">{{ eyebrow }}</text>
      </view>
      <slot name="right" />
    </view>
    <view class="content">
      <view v-if="mandatoryUpdate && active !== 'mine'" class="notice amber" role="status">
        请办完当前单据后到「我的」更新 APP。更新前可查单及核对原提交。
      </view>
      <view v-else-if="main && active !== 'mine' && update.ready && update.action === 'APK' && update.phase === 'idle'" class="notice" role="status">
        新版 APP {{ update.version }} 已下载，请到「我的 → 应用更新」确认安装。
      </view>
      <slot />
    </view>
    <view v-if="installationLocked" class="update-blocker" role="status" @touchmove.stop.prevent>
      正在安装更新，请稍候…
    </view>
    <view v-if="main" class="bottom-nav">
      <button
        v-for="[page, symbol, label] in links"
        :key="page"
        class="nav-item"
        :class="{ active: active === page }"
        :aria-label="label"
        @click="go(page)"
      >
        <view class="nav-symbol"
          ><AppIcon
            :name="symbol"
            :size="21"
            :color="active === page ? '#33dfff' : '#81a4be'"
        /></view>
        <text>{{ label }}</text>
      </button>
    </view>
  </view>
</template>
<style scoped>
.update-blocker {
  position: fixed;
  inset: 0;
  z-index: 10000;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(5, 22, 35, .94);
  color: #fff;
}
.topbar-icon {
  flex: 0 0 32px;
  width: 32px;
  height: 32px;
  border-radius: 6px;
  overflow: hidden;
}
.topbar-heading {
  flex: 1;
  min-width: 0;
}
.help-heading .topbar-title {
  flex: 0 1 auto;
}
.topbar-title,
.topbar-subtitle {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.topbar-subtitle {
  color: #9bb7c9;
  font-size: 11px;
  margin-bottom: 2px;
}
.screen-secondary {
  padding-bottom: env(safe-area-inset-bottom, 0px);
}
</style>
