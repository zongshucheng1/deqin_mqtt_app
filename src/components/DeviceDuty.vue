<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from "vue";
import { timeText } from "../domain/format";
import { productionDecision, workerOptions, type Duty } from "../domain/production";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import { confirm, errorText } from "../composables/page";
import type { Warehouse, StationDuty } from "../domain/types";

const props = defineProps<{
  warehouse: Warehouse;
  fixedDeviceId: string;
  account?: StationDuty;
  disabled?: boolean;
  live?: boolean;
  entry?: boolean;
  businessAtMs?: number;
}>();
const session = useSession();
const device = computed(() => session.production?.devices.find(d => d.id === props.fixedDeviceId)?.name || props.fixedDeviceId);
const admin = computed(() => !props.entry && session.context?.capabilities.factoryManage);
const workers = computed(() => workerOptions(session.production?.workers));
const duty = ref<Duty | null>(null), chosen = ref("");
const reading = ref(false), ready = ref(false), busy = ref(false), error = ref("");
const history = computed(() => props.businessAtMs != null);
const mine = computed(() => props.account?.workerId && props.account.workerId === duty.value?.workerId);
const who = computed(() => [duty.value?.workerName, duty.value?.workerNo].filter(Boolean).join(" · "));
const operator = computed(() => [props.account?.workerName, props.account?.workerNo].filter(Boolean).join(" · "));
const scope = computed(() => JSON.stringify([session.currentScope(), props.warehouse, props.fixedDeviceId, props.businessAtMs, props.live]));
let revision = 0;
let poll: ReturnType<typeof setInterval> | undefined;
let opening: Promise<boolean> | undefined;
async function refresh(silent = false) {
  const token = ++revision, key = scope.value;
  if (!silent) reading.value = true;
  error.value = "";
  try {
    const value = await api.duty(props.fixedDeviceId, props.businessAtMs);
    if (token !== revision || scope.value !== key) return false;
    if (value !== null && (!value?.dutyId || !value.workerId || !value.workerName))
      throw new Error("设备班次不完整，请重新读取");
    duty.value = value;
    ready.value = true;
    return true;
  } catch (e) {
    if (token === revision && scope.value === key) {
      error.value = errorText(e);
      ready.value = false;
    }
    return false;
  } finally {
    if (token === revision) reading.value = false;
  }
}
watch(scope, () => {
  clearInterval(poll);
  revision++;
  reading.value = ready.value = false;
  duty.value = null;
  chosen.value = error.value = "";
  if (!props.fixedDeviceId || props.live === false || !session.currentScope()) return;
  opening = refresh();
  if (!history.value) poll = setInterval(() => {
    if (!props.disabled && !reading.value && !busy.value) void refresh(true);
  }, 15000);
}, { immediate:true });
onUnmounted(() => { revision++; clearInterval(poll); });
async function change(ending: boolean) {
  if (busy.value || reading.value || !ready.value || props.disabled || history.value) return;
  const expected = duty.value?.dutyId || null;
  const worker = ending ? null : admin.value ? chosen.value : props.account?.workerId;
  if (!ending && !worker || ending && !expected || !admin.value && !props.account?.dutyId) return;
  const target = admin.value ? workers.value.find(w => w.id === worker)?.displayName : operator.value;
  const key = scope.value, accountId = props.account?.dutyId;
  const title = ending ? "确认设备下班" : expected ? "确认设备交班" : "确认设备接班";
  const message = ending ? "结束" + device.value + "当前班次（" + who.value + "）？仓库岗位班次不受影响。"
    : device.value + (expected ? "将由 " + who.value + " 交给 " : "将由 ") + target + " 当班。设备屏和手机共用该班次。";
  busy.value = true;
  try {
    if (!await confirm(title, message) || key !== scope.value || accountId !== props.account?.dutyId) return;
    await api.changeDuty(props.fixedDeviceId, expected, worker || null, admin.value ? undefined : accountId || undefined);
    if (key === scope.value) { chosen.value = ""; await refresh(); }
  } catch (e) {
    if (key === scope.value && await refresh()) error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
async function offerTakeover() {
  const key = scope.value;
  if (!props.entry || history.value || !opening || !await opening) return;
  if (scope.value === key && props.live !== false && !duty.value && props.account?.dutyId) await change(false);
}
async function verify(accountDutyId: string) {
  const key = scope.value, expected = duty.value?.dutyId || null;
  if (!ready.value || busy.value || reading.value || !props.account?.workerId || props.account.dutyId !== accountDutyId)
    throw new Error("请先核对入库岗位和设备班次");
  if (!await refresh()) throw new Error("无法核对设备班次，请重新读取后再提交");
  if (expected !== (duty.value?.dutyId || null)) throw new Error("设备班次已变化，请重新核对生产人");
  if (key !== scope.value || props.account?.dutyId !== accountDutyId) throw new Error("岗位班次已变化，请重新核对");
  const decision = productionDecision(duty.value, props.account.workerId, history.value);
  if (decision === "START") throw new Error("请先确认接班，再办理入库");
  const proxy = decision === "PROXY";
  if (history.value || proxy) {
    const title = !expected ? "确认待核验入库" : proxy ? "确认代录" : "确认历史班次";
    const when = history.value ? timeText(props.businessAtMs, session.factory?.timezone) + " " : "";
    const message = when + device.value + (expected ? "，生产人 " + who.value + "，操作人 " + operator.value + "。确认入库？"
      : " 未查到当时的设备班次。确认先入库，生产人待管理员核验补录？");
    if (!await confirm(title, message)) return;
  }
  if (key !== scope.value || props.account?.dutyId !== accountDutyId) throw new Error("班次或设备已变化，请重新核对");
  return { expectedDeviceDutyId: expected, proxyConfirmed: proxy || history.value };
}
const canSubmit = computed(() => ready.value && !reading.value && !busy.value && (!!duty.value || history.value));
defineExpose({ verify, refresh, canSubmit, offerTakeover });
</script>
<template>
  <view :class="entry ? 'field' : 'panel'">
    <view class="form-heading">{{ history ? "历史设备班次" : "设备班次" }} · {{ device }}</view>
    <view v-if="reading" class="subtext">正在核对设备班次…</view>
    <template v-else-if="ready">
      <view class="detail-row">{{ history ? "当时生产人" : "当前当班" }}　{{ who || "无人值班" }}</view>
      <view v-if="duty" class="subtext">接班时间　{{ timeText(duty.startedAtMs, session.factory?.timezone) }}</view>
      <view v-if="entry && operator" class="detail-row">操作人　{{ operator }}</view>
      <view v-if="!duty && history" class="notice amber">所选时间没有设备班次。确认后可先入库，生产人由管理员核验补录。</view>
      <view v-else-if="entry && duty && operator && !mine" class="notice amber">本单需确认代录，产量归 {{ who }}。代录不改变设备班次。</view>
      <template v-if="!history">
        <view v-if="admin">
          <picker :range="workers" range-key="displayName" :disabled="disabled || busy || !workers.length" @change="chosen = workers[Number($event.detail.value)]?.id || ''">
            <view class="input-box">{{ workers.find(w => w.id === chosen)?.displayName || "选择接班工人" }}</view>
          </picker>
          <button class="secondary" :disabled="disabled || busy || !chosen || chosen === duty?.workerId" @click="change(false)">接班</button>
        </view>
        <template v-else-if="!mine">
          <view v-if="!duty" class="subtext">设备无人值班，请先确认本人接班。取消后保留所选设备。</view>
          <button class="secondary" :disabled="disabled || busy || !account?.dutyId" @click="change(false)">{{ duty ? "正式交接给本人" : "本人接班" }}</button>
        </template>
        <button v-if="duty && (admin || mine)" class="secondary" :disabled="disabled || busy" @click="change(true)">只结束设备班次</button>
      </template>
    </template>
    <view v-if="error" class="error-text">{{ error }}</view>
    <button class="link" :disabled="disabled || busy || reading" @click="refresh()">刷新设备班次</button>
  </view>
</template>
