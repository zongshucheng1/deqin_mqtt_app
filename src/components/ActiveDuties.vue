<script setup lang="ts">
import { ref } from "vue";
import { postName } from "../domain/production";
import { timeText } from "../domain/format";
import type { ActiveDuty } from "../domain/types";
import { useSession } from "../stores/session";
import { api } from "../services/api";
import { confirm, errorText, toast } from "../composables/page";

const emit = defineEmits<{ ended: [] }>();
const session = useSession(), scope = session.currentScope();
const items = ref<ActiveDuty[]>(), selected = ref<ActiveDuty>();
const reason = ref(""), busy = ref(false), error = ref("");
function title(row: ActiveDuty) {
  return row.kind === "DEVICE" ? "设备 · " + (row.deviceName || row.deviceId) :
    postName(row.warehouseType, row.direction) + " · " + (row.userName || row.userId);
}
async function load() {
  if (busy.value || scope !== session.currentScope()) return;
  busy.value = true;
  error.value = "";
  selected.value = undefined;
  try {
    items.value = await api.onDuty();
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function end() {
  const row = selected.value, note = reason.value.trim();
  if (busy.value || !row || !note) return;
  busy.value = true;
  error.value = "";
  try {
    if (!await confirm("强制结束班次", "确认结束" + title(row) + "的 " + row.workerName + " 当前班次？原因将记入交接记录。")) return;
    if (scope !== session.currentScope() || !session.context?.capabilities.factoryManage) return;
    await api.forceEnd(row, note);
    toast("已结束班次");
    emit("ended");
  } catch (e) {
    error.value = errorText(e);
  } finally { busy.value = false; }
}
</script>
<template>
  <view class="panel">
    <view class="row">
      <text class="form-heading">本厂在岗人员</text>
      <button class="link" :disabled="busy" @click="load">{{ items ? "刷新名单" : "查看名单" }}</button>
    </view>
    <view v-if="error" class="error-box">{{ error }}</view>
    <view v-if="items && !items.length" class="subtext">当前无人当班</view>
    <view v-for="row in items" :key="row.kind + row.dutyId" class="field">
      <view class="row">
        <text>{{ row.workerName }} · {{ row.workerNo }}</text>
        <button class="link" :disabled="busy" @click="selected = row; reason = ''">强制下班</button>
      </view>
      <view class="subtext">{{ title(row) }} · {{ timeText(row.startedAtMs, session.factory?.timezone) }}</view>
      <template v-if="row === selected">
        <input class="input-box" maxlength="500" v-model="reason" :disabled="busy" placeholder="填写强制下班的原因" />
        <view class="button-row">
          <button class="secondary" :disabled="busy" @click="selected = undefined">取消</button>
          <button class="primary" :disabled="busy || !reason.trim()" @click="end">确认结束</button>
        </view>
      </template>
    </view>
  </view>
</template>
