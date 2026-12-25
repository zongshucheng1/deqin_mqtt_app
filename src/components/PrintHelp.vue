<script setup lang="ts">
import type { PrintJob } from "../domain/types";
import { isWindowsQueueAccepted, printSubmissionText, queueSubmissionNote } from "../domain/print-display";
import HelpButton from "./HelpButton.vue";

defineProps<{ job: PrintJob }>();
</script>

<template>
  <HelpButton title="工厂标签打印说明">
    <view class="help-printer">
      <text>打印机</text>
      <text>{{ job.printerName || (job.printerId ? "打印机 " + job.printerId : "等待分配打印机") }}</text>
    </view>
    <template v-if="isWindowsQueueAccepted(job) && !job.monitorTspl">
      <view>{{ queueSubmissionNote.summary }}</view>
      <view class="print-caution"><text>{{ queueSubmissionNote.caution }}</text>{{ queueSubmissionNote.action }}</view>
    </template>
    <view v-else>{{ printSubmissionText(job) }}</view>
  </HelpButton>
</template>

<style scoped>
.help-printer {
  display: flex;
  gap: 10px;
  padding-bottom: 12px;
  margin-bottom: 12px;
  border-bottom: 1px solid #20516a;
  font-size: 13px;
  color: #e4f6ff;
}
.help-printer text:first-child {
  flex-shrink: 0;
  color: #9fc0d4;
}
.print-caution {
  margin-top: 12px;
}
.print-caution text {
  font-weight: 600;
  color: #f0fbff;
}
</style>
