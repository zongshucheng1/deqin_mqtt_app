<script setup lang="ts">
import AppArrow from "../../components/AppArrow.vue";
import AppIcon from "../../components/AppIcon.vue";
import { ref, computed, onScopeDispose } from "vue";
import { mandatoryUpdate, registerWork } from "../../services/update-gate";
import { onBackPress, onLoad, onShow } from "@dcloudio/uni-app";
import { usePageHelp } from "../../composables/page-help";
import AppShell from "../../components/AppShell.vue";
import HelpButton from "../../components/HelpButton.vue";
import RecordCard from "../../components/RecordCard.vue";
import { warehouses, isWarehouse } from "../../domain/warehouse";
import type { Warehouse, RecordItem } from "../../domain/types";
import { api } from "../../services/api";
import { requireSession, useSession } from "../../stores/session";
import { errorText, go } from "../../composables/page";
onBackPress(usePageHelp());
const session = useSession();
const allowed = computed(() =>
  warehouses.filter(
    (w) =>
      session.outboundTypes.includes(w.code) &&
      (session.manager ||
        (session.workstation?.direction === "OUT" &&
          session.workstation.warehouse === w.code)),
  ),
);
const manualOpen = ref(false);
const kind = ref<Warehouse>("RAW_WOOD"),
  content = ref(""),
  busy = ref(false),
  error = ref(""),
  manualNo = ref(""),
  manualQueried = ref(false),
  manualResults = ref<RecordItem[]>([]);
const cameraOpen = ref(false);
onScopeDispose(registerWork({
  kind: "scan", scope: () => session.currentScope(), id: () => kind.value,
  active: () => cameraOpen.value || busy.value || !!content.value.trim() || !!manualNo.value.trim(),
}));
onLoad((q) => {
  if (isWarehouse(q?.warehouse)) kind.value = q!.warehouse;
});
onShow(() => {
  requireSession()
    .then(() => {
      if (!allowed.value.length) throw new Error("当前岗位没有出库权限");
      if (!allowed.value.some((w) => w.code === kind.value) && allowed.value[0])
        kind.value = allowed.value[0].code;
    })
    .catch((e) => (error.value = errorText(e)));
  busy.value = false;
});
async function resolve() {
  if (busy.value || !session.outboundTypes.includes(kind.value)) return;
  error.value = "";
  if (!content.value.trim()) {
    error.value = "请扫码或输入完整二维码内容";
    return;
  }
  busy.value = true;
  try {
    const r = await api.resolve(
      content.value.trim(),
      session.manager ? undefined : kind.value,
    );
    if (r.stockStatus !== "IN_STOCK" || r.voidFlag)
      throw new Error(
        r.voidFlag ? "该批已作废，不能出库" : "该批已出库，不能重复出库",
      );
    go(
      "checkout",
      "id=" + r.id + "&code=" + encodeURIComponent(content.value.trim()),
    );
    content.value = "";
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function findByNumber() {
  if (busy.value || !session.outboundTypes.includes(kind.value)) return;
  error.value = "";
  manualResults.value = [];
  manualQueried.value = false;
  const value = manualNo.value.trim();
  if (!value || value.length > 64) {
    error.value = "请输入不超过64字的完整业务单号";
    return;
  }
  busy.value = true;
  try {
    const page = await api.records({
      warehouseType: kind.value,
      recordNo: value,
      pageNum: 1,
      pageSize: 20,
    });
    manualResults.value = page.rows.filter(
      (record) =>
        record.recordNo === value && record.warehouseType === kind.value,
    );
    manualQueried.value = true;
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function selectManual(id: string) {
  if (busy.value || !session.outboundTypes.includes(kind.value)) return;
  busy.value = true;
  error.value = "";
  try {
    const record = await api.record(id);
    if (record.warehouseType !== kind.value)
      throw new Error("该批次不属于当前选择的仓库");
    if (record.stockStatus !== "IN_STOCK" || record.voidFlag)
      throw new Error(
        record.voidFlag ? "该批已作废，不能出库" : "该批已出库，不能重复出库",
      );
    go("checkout", "id=" + record.id);
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
function scan() {
  // #ifdef H5
  error.value =
    "浏览器不支持原生扫码，请使用Android APP或输入标签上的完整二维码内容。";
  return;
  // #endif
  // #ifndef H5
  if (busy.value || !session.outboundTypes.includes(kind.value)) return;
  if (mandatoryUpdate.value || cameraOpen.value) return;
  cameraOpen.value = true;
  uni.scanCode({
    onlyFromCamera: true,
    complete: () => { cameraOpen.value = false; },
    scanType: ["qrCode"],
    success: (r) => {
      content.value = r.result;
      resolve();
    },
    fail: (e) => {
      error.value = e.errMsg?.includes("cancel")
        ? "已取消扫码"
        : "无法使用摄像头，请在系统设置中授权后重试";
    },
  });
  // #endif
}
</script>
<template>
  <AppShell title="扫码整批出库" back :nav="false">
    <view class="panel"
      ><view class="scan-head"
        ><text class="form-heading">读取批次标签</text
        ><button
          v-if="allowed.length"
          class="link"
          :disabled="busy || mandatoryUpdate"
          @click="scan"
        >
          <AppIcon name="qr-scan" :size="16" /> 打开摄像头扫码
        </button></view
      >
      <view class="field"
        ><text class="field-label">批次码</text
        ><view class="input-box">
          <textarea
            v-model="content"
            auto-height
            maxlength="512"
            placeholder="扫描或输入批次码"
            aria-label="批次码"
          /></view
      ></view>
      <button
        class="primary"
        :loading="busy"
        :disabled="busy || !allowed.length"
        @click="resolve"
      >
        识别并核对批次
      </button></view
    >
    <view v-if="error" class="error-box">{{ error }}</view>
    <button
      v-if="session.canHistory"
      class="link"
      @click="manualOpen = !manualOpen"
    >
      {{ manualOpen ? "收起业务单号查询" : "按业务单号查询" }}
    </button>
    <view v-if="manualOpen && session.manager" class="panel"
      ><view class="form-heading">出库库类</view
      ><picker
        :range="allowed"
        range-key="name"
        :value="allowed.findIndex((w) => w.code === kind)"
        @change="
          kind = allowed[Number($event.detail.value)].code;
          error = '';
          manualResults = [];
          manualQueried = false;
        "
        ><view class="input-box picker-value"
          ><text class="picker-label">{{
            allowed.find((w) => w.code === kind)?.name
          }}</text
          ><AppArrow /></view></picker></view
    ><view
      v-if="session.canHistory && manualOpen"
      class="panel manual-number-lookup"
      ><view class="form-heading help-heading">
        <text>按业务单号查询</text>
        <HelpButton
          title="业务单号查询说明"
          :content="[
            '摄像头无法使用时，输入标签上的完整业务单号。',
            '查询仅限当前授权工厂和所选仓库，选择批次后仍需核对并确认出库。',
          ]"
        />
      </view>
      <view class="field"
        ><text class="field-label">完整业务单号</text
        ><view class="input-box"
          ><input
            v-model="manualNo"
            aria-label="完整业务单号"
            maxlength="64"
            confirm-type="search"
            placeholder="请输入完整业务单号"
            @confirm="findByNumber" /></view></view
      ><button
        class="secondary"
        :disabled="busy"
        :loading="busy"
        @click="findByNumber"
      >
        查询业务单号</button
      ><view v-if="manualQueried && !manualResults.length" class="notice amber"
        >当前工厂及仓库未找到该单号，请检查完整单号和仓库选择。</view
      ><view v-if="manualResults.length" class="notice"
        >请选择下方批次核对，本步不会扣减库存。</view
      ><RecordCard
        v-for="record in manualResults"
        :key="record.id"
        :record="record"
        select-mode
        @select="selectManual" /></view
  ></AppShell>
</template>
<style scoped>
.scan-head,
.scan-head .link {
  display: flex;
  align-items: center;
  gap: 5px;
}
.scan-head {
  justify-content: space-between;
  margin-bottom: 12px;
}
.scan-head .form-heading {
  margin: 0;
  border-left: 3px solid #33dfff;
  padding-left: 8px;
}
.input-box textarea {
  width: 100%;
  min-height: 22px;
}
</style>
