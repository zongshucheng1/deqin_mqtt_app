<script setup lang="ts">
import AppArrow from "../../components/AppArrow.vue";
import { onBackPress, onLoad } from "@dcloudio/uni-app";
import { usePageHelp } from "../../composables/page-help";
import AppShell from "../../components/AppShell.vue";
import HelpButton from "../../components/HelpButton.vue";
import AsyncState from "../../components/AsyncState.vue";
import { usePrinterStatus } from "../../composables/printer-setup";
import { go } from "../../composables/page";
import { isWarehouse } from "../../domain/warehouse";
import { gpHardwareText } from "../../domain/print-display";
import { useSession } from "../../stores/session";

onBackPress(usePageHelp());
const session = useSession();
const { kind, allowed, targets, loading, error, refresh } = usePrinterStatus();
onLoad((query) => {
  if (isWarehouse(query?.warehouse)) kind.value = query!.warehouse;
});
function changeWarehouse(e: { detail: { value: string | number } }) {
  const selected = allowed.value[Number(e.detail.value)];
  if (!selected) return;
  kind.value = selected.code;
  refresh();
}
</script>
<template>
  <AppShell title="工厂打印状态" back>
    <template #titleHelp>
      <HelpButton
        title="工厂打印说明"
        :content="[
          '设备生产和代录按生产设备打印。外购和普通入库按“我的”中本账号选择的打印机打印。',
          '实际执行结果请在打印中心核对。',
        ]"
      />
    </template>
    <picker :range="allowed" range-key="name" :value="allowed.findIndex(w => w.code === kind)" :disabled="loading" @change="changeWarehouse">
      <view class="input-box picker-value"><text class="picker-label">{{ allowed.find(w => w.code === kind)?.name }}</text><AppArrow /></view>
    </picker>

    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <view v-for="target in targets" :key="target.id" class="panel">
        <view class="row">
          <text class="form-heading">{{ target.printerName || target.queueName }}</text>
          <text :class="['tag', target.available ? 'blue' : 'gray']">{{ target.available ? '已启用' : '不可用' }}</text>
        </view>
        <view class="reading"><text>执行电脑</text><b>{{ target.hostName }}</b></view>
        <view class="reading"><text>打印队列</text><b>{{ target.queueName }}</b></view>
        <view class="reading"><text>连接状态</text><b>{{ target.online ? "在线" : "离线" }}</b></view>
        <view v-if="target.protocol === 'GPRINTER_TSPL' || target.monitorTspl" class="reading">
          <text>{{ target.monitorTspl ? '佳博监测' : '佳博直连' }}</text><b>{{ gpHardwareText(target.online ? target.hardwareState : "UNKNOWN") }}</b>
        </view>
        <view v-if="target.pendingCount != null" class="reading"><text>等待打印</text><b>{{ target.pendingCount }} 项</b></view>
        <view v-if="session.preference(kind, 'IN')?.defaultPrintConfigId === target.id" class="notice success">本账号默认打印机</view>
      </view>
      <view class="panel">
        <view v-if="!targets.length" class="notice amber">暂无可用打印机，请联系管理员在 Web 后台配置。</view>
        <view class="button-row"
          ><button class="secondary" :disabled="loading" @click="refresh">
            刷新后台状态</button
          ><button class="primary" @click="go('print')">
            查看打印中心
          </button></view
        >
      </view>
    </AsyncState>
  </AppShell>
</template>
<style scoped lang="scss">
@import "../../styles/report.scss";
.reading b, .form-heading {
  min-width: 0;
  overflow-wrap: anywhere;
}
.row {
  gap: 10px;
  flex-wrap: wrap;
}
.form-heading {
  margin: 0;
}
.notice {
  margin-top: 18px;
}
</style>
