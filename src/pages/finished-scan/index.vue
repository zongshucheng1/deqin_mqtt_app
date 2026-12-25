<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppIcon from "../../components/AppIcon.vue";
import AppShell from "../../components/AppShell.vue";
import RecordDetail from "../../components/RecordDetail.vue";
import { errorText } from "../../composables/page";
import type { RecordItem } from "../../domain/types";
import { api } from "../../services/api";
import { requireSession, useSession } from "../../stores/session";

const session = useSession();
const content = ref(""), error = ref(""), loading = ref(true), busy = ref(false);
const result = ref<RecordItem>(), resultScope = ref("");
const allowed = computed(() => session.ready && session.canReadFinishedHistory);
function hasAccess(row: RecordItem) {
  return row.warehouseType === "DRYING" && row.factoryId === session.factoryId &&
    session.locations.some(w => w.id === row.warehouseId && w.warehouseType === "DRYING" && w.actions?.includes("HISTORY"));
}
const visibleResult = computed(() => {
  const row = result.value;
  if (row && allowed.value && resultScope.value === session.currentScope() && hasAccess(row)) return row;
});

onLoad(async () => {
  try {
    await requireSession();
  } catch (e) {
    error.value = errorText(e);
  } finally {
    loading.value = false;
  }
});
watch(content, () => { result.value = undefined; error.value = ""; }, { flush: "sync" });

async function lookup() {
  if (!allowed.value || busy.value) return;
  const code = content.value.trim(), scope = session.currentScope();
  if (!code) return;
  result.value = undefined;
  error.value = "";
  busy.value = true;
  try {
    const row = await api.finishedDetail(code);
    if (scope !== session.currentScope() || code !== content.value.trim()) return;
    if (!hasAccess(row)) throw new Error("当前账号无权查看此成品批次");
    resultScope.value = scope;
    result.value = row;
  } catch (e) {
    if (scope === session.currentScope() && code === content.value.trim()) error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}

function scan() {
  if (!allowed.value || busy.value) return;
  const scope = session.currentScope();
  result.value = undefined;
  error.value = "";
  uni.scanCode({
    onlyFromCamera: true,
    scanType: ["qrCode"],
    success: ({ result: code }) => {
      if (scope !== session.currentScope()) return;
      content.value = code;
      void lookup();
    },
    fail: e => {
      if (scope === session.currentScope() && !e.errMsg?.includes("cancel"))
        error.value = "无法扫码，请检查相机权限或输入标签二维码内容";
    },
  });
}
</script>

<template>
  <AppShell class="finished-scan-screen" title="扫码查成品" title-first back :nav="false">
    <view v-if="loading" class="panel">正在读取仓库权限…</view>
    <view v-else-if="!allowed" class="notice amber">{{ error || "当前账号没有成品仓历史查询权限" }}</view>
    <template v-else>
      <view class="panel finished-scan-panel">
        <!-- #ifndef H5 -->
        <button class="primary finished-scan-trigger" :disabled="busy" @click="scan">
          <AppIcon name="qr-scan" :size="20" color="#042b3d" aria-hidden="true" />
          <text>扫描成品标签</text>
        </button>
        <!-- #endif -->
        <view class="field finished-scan-field">
          <text class="field-label">成品标签二维码内容</text>
          <view class="input-box">
            <textarea
              v-model="content"
              class="finished-scan-textarea"
              maxlength="160"
              auto-height
              :disabled="busy"
              aria-label="成品标签二维码内容"
              placeholder="输入或粘贴完整二维码内容"
              placeholder-style="color: #9ab2c4;"
            />
          </view>
        </view>
        <button
          class="secondary finished-scan-lookup"
          :loading="busy"
          :disabled="busy || !content.trim()"
          @click="lookup"
        >查看成品详情</button>
      </view>
      <view v-if="error" class="error-box">{{ error }}</view>
      <RecordDetail v-if="visibleResult" :record-id="visibleResult.id" :read-only-record="visibleResult" />
    </template>
  </AppShell>
</template>
