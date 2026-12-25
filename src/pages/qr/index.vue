<script setup lang="ts">
import { computed, ref, onUnmounted } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import { api } from "../../services/api";
import { labelPreview, type LabelTemplate } from "../../services/label-preview";
import { labelSummary } from "../../domain/print-display";
import { usePage, go, errorText } from "../../composables/page";
import type { RecordItem } from "../../domain/types";
import { warehouse } from "../../domain/warehouse";
import { useSession } from "../../stores/session";
const session = useSession(),
  id = ref(""),
  record = ref<RecordItem>(),
  template = ref<LabelTemplate>("PC_80");
const url = ref(""),
  previewError = ref(""),
  pending = ref(false);
let generation = 0;
const standardName = computed(() =>
  record.value?.warehouseType === "RAW_WOOD" ? "A4 原木标签" : "标准纵版标签",
);
onLoad((q) => {
  id.value = String(q?.id || "");
  if (q?.template === "STANDARD") template.value = "STANDARD";
});
onUnmounted(() => {
  generation++;
});
async function preview(chosen: LabelTemplate) {
  const batch = record.value;
  if (!batch) return;
  const scope = session.currentScope(),
    ticket = ++generation;
  template.value = chosen;
  url.value = "";
  previewError.value = "";
  pending.value = true;
  try {
    const image = await labelPreview(batch.factoryId, batch.id, chosen);
    if (ticket === generation && scope === session.currentScope())
      url.value = image;
  } catch (e) {
    if (ticket === generation && scope === session.currentScope())
      previewError.value = errorText(e);
  } finally {
    if (ticket === generation) pending.value = false;
  }
}
const { loading, error, refresh } = usePage(async () => {
  generation++;
  record.value = undefined;
  url.value = "";
  const scope = session.currentScope(),
    batch = await api.record(id.value);
  if (scope !== session.currentScope() || batch.factoryId !== session.factoryId)
    throw new Error("当前工厂已更改，请重新读取");
  if (
    !session.printTypes.includes(batch.warehouseType) ||
    !session.locations.some(
      (w) => w.id === batch.warehouseId && w.actions?.includes("PRINT"),
    )
  )
    throw new Error("当前岗位无权查看打印标签");
  if (batch.voidFlag) throw new Error("该批次已作废");
  record.value = batch;
  await preview(template.value);
});
</script>
<template>
  <AppShell title="入库标签" back>
    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <template v-if="record">
        <view class="row report-toolbar"
          ><text class="subtext"
            >{{
              record.warehouseName || warehouse(record.warehouseType).name
            }}
            · {{ record.recordNo }}</text
          ></view
        >
        <view class="segments"
          ><button
            :class="{ active: template === 'PC_80' }"
            @click="preview('PC_80')"
          >
            80 × 80 mm 热敏标签</button
          ><button
            :class="{ active: template === 'STANDARD' }"
            @click="preview('STANDARD')"
          >
            {{ standardName }}
          </button></view
        >
        <view class="panel center"
          ><view v-if="pending" class="subtext">正在读取标签…</view
          ><image
            v-else-if="url"
            class="label-image"
            :src="url"
            mode="widthFix"
            @error="previewError = '标签图像加载失败'"
          />
          <view v-if="previewError" class="error-box"
            >{{ previewError
            }}<button class="link" @click="preview(template)">
              重试预览
            </button></view
          ></view
        >
        <view class="panel"
          ><view v-for="[label, value] in labelSummary(record)" :key="label" class="reading">
            <text>{{ label }}</text><b class="safe-word">{{ value }}</b>
          </view>
          <view v-if="record.qrContent" class="qr-content">{{
            record.qrContent
          }}</view></view
        >
        <view class="button-row"
          ><button class="secondary" @click="go('detail', 'id=' + record.id)">
            查看入库批次</button
          ><button
            class="primary"
            @click="go('print', 'recordId=' + record.id)"
          >
            查看打印任务
          </button></view
        >
      </template>
    </AsyncState>
  </AppShell>
</template>
<style scoped lang="scss">
@import "../../styles/report.scss";
.label-image {
  width: 100%;
  max-width: 460px;
  display: block;
  margin: auto;
}
</style>
