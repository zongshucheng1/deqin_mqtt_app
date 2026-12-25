<script setup lang="ts">
import { computed, onUnmounted, ref } from "vue";
import { confirm, errorText, toast } from "../composables/page";
import type { Member, ActiveDuty } from "../domain/types";
import { postName } from "../domain/production";
import { api } from "../services/api";
import { useSession } from "../stores/session";

const props = defineProps<{ member: Member }>();
const session = useSession(), scope = session.currentScope(), userId = props.member.userId;
const loaded = ref(false), busy = ref(false), error = ref("");
const dryerId = ref(""), shift = ref<ActiveDuty>();
const dryerLabel = computed(() => {
  const dryer = session.production?.targetDevices.find(d => d.warehouseType === "DRYING" && d.id === dryerId.value);
  return dryer ? [dryer.name, dryer.code].filter(Boolean).join(" · ") : "烘干机 ID " + dryerId.value;
});
let disposed = false;
onUnmounted(() => { disposed = true; });
function allowed() {
  return !disposed && !!scope && scope === session.currentScope() && userId === props.member.userId &&
    session.context?.capabilities.factoryManage && !props.member.protectedSuperAdmin && userId !== session.context.userId;
}
async function readBinding() {
  const prefs = await api.memberPreferences(userId);
  if (!allowed()) return;
  const target = prefs.find(p => p.warehouseType === "PEELING" && p.direction === "OUT")?.targetDryerId;
  const duties = target ? await api.onDuty() : [];
  if (!allowed()) return;
  dryerId.value = target || "";
  shift.value = duties.find(d => d.kind === "ACCOUNT" && d.userId === userId &&
    d.warehouseType === "PEELING" && d.direction === "OUT");
  loaded.value = true;
}
async function check(release = false) {
  if (busy.value || !allowed()) return;
  busy.value = true;
  error.value = "";
  try {
    if (!release) return await readBinding();
    const id = dryerId.value, account = props.member.username;
    if (!loaded.value || !id || shift.value) return;
    if (!await confirm("代为解绑烘干机", "确认解除账号 " + account + " 与「" + dryerLabel.value +
      "」的绑定？该账号下次在旋切出库岗接班前需重新绑定。")) return;
    if (!allowed()) return;
    // 确认期间其他手机可能已经接班、改绑或解绑。
    await readBinding();
    if (!allowed()) return;
    if (id !== dryerId.value) {
      error.value = "绑定信息已变化，请重新核对。";
      return;
    }
    if (shift.value) return;
    await api.releaseMemberDryer(userId, id);
    if (!allowed()) return;
    dryerId.value = "";
    toast("已解除烘干机绑定");
  } catch (e) {
    loaded.value = false;
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <view>
    <button class="link" :disabled="busy" @click="check()">
      {{ loaded ? "刷新烘干机绑定" : "查看烘干机绑定" }}
    </button>
    <view v-if="error" class="error-box">{{ error }}</view>
    <template v-if="loaded">
      <view v-if="!dryerId" class="subtext">旋切出库岗未绑定烘干机</view>
      <view v-else class="field">
        <view class="record-meta">{{ member.username }} · 旋切出库岗</view>
        <view class="form-heading">{{ dryerLabel }}</view>
        <view v-if="shift" class="notice amber">
          {{ shift.workerName }} 正在{{ postName(shift.warehouseType, shift.direction) }}当班，请先下班。
        </view>
        <button class="secondary" :disabled="busy || !!shift" @click="check(true)">代为解绑烘干机</button>
      </view>
    </template>
  </view>
</template>
