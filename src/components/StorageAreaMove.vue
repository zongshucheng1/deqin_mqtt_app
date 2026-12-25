<script setup lang="ts">
import { computed, ref } from "vue";
import AccountDuty from "./AccountDuty.vue";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import type { AreaChange, StorageArea, RecordItem } from "../domain/types";
import { confirm, errorText, toast } from "../composables/page";
import { timeText } from "../domain/format";

const props = defineProps<{ record: RecordItem; live?: boolean; draftPending?: boolean }>();
const emit = defineEmits<{ saved: [] }>();
const session = useSession(), scope = session.currentScope();
const canMove = computed(() => props.record.stockStatus === "IN_STOCK" && !props.record.voidFlag &&
  !session.statisticsOnly && session.locations.some(w => w.id === props.record.warehouseId &&
  w.warehouseType === props.record.warehouseType && Number(w.enabled) === 1 && w.actions?.includes("IN")));
const open = ref(false), busy = ref(false), error = ref("");
const selected = ref<StorageArea>(), options = ref<StorageArea[]>([]), history = ref<AreaChange[]>([]);
const expectedDutyId = ref(""), shift = ref<InstanceType<typeof AccountDuty>>();
async function toggle() {
  if (open.value) { open.value = false; return; }
  const row = props.record;
  if (busy.value || !row.warehouseId || scope !== session.currentScope()) return;
  busy.value = true;
  error.value = "";
  selected.value = undefined;
  try {
    const [changes, areas] = await Promise.all([
      api.areaChanges(row.id),
      canMove.value ? api.storageAreas(row.warehouseId) : [],
    ]);
    if (scope !== session.currentScope() || row !== props.record) return;
    history.value = changes;
    options.value = areas.filter(a => Number(a.enabled) && a.warehouseId === row.warehouseId && a.id !== row.detail.storageAreaId);
    open.value = true;
  } catch (e) {
    error.value = errorText(e);
  } finally { busy.value = false; }
}
async function move() {
  const duty = expectedDutyId.value, to = selected.value, row = props.record;
  if (busy.value || props.draftPending || !canMove.value || !duty || !to) return;
  busy.value = true;
  error.value = "";
  try {
    if (!await confirm("确认整批换区", "将批次 " + row.recordNo + " 从" + (row.detail.storageArea || "未分区") +
      "调整至" + to.areaName + "，本仓库存数量保持不变。")) return;
    if (props.draftPending || !canMove.value || !open.value || scope !== session.currentScope() || duty !== expectedDutyId.value ||
      row !== props.record || to !== selected.value) return;
    await api.changeArea(row, to.id, duty);
    open.value = false;
    toast("已更新本批存放区域");
    emit("saved");
  } catch (e) {
    error.value = errorText(e);
    void shift.value?.refresh();
  } finally { busy.value = false; }
}
</script>
<template>
  <view class="panel">
    <button class="secondary" :disabled="busy" @click="toggle">
      {{ open ? "收起换区记录" : canMove ? "整批换区及记录" : "查看换区记录" }}
    </button>
    <view v-if="error" class="error-box">{{ error }}</view>
    <template v-if="open">
      <template v-if="canMove">
        <AccountDuty ref="shift" v-model="expectedDutyId" :warehouse="record.warehouseType" direction="IN" :live="live" :disabled="busy" />
        <picker :range="options" range-key="areaName" :disabled="busy || !options.length" aria-label="目标存放区域"
          @change="selected = options[Number($event.detail.value)]">
          <view class="input-box">{{ selected?.areaName || (options.length ? "选择本仓目标区域" : "本仓暂无其他可用区域") }}</view>
        </picker>
        <view v-if="draftPending" class="subtext">请先完成当前批次的编辑再换区。</view>
        <button class="primary" :disabled="busy || draftPending || !selected || !expectedDutyId" @click="move">确认整批换区</button>
      </template>
      <view v-for="item in history" :key="item.id" class="detail-row">
        <view>{{ item.fromAreaName || "未分区" }} → {{ item.toAreaName }}
          <view class="subtext">{{ item.workerName }} · {{ timeText(item.changedAtMs, session.factory?.timezone) }}</view>
        </view>
      </view>
      <view v-if="!history.length" class="subtext">暂无换区记录</view>
    </template>
  </view>
</template>
