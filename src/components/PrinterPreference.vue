<script setup lang="ts">
import { computed, ref, watch, onScopeDispose } from "vue";
import { useSession } from "../stores/session";
import type { PrintTarget, Warehouse } from "../domain/types";
import { isBoard, warehouse } from "../domain/warehouse";
import { targetLabel, targetsFor } from "../domain/print-target";
import { api } from "../services/api";
import { errorText, toast } from "../composables/page";
import AppArrow from "./AppArrow.vue";
import HelpButton from "./HelpButton.vue";
import ProfileServiceContent from "./ProfileServiceContent.vue";

const props = defineProps<{ kind: Warehouse; profile?: boolean; disabled?: boolean; production?: boolean; deviceId?: string }>();
const emit = defineEmits<{ (event: "saving", value: boolean): void }>();
const session = useSession();
const pref = computed(() => session.preference(props.kind, "IN"));
const targets = ref<PrintTarget[]>([]);
const loadedScope = ref("");
const saving = ref(false), loading = ref(false), error = ref("");
const currentId = computed(() => props.production
  ? session.production?.devices.find(d => d.id === props.deviceId && d.warehouseType === props.kind)?.defaultPrintConfigId
  : pref.value?.defaultPrintConfigId);
const options = computed(() => loadedScope.value && loadedScope.value === session.currentScope()
  ? targets.value.filter(t => t.available && t.warehouseType === props.kind).map(t => ({ ...t, label: targetLabel(t) }))
  : []);
const selected = computed(() => options.value.findIndex(t => t.id === currentId.value));
const title = computed(() => props.production ? "设备默认打印机"
  : (props.profile ? warehouse(props.kind).short : "") + (isBoard(props.kind) ? "外购入库打印机" : "入库默认打印机"));
const description = computed(() => {
  if (saving.value) return "正在保存…";
  if (loading.value) return "正在读取打印机…";
  if (props.production && !props.deviceId) return "请先选择生产设备";
  if (error.value) return error.value + "，点击重试";
  if (selected.value >= 0) return options.value[selected.value].label;
  if (props.production) return "设备尚未配置可用打印机，请联系管理员";
  if (!options.value.length) return "暂无可用打印机，请联系管理员启用";
  return currentId.value ? "原打印机不可用，请重新选择" : "请选择本账号的默认打印机";
});
let version = 0;
onScopeDispose(() => {
  version++;
  if (saving.value) emit("saving", false);
});
async function load() {
  const ticket = ++version, scope = session.currentScope(), kind = props.kind;
  error.value = "";
  loadedScope.value = "";
  targets.value = [];
  if (!scope || !session.inboundTypes.includes(kind)) {
    loading.value = false;
    return;
  }
  loading.value = true;
  try {
    const rows = targetsFor(await api.printTargets(kind), kind);
    if (ticket === version && scope === session.currentScope()) {
      loadedScope.value = scope;
      targets.value = rows;
    }
  } catch (e) {
    if (ticket === version) error.value = errorText(e);
  } finally {
    if (ticket === version) loading.value = false;
  }
}
watch([() => props.kind, () => session.currentScope()], load, { immediate: true });
async function choose(index: number) {
  const target = options.value[index], scope = session.currentScope(), ticket = version;
  if (!target || !scope || loadedScope.value !== scope || !pref.value || !session.inboundTypes.includes(props.kind) ||
      props.production || props.disabled || saving.value || loading.value || selected.value === index) return;
  saving.value = true;
  emit("saving", true);
  try {
    const result = await api.saveWorkPreference({ direction: "IN", warehouseType: props.kind, defaultPrintConfigId: target.id });
    if (ticket !== version || scope !== session.currentScope()) return;
    if (!pref.value || result?.direction !== "IN" || result.warehouseType !== props.kind || result.defaultPrintConfigId !== target.id)
      throw new Error("请刷新后核对打印机设置");
    pref.value.defaultPrintConfigId = result.defaultPrintConfigId;
    toast("已保存默认打印机");
  } catch (e) {
    if (ticket === version && scope === session.currentScope()) error.value = errorText(e);
  } finally {
    saving.value = false;
    emit("saving", false);
  }
}
</script>
<template>
  <view :class="{ field: !profile }" @click="!disabled && error && !saving && load()">
    <view v-if="!profile" class="field-label help-heading">
      <text>{{ title }}</text>
      <HelpButton
        :title="title + '说明'"
        :content="production ? '按设备设置打印，由管理员在后台维护。' : '选择后保存为本账号在该库别的默认打印机。'"
      />
    </view>
    <picker :range="options" range-key="label" :value="Math.max(0, selected)" :aria-label="title"
      :disabled="disabled || production || loading || saving || !!error || !options.length"
      @change="choose(Number($event.detail.value))">
      <ProfileServiceContent v-if="profile" icon="print" :title="title" :description="description" />
      <view v-else class="input-box picker-value"><text class="printer-name">{{ description }}</text><AppArrow v-if="!production" /></view>
    </picker>
  </view>
</template>
<style scoped>
.printer-name { overflow-wrap: anywhere; }
</style>
