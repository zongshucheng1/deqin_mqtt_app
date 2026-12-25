<script setup lang="ts">
import { api } from "../../services/api";
import type { WorkPreference } from "../../domain/types";
import AppIcon from "../../components/AppIcon.vue";
import { isWarehouse, warehouse } from "../../domain/warehouse";
import { computed, nextTick, ref } from "vue";
import { onBackPress, onHide, onUnload } from "@dcloudio/uni-app";
import PrinterPreference from "../../components/PrinterPreference.vue";
import ProfileServiceContent from "../../components/ProfileServiceContent.vue";
import AppUpdateSheet from "../../components/AppUpdateSheet.vue";
import AppShell from "../../components/AppShell.vue";
import { request } from "../../services/http";
import AsyncState from "../../components/AsyncState.vue";
import { useSession } from "../../stores/session";
import { usePage, go, confirm, errorText, toast } from "../../composables/page";
import {
  pendingWrites,
  resolvePending,
  type PendingWrite,
} from "../../services/journal";
import { timeText } from "../../domain/format";
import appManifest from "../../manifest.json";
import { latestVersionMessage, update, updates } from "../../services/app-update";
import { activeWrites, installationLocked, mandatoryUpdate } from "../../services/update-gate";
const session = useSession(),
  pending = ref<PendingWrite[]>([]),
  askingAboutPending = ref(false),
  busy = ref(false),
  actionError = ref(""),
  signingOut = ref(false),
  updateOpen = ref(false),
  directVoidMinutes = ref<number>();
const showUpdateEntry = computed(() => update.enabled || !!update.unavailableReason);
const updateProgress = computed(() => ({
  idle: "",
  checking: "正在检查",
  downloading: "正在下载",
  installing: "正在安装",
})[update.phase]);
const isLatest = computed(() =>
  !updateProgress.value && !mandatoryUpdate.value && !update.version && update.message === latestVersionMessage,
);
const updateStatus = computed(() => {
  if (!update.enabled) return "暂不可用";
  if (updateProgress.value) return updateProgress.value;
  if (mandatoryUpdate.value) return "需要更新";
  if (update.version) return "有新版本";
  if (isLatest.value) return "已是最新";
  return update.message ? "查看详情" : "";
});
function canInstallHere() {
  return updateOpen.value && !busy.value && !loading.value && !signingOut.value && !askingAboutPending.value &&
    !activeWrites.value && !!session.currentScope();
}
let pageEpoch = 0;
function closeUpdate() {
  if (installationLocked.value) return;
  // 关闭后再打开，也不能让上一次检查继续弹出安装确认。
  pageEpoch++;
  updateOpen.value = false;
  // #ifdef H5
  nextTick(() => document.getElementById("profile-update")?.focus());
  // #endif
}
function checkForUpdate() {
  const epoch = pageEpoch;
  void updates()?.manual(() => epoch === pageEpoch && canInstallHere());
}
const { loading, error, refresh } = usePage(async () => {
  pending.value = pendingWrites().filter(
    (p) => p.scope === session.currentScope(),
  );
  directVoidMinutes.value = undefined;
  if (factoryAdmin.value) {
    const scope = session.currentScope();
    try {
      const policy = await request<{ directVoidMinutes: number }>(
        "/inout/factory-policy",
        { data: { factoryId: session.factoryId } },
      );
      if (scope === session.currentScope())
        directVoidMinutes.value = policy.directVoidMinutes;
    } catch {
      // The settings page can still be opened to read or retry the factory policy.
    }
  }
});
function pendingTitle({ operation, payload }: PendingWrite) {
  if (operation.startsWith("handover:")) {
    const type = isWarehouse(payload.warehouseType) ? warehouse(payload.warehouseType).short : "";
    const post = type + (payload.direction === "IN" ? "入库岗" : "出库岗");
    return post + (payload.workerId === null ? "下班" : "交接班");
  }
  if (operation.startsWith("device-duty:"))
    return payload.workerId === null ? "设备下班" : "设备交接班";
  const names: Record<string, string> = {
    create: "入库提交",
    "change-area": "整批换区",
    "force-end": "管理员结束班次",
    supplement: "补录批次信息",
    outbound: "整批出库",
    review: "作废审批",
    "document-void": "单据作废",
    delete: "作废批次",
    "command-review": "复位命令核验",
    verify: "打印结果核验",
    cancel: "取消待发打印",
    retry: "重试打印",
  };
  return operation.startsWith("config")
    ? "打印配置"
    : names[operation.split(":")[0]] || "业务操作";
}
async function resolve(p: PendingWrite) {
  if (busy.value || askingAboutPending.value) return;
  askingAboutPending.value = true;
  try {
    if (!(await confirm(
      "核对原提交结果",
      mandatoryUpdate.value ? "更新前仅查询原请求结果，不会再次提交。"
        : "将使用原请求标识和原始内容向服务器核对。服务器幂等处理，不生成新请求标识。",
    ))) return;
  } finally { askingAboutPending.value = false; }
  busy.value = true;
  actionError.value = "";
  try {
    await resolvePending(p, () => session.currentScope());
    toast(/^(handover|device-duty|force-end):/.test(p.operation)
      ? "原请求已确认，请到交接班查看当前班次"
      : "原请求已确认，请查看对应批次或任务状态");
    pending.value = pendingWrites().filter(
      (x) => x.scope === session.currentScope(),
    );
  } catch (e) {
    actionError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
const factoryAdmin = computed(
  () =>
    !!session.context?.capabilities.factoryManage && !session.statisticsOnly,
);
const operatorPost = computed(() => !session.manager && session.workstation);
const label = computed(() =>
  operatorPost.value
    ? warehouse(operatorPost.value.warehouse).short +
      (operatorPost.value.direction === "IN" ? "入库操作员" : "出库操作员")
    : session.roleLabel,
);
const preferences = computed(() =>
  session.preferences.filter((pref) => {
    const post = operatorPost.value;
    if (
      post &&
      (pref.direction !== post.direction ||
        pref.warehouseType !== post.warehouse)
    )
      return false;
    return pref.direction === "IN"
      ? session.inboundTypes.includes(pref.warehouseType)
      : pref.warehouseType === "PEELING" &&
          session.outboundTypes.includes("PEELING");
  }),
);
const dryerOptions = computed(
  () =>
    session.production?.targetDevices
      .filter((d) => d.warehouseType === "DRYING")
      .map((d) => ({
        ...d,
        name: [d.name, d.code].filter(Boolean).join(" · "),
      })) || [],
);
async function choosePreference(pref: WorkPreference, id?: string) {
  if (busy.value) return;
  busy.value = true;
  actionError.value = "";
  try {
    if (!id && pref.direction === "IN") throw new Error("该项已不可用，请刷新");
    if (pref.direction === "OUT" && !id && !(await confirm("解除绑定", "确认解绑本账号指定的烘干机？旋切出库岗重新接班前需绑定烘干机。"))) return;
    const update =
      pref.direction === "IN"
        ? { defaultWarehouseId: id }
        : { targetDryerId: id || null };
    await api.saveWorkPreference({
      warehouseType: pref.warehouseType,
      direction: pref.direction,
      ...update,
    });
    await refresh();
    toast("已保存作业设置");
  } catch (e) {
    actionError.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
const preferenceRows = computed(() =>
  preferences.value.map((pref) => {
    const inbound = pref.direction === "IN";
    const options = inbound
      ? session
          .inboundOptions(pref.warehouseType)
          .map((w) => ({ id: w.id, name: w.warehouseName }))
      : [...dryerOptions.value, ...(pref.targetDryerId ? [{ id: "", name: "旋切出库岗下班后解除绑定" }] : [])];
    const selected = options.findIndex(
      (option) =>
        option.id === (inbound ? pref.defaultWarehouseId : pref.targetDryerId),
    );
    const title = inbound
      ? preferences.value.length > 1
        ? warehouse(pref.warehouseType).short + "指定入库仓库"
        : "指定入库仓库"
      : "指定烘干机";
    return {
      pref,
      options,
      selected,
      title,
      description:
        options[selected]?.name ||
        (inbound ? "请选择本岗入库仓" : "请选择本账号作业设备"),
    };
  }),
);

interface Service {
  page: string;
  title: string;
  description: string;
  icon: string;
  tone?: "warm" | "cool";
  query?: string;
}
const services = computed(() => {
  const rows: Service[] = [];
  if (session.canReadFinishedHistory)
    rows.push({
      page: "finished-scan",
      title: "扫码查成品",
      description: "扫描标签查看批次详情和出库信息",
      icon: "qr-scan",
    });
  if (session.printTypes.length)
    rows.push(
      {
        page: "print",
        title: "统一打印中心",
        description: "查看本厂授权仓库的任务",
        icon: "print",
      },
      {
        page: "printers",
        title: "工厂打印状态",
        description: "查看电脑、打印队列和连接状态",
        icon: "warehouse",
      },
    );
  if (factoryAdmin.value && session.manager)
    rows.push({
      page: "members",
      title: "人员管理",
      description: "维护人员、岗位与授权",
      icon: "users",
    });
  if (session.canSeeShipments)
    rows.push({
      page: "customers",
      title: "客户出货",
      description: "查看出货张数、类型与规格",
      icon: "truck",
      tone: "cool",
    });
  if (factoryAdmin.value)
    rows.push(
      {
        page: "factory-settings",
        query: "view=warehouses",
        title: "仓库管理",
        description: "查看、维护本厂实体仓",
        icon: "box",
      },
      {
        page: "factory-settings",
        query: "view=policy",
        title: "回退时限",
        description:
          directVoidMinutes.value == null
            ? "查看本厂直接作废时限"
            : "本厂当前设置 " + directVoidMinutes.value + " 分钟",
        icon: "shift",
        tone: "warm",
      },
    );
  if (session.canShift)
    rows.push({
      page: "handover",
      title: "交接班",
      description: "查看班次与交接情况",
      icon: "shift",
    });
  if (session.canApprove)
    rows.push({
      page: "approvals",
      title: "作废审批",
      description: "处理超时作废申请",
      icon: "shield",
      tone: "warm",
    });
  if (session.canHistory)
    rows.push({
      page: "ledger",
      title: "出入库台账",
      description: "查看授权仓库的收发明细",
      icon: "records",
    });
  if (
    session.locations.some(
      (w) => w.actions?.includes("STOCK") || w.actions?.includes("HISTORY"),
    )
  )
    rows.push({
      page: "statistics",
      title: "业务统计",
      description: "查看各库收发与结存",
      icon: "statistics",
    });
  return rows;
});
const canSwitchPost = computed(
  () => !session.manager && session.workstations.length > 1,
);
const hasServices = computed(
  () =>
    showUpdateEntry.value ||
    services.value.length ||
    preferenceRows.value.length ||
    canSwitchPost.value ||
    factoryAdmin.value,
);

async function openSignOut() {
  signingOut.value = true;
  // #ifdef H5
  await nextTick();
  document.getElementById("profile-cancel")?.focus();
  // #endif
}
function closeSignOut() {
  signingOut.value = false;
  // #ifdef H5
  nextTick(() => document.getElementById("profile-signout")?.focus());
  // #endif
}
function confirmSignOut() {
  if (!signingOut.value) return;
  signingOut.value = false;
  session.logout();
}
function dialogKey(event: KeyboardEvent) {
  // #ifdef H5
  if (event.key === "Escape") {
    event.preventDefault();
    closeSignOut();
  } else if (event.key === "Tab") {
    event.preventDefault();
    const target =
      (event.target as HTMLElement)?.id === "profile-cancel"
        ? "profile-confirm"
        : "profile-cancel";
    document.getElementById(target)?.focus();
  }
  // #endif
}
onBackPress(() => {
  if (installationLocked.value) return true;
  if (updateOpen.value) {
    closeUpdate();
    return true;
  }
  if (signingOut.value) {
    closeSignOut();
    return true;
  }
  return false;
});
onHide(() => {
  pageEpoch++;
  signingOut.value = false;
});
onUnload(() => { pageEpoch++; });
</script>

<template>
  <AppShell title="我的" active="mine">
    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <view class="profile-card">
        <view class="profile-identity">
          <view class="profile-avatar" aria-hidden="true"
            ><AppIcon name="mine" :size="22" color="#65e1f4"
          /></view>
          <view class="profile-info">
            <text class="profile-name">{{ session.context?.username }}</text>
            <text class="profile-role"
              >{{ session.factory?.factoryName }} · {{ label }}</text
            >
          </view>
            <text class="profile-badge">已登录</text>
        </view>
      </view>
      <view v-if="hasServices" class="profile-heading"
        ><text class="heading-label">我的服务</text></view
      >
      <view v-if="hasServices" class="profile-services">
        <button
          v-if="canSwitchPost"
          class="service-row"
          @click="go('workstation')"
        >
          <ProfileServiceContent
            icon="arrow-left-right"
            title="切换上班岗位"
            :description="operatorPost ? label : '选择本次作业岗位'"
          />
        </button>
        <picker
          v-for="row in preferenceRows"
          :key="row.pref.warehouseType + row.pref.direction"
          class="service-row"
          :aria-label="row.title"
          :disabled="busy"
          :range="row.options"
          range-key="name"
          :value="Math.max(0, row.selected)"
          @change="
            choosePreference(
              row.pref,
              row.options[Number($event.detail.value)]?.id,
            )
          "
        >
          <ProfileServiceContent
            :icon="row.pref.direction === 'IN' ? 'box' : 'warehouse'"
            :title="row.title"
            :description="row.description"
          />
        </picker>
        <PrinterPreference v-for="p in preferences.filter(p => p.direction === 'IN')" :key="'print-' + p.warehouseType"
          class="service-row" profile :kind="p.warehouseType" :disabled="busy" @saving="busy = $event" />
        <button
          v-for="row in services"
          :key="row.title"
          class="service-row"
          @click="go(row.page, row.query)"
        >
          <ProfileServiceContent
            :icon="row.icon"
            :title="row.title"
            :description="row.description"
            :tone="row.tone"
          />
        </button>
        <button
          v-if="showUpdateEntry"
          id="profile-update"
          class="service-row"
          tabindex="0"
          aria-haspopup="dialog"
          :aria-expanded="updateOpen"
          @click="updateOpen = true"
        >
          <ProfileServiceContent
            icon="upgrade"
            title="应用更新"
            :description="'当前版本 ' + appManifest.versionName"
          >
            <text
              v-if="updateStatus"
              class="update-status"
              :class="{ 'update-available': mandatoryUpdate || update.version }"
            >{{ updateStatus }}</text>
          </ProfileServiceContent>
        </button>
      </view>
      <view v-if="pending.length" class="profile-heading">
        <text class="heading-label">待确认操作</text>
        <text class="subtext">{{ pending.length }} 项</text>
      </view>
      <view v-for="p in pending" :key="p.key" class="panel">
        <view class="record-title">{{ pendingTitle(p) }}</view>
        <view class="record-meta">{{
          timeText(p.createdAt, session.factory?.timezone)
        }}</view>
        <view class="notice amber"
          >原提交可能已成功，核对前不要新建相同业务。</view
        >
        <button
          class="profile-button verify-pending"
          :disabled="busy"
          :loading="busy"
          @click="resolve(p)"
        >
          核对原提交结果
        </button>
      </view>
      <view v-if="actionError" class="error-box">{{ actionError }}</view>
      <button
        id="profile-signout"
        class="profile-button profile-signout"
        @click="openSignOut"
      >
        退出登录
      </button>
      <view v-if="!showUpdateEntry" class="app-version">版本 {{ appManifest.versionName }}</view>
      <AppUpdateSheet
        v-if="showUpdateEntry && updateOpen"
        :latest="isLatest"
        :progress="updateProgress"
        :disabled="!canInstallHere()"
        @check="checkForUpdate"
        @close="closeUpdate"
      />
      <view
        v-if="signingOut"
        class="signout-mask"
        @click="closeSignOut"
        @touchmove.stop.prevent
        @keydown="dialogKey"
      >
        <view
          class="signout-dialog"
          @click.stop
          role="alertdialog"
          aria-modal="true"
          aria-labelledby="profile-signout-title"
          aria-describedby="profile-signout-message"
        >
          <text id="profile-signout-title" class="dialog-title">退出登录</text>
          <text id="profile-signout-message" class="dialog-message">{{
            pending.length
              ? "待确认请求会保留在本设备，重新登录相同账号与工厂后继续核对。确定退出？"
              : "退出登录不会结束当前班次。确定退出当前账号？"
          }}</text>
          <view class="dialog-actions">
            <button
              id="profile-cancel"
              tabindex="0"
              class="profile-button"
              @click="closeSignOut"
            >
              取消
            </button>
            <button
              id="profile-confirm"
              tabindex="0"
              class="profile-button dialog-confirm"
              @click="confirmSignOut"
            >
              确认退出
            </button>
          </view>
        </view>
      </view>
    </AsyncState>
  </AppShell>
</template>

<style scoped>
.update-status {
  flex: none;
  font-size: 11px;
  line-height: 1.5;
  font-weight: 500;
  color: #75e3f3;
}
.update-available {
  padding: 3px 7px;
  border-radius: 6px;
  background: #4b3928;
  color: #ffd09a;
}
.profile-card,
.profile-services {
  overflow: hidden;
  border: 1px solid #17506b;
  border-radius: 15px;
  background: #062c43;
}
.profile-card {
  padding: 14px;
}
.profile-identity {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 51px;
}
.profile-avatar {
  display: flex;
  flex: 0 0 43px;
  height: 43px;
  align-items: center;
  justify-content: center;
  border: 1px solid #1a516b;
  border-radius: 13px;
  background: #07394e;
}
.profile-info {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}
.profile-name,
.heading-label {
  display: block;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.4;
  color: #e9f7ff;
}
.profile-role {
  display: block;
  font-size: 11px;
  color: #91b5cc;
  line-height: 1.55;
}
.profile-badge {
  flex: none;
  background: #104159;
  color: #8ce8ff;
  border-radius: 5px;
  font-size: 10px;
  font-weight: 550;
  padding: 3px 7px;
}
.profile-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 12px 0 8px;
}
.heading-label {
  padding-left: 8px;
  border-left: 3px solid #33dfff;
}
.service-row {
  display: block;
  width: 100%;
  margin: 0;
  border: 0;
  border-radius: 0;
  padding: 0;
  background: transparent;
}
.service-row + .service-row {
  border-top: 1px solid #154158;
}
.profile-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid #255b70;
  background: #103d52;
  color: #c2e7f3;
  font-size: 14px;
  line-height: 1.5;
  font-weight: 600;
}
.verify-pending {
  width: 100%;
  margin-top: 10px;
}
.profile-signout {
  width: 100%;
  margin-top: 18px;
  color: #ffaaa8;
  border-color: #985962;
}
.profile-signout:active {
  background: #572b39;
  color: #ffd2d0;
}
.app-version {
  margin-top: 12px;
  letter-spacing: 0;
}
.signout-mask {
  position: fixed;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 22px;
  background: #010b16a8;
}
.signout-dialog {
  width: 100%;
  max-width: 440px;
  padding: 20px;
  border: 1px solid #28617c;
  border-radius: 16px;
  background: #062c43;
  box-shadow: 0 12px 30px #0007;
}
.dialog-title {
  display: block;
  font-size: 17px;
  font-weight: 600;
  line-height: 1.4;
  color: #e9f7ff;
}
.dialog-message {
  display: block;
  margin: 12px 0 20px;
  font-size: 14px;
  color: #abc8d7;
}
.dialog-actions {
  display: flex;
  gap: 10px;
}
.dialog-actions > button {
  flex: 1;
  min-width: 0;
}
.dialog-confirm {
  border-color: #33dfff;
  background: #33dfff;
  color: #022c40;
}
</style>
