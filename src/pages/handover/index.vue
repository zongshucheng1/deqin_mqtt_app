<script setup lang="ts">
import { onBackPress, onLoad } from "@dcloudio/uni-app";
import { usePageHelp } from "../../composables/page-help";
import DeviceDuty from "../../components/DeviceDuty.vue";
import ActiveDuties from "../../components/ActiveDuties.vue";
import {
  requiresDevice,
  isWarehouse,
  warehouse,
} from "../../domain/warehouse";
import { usePageVisible } from "../../composables/page-visible";
import { handoverDirections, occupiedPost, postName } from "../../domain/production";
import type { Warehouse } from "../../domain/types";
import { computed, ref } from "vue";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import HelpButton from "../../components/HelpButton.vue";
import { timeText } from "../../domain/format";
import { api } from "../../services/api";
import { ApiError } from "../../services/http";
import { useSession } from "../../stores/session";
import { usePage, confirm, errorText, toast } from "../../composables/page";
import type { Direction, StationDuty } from "../../domain/types";
onBackPress(usePageHelp());
const session = useSession(),
  kind = ref<Warehouse>(),
  direction = ref<Direction>("IN"),
  worker = ref(""),
  keyword = ref(""),
  note = ref(""),
  duty = ref<StationDuty>(),
  busy = ref(false),
  message = ref("");
const shiftDevice = ref("");
const live = usePageVisible();
onLoad((q) => {
  if (isWarehouse(q?.warehouse)) kind.value = q!.warehouse;
  if (q?.direction === "OUT") direction.value = "OUT";
});
const options = computed(() => session.preferences.filter(p =>
  session.locations.some(w => w.warehouseType === p.warehouseType && handoverDirections(w, null).includes(p.direction)),
).map(p => ({ ...p, name: postName(p.warehouseType, p.direction) })));
const selected = computed(() => options.value.find(p => p.warehouseType === kind.value && p.direction === direction.value));
const devices = computed(() =>
  kind.value && requiresDevice(kind.value)
    ? session.production?.devices.filter(d => d.warehouseType === kind.value) || []
    : [],
);
const other = computed(() => duty.value && kind.value && occupiedPost(duty.value, kind.value, direction.value));
const dryer = computed(() => session.production?.targetDevices.find(d =>
  d.warehouseType === "DRYING" && d.id === session.preference("PEELING", "OUT")?.targetDryerId));
const needsDryer = computed(() => kind.value === "PEELING" && direction.value === "OUT");
const dryerOptions = computed(() => session.production?.targetDevices.filter(d => d.warehouseType === "DRYING") || []);
async function bindDryer(index: number) {
  const target = dryerOptions.value[index];
  if (busy.value || duty.value?.dutyId || !needsDryer.value || !target) return;
  busy.value = true;
  try {
    await api.saveWorkPreference({ warehouseType: "PEELING", direction: "OUT", targetDryerId: target.id });
    await refresh();
  } catch (e) {
    message.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
function choose(type: Warehouse, dir: Direction) {
  kind.value = type;
  direction.value = dir;
  void refresh();
}
const candidates = computed(() =>
  (duty.value?.candidates || []).filter(
    (w) =>
      w.workerId !== duty.value?.workerId &&
      (!keyword.value.trim() ||
        (w.workerName + " " + w.workerNo)
          .toLowerCase()
          .includes(keyword.value.trim().toLowerCase())),
  ).map((w) => ({ ...w, displayName: w.workerName + " · " + w.workerNo })),
);
const selectedWorker = computed(() =>
  candidates.value.find((w) => w.workerId === worker.value),
);
const { loading, error, refresh } = usePage(async () => {
  const post = session.workstation;
  if (!selected.value) {
    const current = await api.stationDuty();
    const option = (!current.multiPostAllowed && options.value.find(p => p.warehouseType === current.warehouseType && p.direction === current.direction)) ||
      options.value.find(p => p.warehouseType === post?.warehouse && p.direction === post?.direction) ||
      options.value[0];
    if (!option) throw new Error("当前账号没有交接班权限");
    kind.value = option.warehouseType;
    direction.value = option.direction;
  }
  if (!devices.value.some(d => d.id === shiftDevice.value))
    shiftDevice.value = devices.value.find(d => d.id === selected.value?.defaultDeviceId)?.id || devices.value[0]?.id || "";
  worker.value = "";
  keyword.value = "";
  note.value = "";
  message.value = "";
  duty.value = await api.stationDuty(kind.value, direction.value);
});
async function submit(ending: boolean) {
  const shift = duty.value, station = selected.value;
  if (busy.value || loading.value || !station || !shift || shift.canHandover === false || other.value ||
      (!ending && needsDryer.value && !dryer.value)) return;
  const target = ending ? null : selectedWorker.value;
  if (ending ? !shift.dutyId : !target) return;
  const scope = session.currentScope(), dir = direction.value;
  const title = ending ? "确认下班" : shift.dutyId ? "确认交接班" : "确认接班";
  const who = [shift.workerName, shift.workerNo].filter(Boolean).join(" · ");
  const content = ending
    ? `结束${station.name}${who ? "（" + who + "）" : ""}的当前班次？下班后此岗位无人当班，账号保持登录。` +
      (dir === "IN" && devices.value.length ? "设备班次不受影响。" : "")
    : station.name + " · " + target!.displayName;
  busy.value = true;
  try {
    if (!(await confirm(title, content))) return;
    if (!live.value || scope !== session.currentScope() || station.warehouseType !== kind.value ||
        dir !== direction.value || loading.value || shift !== duty.value) return;
    message.value = "";
    await api.handoverStation(
      station.warehouseType,
      dir,
      shift.dutyId || null,
      target?.workerId ?? null,
      note.value.trim(),
    );
    if (!live.value || scope !== session.currentScope()) return;
    if (!ending && !session.manager) {
      const post = session.workstations.find(p => p.warehouse === station.warehouseType && p.direction === dir);
      if (post) session.startWork(post);
    }
    toast(ending ? "岗位已下班" : shift.dutyId ? "已完成交接" : "已接班");
    await refresh();
  } catch (e) {
    if (!live.value || scope !== session.currentScope()) return;
    if (e instanceof ApiError && String(e.code) === "409") await refresh();
    message.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <AppShell
    title="交接班"
    :subtitle="
      (selected ? warehouse(selected.warehouseType).name + ' · ' : '') +
      (session.factory?.factoryName || '')
    "
    back
    :nav="false"
    ><ActiveDuties v-if="session.context?.capabilities.factoryManage && !loading" @ended="refresh" />
    <view class="panel"
      ><view class="form-heading help-heading">
        <text>本次交接岗位</text>
        <HelpButton
          v-if="duty && !loading && !error"
          title="岗位交接说明"
          :content="[
            duty.multiPostAllowed
              ? '本账号可在多个岗位同时当班。每个岗位需选择不同的工人，交接或下班只影响所选岗位。'
              : '本厂同一账号、同一工人均只能在一个人工岗位当班。更换仓库或机器不影响班次。',
            '退出登录不会下班。',
          ]"
        />
      </view>
      <text class="field-label">账号岗位</text>
      <picker :disabled="busy || loading" :range="options" range-key="name"
        :value="Math.max(0, options.findIndex(p => p.name === selected?.name))"
        @change="choose(options[Number($event.detail.value)].warehouseType, options[Number($event.detail.value)].direction)">
        <view class="input-box">{{ selected?.name || "选择岗位" }}</view>
      </picker>
    </view
    ><AsyncState :loading="loading" :error="error" @retry="refresh"
      ><view v-if="other" class="panel">
        {{ duty?.workerName }} 正在{{ other.label }}当班，请先下班。
        <button class="link" @click="choose(other.warehouse, other.direction)">前往原岗位</button>
      </view>
      <view v-else-if="duty" class="panel"
        ><view class="form-heading shift-heading">
          <text>岗位班次</text>
          <button
            v-if="duty.dutyId && duty.canHandover !== false"
            class="secondary end-shift"
            :disabled="busy"
            @click="submit(true)"
          >只结束当前班次</button>
        </view>
        <view class="detail-row"
          >当前当班　{{
            [duty.workerName, duty.workerNo].filter(Boolean).join(" · ") ||
            "无人当班"
          }}</view
        >
        <view v-if="duty.startedAtMs" class="subtext"
          >{{
            timeText(duty.startedAtMs, session.factory?.timezone)
          }}
          接班</view
        >
        <view v-if="duty.fromWorkerName" class="detail-row"
          >上次交班人　{{
            [duty.fromWorkerName, duty.fromWorkerNo].filter(Boolean).join(" · ")
          }}</view
        >
        <view v-if="duty.note" class="detail-row"
          >交接事项　{{ duty.note }}</view
        >
        <view v-if="needsDryer" class="field">
          <text class="field-label">本账号绑定烘干机</text>
          <picker :range="dryerOptions" range-key="name" :disabled="busy || !!duty.dutyId || !dryerOptions.length"
            @change="bindDryer(Number($event.detail.value))">
            <view class="input-box">{{ dryer?.name || "请先绑定烘干机" }}</view>
          </picker>
          <view class="subtext">{{ duty.dutyId ? '下班后才能更换或解绑。' : '选择即绑定，可在「我的」中解绑。' }}</view>
        </view>
        <view v-if="message" class="error-box" role="alert">{{ message }}</view>
        <view v-if="duty.canHandover === false" class="subtext"
          >当前账号无法在此岗位交接班</view
        >
        <template v-else
          ><view class="form-heading" style="margin-top: 16px">交接登记</view>
          <input
            v-model="keyword"
            :disabled="busy"
            class="input-box worker-filter"
            maxlength="100"
            placeholder="按姓名或工号查找接班人"
            @input="worker = ''"
          />
          <picker
            aria-label="接班工人"
            :range="candidates"
            range-key="displayName"
            :disabled="busy || !candidates.length"
            :value="Math.max(0, candidates.findIndex((w) => w.workerId === worker))"
            @change="
              worker = candidates[Number($event.detail.value)]?.workerId || ''
            "
          >
            <view class="input-box">{{
              selectedWorker?.displayName ||
              (candidates.length ? "选择接班人" : keyword.trim() ? "未找到匹配的工人" : "本厂暂无其他可接班工人")
            }}</view></picker
          >
          <textarea
            v-model="note"
            :disabled="busy"
            class="input-box shift-note"
            maxlength="500"
            placeholder="交接或下班事项（选填）"
          />
          <button class="primary" :disabled="busy || !selectedWorker || (needsDryer && !dryer)" @click="submit(false)">
            {{ duty.dutyId ? "确认交接" : "确认接班" }}
          </button>
        </template> </view
      ><template v-if="direction === 'IN' && selected && devices.length"
        ><view class="panel"
          ><view class="form-heading help-heading">
            <text>管理设备班次</text>
            <HelpButton
              title="设备班次说明"
              content="设备屏与手机共用生产班次。切换设备、岗位下班均不结束设备班次。"
            />
          </view>
          <picker
            :range="devices"
            range-key="name"
            @change="
              shiftDevice = devices[Number($event.detail.value)]?.id || ''
            "
            ><view class="input-box">{{
              devices.find((d) => d.id === shiftDevice)?.name || "选择设备"
            }}</view></picker
          ></view
        ><DeviceDuty
          v-if="shiftDevice"
          :warehouse="selected.warehouseType"
          :fixed-device-id="shiftDevice"
          :disabled="busy || loading"
          :account="other ? undefined : duty"
          :live="live" /></template></AsyncState
    >
  </AppShell>
</template>

<style scoped>
.shift-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.end-shift {
  flex: none;
  min-height: 44px;
  padding: 8px 12px;
}
.worker-filter {
  margin-bottom: 10px;
}
.shift-note {
  height: 72px;
  margin: 10px 0;
}
</style>
