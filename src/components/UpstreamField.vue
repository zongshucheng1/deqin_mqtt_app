<script setup lang="ts">
import { computed, ref } from "vue";
import FormField from "./FormField.vue";
import type { Warehouse } from "../domain/types";
import { api } from "../services/api";
import { useUpstreamScan, type UpstreamScanner } from "../composables/upstream-scan";
import { useSession } from "../stores/session";
const props = defineProps<{ warehouse: Warehouse; deviceId?: string; modelValue?: string; error?: string; scanner?: UpstreamScanner }>();
const emit = defineEmits<{ (e: "update:modelValue", value: string): void }>();
const session = useSession(), hint = ref("");
const local = useUpstreamScan(
  () => session.ready ? { scope: session.currentScope(), warehouse: props.warehouse, deviceId: props.deviceId || "", draft: props } : undefined,
  api.resolveUpstream, value => emit("update:modelValue", value),
);
const scanner = computed(() => props.scanner || local);
const busy = computed(() => scanner.value.busy.value);
const scanError = computed(() => hint.value || scanner.value.error.value);
function scan() {
  if (!props.deviceId || busy.value) return;
  // #ifdef H5
  hint.value = "请在 Android APP 扫码，或输入标签上的业务单号。";
  // #endif
  // #ifndef H5
  const attempt = scanner.value.begin();
  if (!attempt) return;
  uni.scanCode({
    onlyFromCamera: true, scanType: ["qrCode"],
    success: ({result}) => attempt.decoded(result),
    fail: e => attempt.fail(e.errMsg?.includes("cancel") ? "" : "扫码失败，请手工输入业务单号"),
  });
  // #endif
}
</script>
<template>
  <view>
    <FormField :model-value="modelValue || ''" @update:model-value="emit('update:modelValue', $event)"
      :field="{key:'upstreamRecordNo', label: warehouse === 'PEELING' ? '来源原木单号' : '来源旋切单号', max:64, placeholder:'暂不明确可留空，后续补录'}" :error="error" />
    <button class="link" :disabled="!deviceId || busy" @click="scan">扫描上游批次标签</button>
    <view v-if="scanError" class="error-text">{{ scanError }}</view>
  </view>
</template>
