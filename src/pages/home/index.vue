<script setup lang="ts">
import { computed, ref } from "vue";
import AppIcon from "../../components/AppIcon.vue";
import AppArrow from "../../components/AppArrow.vue";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import HomeAction from "../../components/HomeAction.vue";
import AccountDuty from "../../components/AccountDuty.vue";
import { usePageVisible } from "../../composables/page-visible";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";
import { usePage, go } from "../../composables/page";
import type { Statistics, LedgerMovement } from "../../domain/types";
import { warehouse } from "../../domain/warehouse";
import {
  decimalText,
  businessToday,
  shiftDate,
  timeText,
} from "../../domain/format";
const session = useSession();
const live = usePageVisible(), dutyId = ref("");
const chair = computed(() => session.statisticsOnly);
const factoryAdmin = computed(
  () => !chair.value && session.context?.capabilities.factoryManage === true,
);
const supervisor = computed(() => session.manager && !factoryAdmin.value);
const operator = computed(() => !chair.value && !session.manager);
const post = computed(() => (operator.value ? session.workstation : null));
const inbound = computed(() => post.value?.direction === "IN");
const job = computed(() =>
  post.value
    ? warehouse(post.value.warehouse).short + (inbound.value ? "入库" : "出库")
    : "",
);
const title = computed(() =>
  chair.value
    ? "工厂经营总览"
    : factoryAdmin.value
      ? "工厂管理台"
      : supervisor.value
        ? "车间工作台"
        : job.value + "工作台",
);
const stats = ref<Statistics>(),
  recent = ref<LedgerMovement[]>([]),
  pending = ref(0),
  clientCount = ref(0),
  day = ref("");
const dry = computed(() =>
  stats.value?.warehouses.find((w) => w.warehouseType === "DRYING"),
);
const active = computed(() =>
  post.value
    ? stats.value?.warehouses.find(
        (w) => w.warehouseType === post.value!.warehouse,
      )
    : stats.value?.warehouses[0],
);
const days = computed(() => active.value?.daily || []);
const lastDay = computed(() => days.value.find((d) => d.date === day.value));
const qty = (v?: string | number | null) => (v == null ? "—" : decimalText(v));
const bars = computed(() =>
  (chair.value ? dry.value?.daily || [] : days.value).map((d) =>
    Number(
      post.value && inbound.value ? d.inboundQuantity : d.outboundQuantity,
    ),
  ),
);
const maxBar = computed(() => Math.max(1, ...bars.value));
const chartDays = computed(() => dry.value?.daily?.slice(-7) || []);
const sevenDayShipments = computed(() =>
  dry.value?.periodOutbound.available
    ? chartDays.value
        .reduce(
          (sum, d) =>
            sum + BigInt(String(d.outboundQuantity || "0").split(".")[0]),
          0n,
        )
        .toString()
    : null,
);
const chartMax = computed(() =>
  Math.max(
    1,
    ...chartDays.value.flatMap((d) => [
      Number(d.inboundQuantity),
      Number(d.outboundQuantity),
    ]),
  ),
);
const visibleW = computed(
  () => stats.value?.warehouses.filter((w) => w.currentStock.available) || [],
);
const defaultName = computed(
  () =>
    session.locations.find(
      (w) =>
        w.id ===
        (post.value &&
          session.preference(post.value.warehouse, "IN")?.defaultWarehouseId),
    )?.warehouseName || "待指定",
);
const canPrint = computed(
  () =>
    session.printTypes.length &&
    (!operator.value ||
      (post.value &&
        inbound.value &&
        session.printTypes.includes(post.value.warehouse))),
);
const postQuery = computed(() =>
  post.value ? "warehouse=" + post.value.warehouse : "",
);
function myDocs() {
  go(
    "ledger",
    post.value
      ? postQuery.value +
          "&direction=" +
          post.value.direction +
          "&actorId=" +
          session.context!.userId
      : "",
  );
}
function openDoc(r: LedgerMovement) {
  go(
    "ledger",
    "warehouse=" +
      r.warehouseType +
      "&direction=" +
      r.direction +
      "&documentId=" +
      r.id +
      "&recordId=" +
      r.recordId,
  );
}
function openEntry() {
  if (post.value) go(inbound.value ? "entry" : "scan", postQuery.value);
  else go("workstation");
}
function switchFactory(e: any) {
  const f = session.context?.factories[Number(e.detail.value)];
  if (f && f.factoryId !== session.factoryId) {
    session.selectFactory(f.factoryId);
    void refresh();
  }
}
const { loading, error, refresh } = usePage(async () => {
  day.value = businessToday(session.factory?.timezone);
  const startDate = shiftDate(day.value, "日", chair.value ? -11 : -9);
  const q = post.value
    ? {
        warehouseType: post.value.warehouse,
        direction: post.value.direction,
        actorId: session.context!.userId,
      }
    : {};
  const scope = session.currentScope();
  const [report, docs, approvals, customers] = await Promise.all([
    api.statistics({ ...q, startDate, endDate: day.value }),
    session.canHistory && !chair.value
      ? api.ledger({ ...q, pageNum: 1, pageSize: 4 })
      : undefined,
    session.canApprove && session.manager
      ? api.voidRequests({ status: "PENDING", pageNum: 1, pageSize: 1 })
      : undefined,
    chair.value && session.canSeeShipments
      ? api.customerShipments({
          warehouseType: "DRYING",
          startDate: shiftDate(day.value, "日", -6),
          endDate: day.value,
          pageNum: 1,
          pageSize: 1,
        })
      : undefined,
  ]);
  if (scope !== session.currentScope()) return;
  stats.value = report;
  recent.value = docs?.rows || [];
  pending.value = approvals?.total || 0;
  clientCount.value = customers?.total || 0;
});
</script>
<template>
  <AppShell
    :title="title"
    brand
    :subtitle="(job ? job + '操作员' : session.roleLabel) + ' · 生产运营'"
    active="home"
  >
    <template #right
      ><picker
        :range="session.context?.factories || []"
        range-key="factoryName"
        :disabled="(session.context?.factories.length || 0) < 2"
        :value="
          session.context?.factories.findIndex(
            (f) => f.factoryId === session.factoryId,
          )
        "
        aria-label="切换工厂"
        @change="switchFactory"
        ><view class="factory-pill"
          ><AppIcon name="warehouse" :size="14" /><text>{{
            session.factory?.factoryName || "选择工厂"
          }}</text></view
        ></picker
      ></template
    >
    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <view
        v-if="
          chair || post || supervisor || (factoryAdmin && session.canApprove)
        "
        class="desk-hero"
        @click="factoryAdmin && session.canApprove && go('approvals')"
      >
        <text>{{
          chair
            ? "近7日成品出货"
            : factoryAdmin
              ? "本厂待处理"
              : supervisor
                ? active
                  ? warehouse(active.warehouseType).name + " · 当前在库"
                  : "授权实体仓"
                : post
                  ? "今日" +
                    warehouse(post.warehouse).name.replace(/库$/, "") +
                    (inbound ? "入库" : "出库")
                  : ""
        }}</text>
        <view class="hero-number"
          ><view
            ><text>{{
              chair
                ? qty(sevenDayShipments)
                : factoryAdmin
                  ? pending
                  : supervisor
                    ? qty(active?.currentStock.value)
                    : qty(
                        inbound
                          ? (lastDay?.inboundQuantity ?? "0")
                          : (lastDay?.outboundQuantity ?? "0"),
                      )
            }}</text>
            <small>{{
              chair
                ? "张"
                : factoryAdmin
                  ? "笔"
                  : active
                    ? warehouse(active.warehouseType).unit
                    : ""
            }}</small></view
          >
          <AppIcon v-if="factoryAdmin" name="shield" :size="30" /><view
            v-else
            class="sparks"
            ><view
              v-for="(n, i) in bars"
              :key="i"
              :style="{
                height: (n ? Math.round(6 + (26 * n) / maxBar) : 2) + 'px',
              }"
          /></view>
        </view>
        <text v-if="factoryAdmin" class="queue-label">作废审批</text>
        <view class="hero-bottom"
          ><text>{{
            chair
              ? "今日出货 " +
                qty(
                  dry?.daily?.find((d) => d.date === day)?.outboundQuantity ??
                    (dry?.periodOutbound.available ? "0" : null),
                ) +
                " 张"
              : factoryAdmin
                ? "超时作废申请"
                : supervisor
                  ? (active?.physicalWarehouses || [])
                      .map((w) => w.warehouseName)
                      .join(" / ")
                  : ((inbound
                      ? lastDay?.inboundBatches
                      : lastDay?.outboundBatches) ?? 0) + " 笔有效单据"
          }}</text
          ><text>{{
            chair
              ? clientCount + " 家客户"
              : factoryAdmin
                ? "进入审批　›"
                : supervisor
                  ? "待审 " + pending + " 笔"
                  : day.slice(5).replace("-", "/")
          }}</text></view
        >
      </view>
      <HomeAction
        v-if="operator && !post && session.workstations.length"
        icon="warehouse"
        label="选择上班岗位"
        detail="选择本次作业的库类与方向"
        @click="go('workstation')"
      />
      <template v-if="post">
        <AccountDuty v-model="dutyId" :warehouse="post.warehouse" :direction="post.direction" :live="live" />
        <HomeAction
          :warm="!inbound"
          :primary="true"
          :icon="inbound ? 'entry' : 'out'"
          :label="inbound ? '登记入库' : '扫码整批出库'"
          :detail="
            inbound ? '指定仓 · ' + defaultName : '扫描批次标签，自动识别来源仓'
          "
          @click="openEntry"
        />
        <view class="pair"
          ><HomeAction
            v-if="session.canHistory"
            icon="records"
            label="出入库记录"
            detail="查看本库各仓"
            @click="go('ledger', postQuery)" /><HomeAction
            v-if="visibleW.length"
            icon="statistics"
            label="本库统计"
            detail="查询在库与出库"
            @click="go('statistics', postQuery)"
        /></view>
      </template>
      <view v-if="factoryAdmin || supervisor" class="pair">
        <HomeAction
          v-if="factoryAdmin && session.inboundTypes.length"
          icon="entry"
          label="登记入库"
          detail="选择实体仓"
          @click="go('work', 'direction=IN')"
        />
        <HomeAction
          v-if="factoryAdmin && session.outboundTypes.length"
          warm
          icon="out"
          label="扫码整批出库"
          detail="自动识别来源仓"
          @click="go('scan')"
        />
        <HomeAction
          v-if="supervisor && visibleW.length"
          icon="statistics"
          label="授权仓统计"
          detail="查看授权实体仓"
          @click="go('statistics')"
        />
        <HomeAction
          v-if="supervisor && session.canApprove"
          warm
          icon="shield"
          label="作废审批"
          :detail="pending + ' 笔待审'"
          @click="go('approvals')"
        />
        <HomeAction
          v-if="session.canShift"
          icon="shift"
          label="交接班"
          detail="记录交接事项"
          @click="go('handover')"
        />
        <HomeAction
          v-if="
            supervisor &&
            (session.inboundTypes.length || session.outboundTypes.length)
          "
          icon="warehouse"
          label="仓库作业"
          detail="已授权的出入操作"
          @click="go('work')"
        />
      </view>
      <HomeAction
        v-if="canPrint"
        icon="print"
        label="打印中心"
        detail="任务队列、执行记录与出纸核验"
        @click="go('print', postQuery)"
      />
      <template v-if="visibleW.length"
        ><view class="desk-heading"
          ><text>{{
            post ? "本库在库" : supervisor ? "授权实体仓" : "各库在库"
          }}</text
          ><button class="link" @click="go('statistics', post ? postQuery : 'filter=1')">
            {{ post ? "统计" : "条件筛选" }}　›
          </button></view
        >
        <view class="desk-list"
          ><template v-for="s in visibleW" :key="s.warehouseType">
            <button
              v-if="!post && !supervisor"
              class="desk-row"
              @click="go('statistics', 'warehouse=' + s.warehouseType)"
            >
              <view :class="['desk-icon', s.warehouseType]"
                ><AppIcon
                  :name="s.warehouseType"
                  :size="18"
                  :color="
                    s.warehouseType === 'DRYING'
                      ? '#ffbf76'
                      : s.warehouseType === 'PEELING'
                        ? '#65e1f4'
                        : '#a3d7e7'
                  " /></view
              ><view class="desk-grow"
                ><b>{{ warehouse(s.warehouseType).name }}</b
                ><small
                  >今日出库
                  {{
                    qty(
                      s.daily?.find((d) => d.date === day)?.outboundQuantity ??
                        (s.periodOutbound.available ? "0" : null),
                    )
                  }}
                  {{ warehouse(s.warehouseType).unit
                  }}<template
                    v-if="
                      s.warehouseType === 'RAW_WOOD' &&
                      s.currentVolumeM3 != null
                    "
                  >
                    · 在库 {{ qty(s.currentVolumeM3) }} m³</template
                  ></small
                ></view
              >
              <b
                >{{ qty(s.currentStock.value) }}
                <small>{{ warehouse(s.warehouseType).unit }}</small></b
              ><AppArrow direction="right" variant="plain" :size="13" />
            </button>
            <template v-else
              ><button
                v-for="w in s.physicalWarehouses"
                :key="w.warehouseId"
                class="desk-row"
                @click="
                  go(
                    'statistics',
                    'warehouse=' +
                      s.warehouseType +
                      '&warehouseId=' +
                      w.warehouseId,
                  )
                "
              >
                <view :class="['desk-icon', s.warehouseType]"
                  ><AppIcon
                    :name="s.warehouseType"
                    :size="18"
                    :color="
                      s.warehouseType === 'DRYING'
                        ? '#ffbf76'
                        : s.warehouseType === 'PEELING'
                          ? '#65e1f4'
                          : '#a3d7e7'
                    " /></view
                ><view class="desk-grow"
                  ><b>{{ w.warehouseName }}</b
                  ><small>{{ warehouse(s.warehouseType).name }}</small></view
                ><b
                  >{{ qty(w.currentQuantity) }}
                  <small>{{ warehouse(s.warehouseType).unit }}</small></b
                ><AppArrow
                  direction="right"
                  variant="plain"
                  :size="13"
                /></button
            ></template> </template></view
      ></template>
      <view v-if="chair && dry?.daily?.length" class="chart panel"
        ><view class="desk-heading"
          ><text>烘干库 · 近7日收发</text
          ><small class="legend"><i />入库<i />出库 · 张</small></view
        >
        <view class="bars"
          ><view v-for="d in chartDays" :key="d.date"
            ><view class="bar-pair"
              ><view
                :style="{
                  height:
                    Math.max(1, (Number(d.inboundQuantity) / chartMax) * 72) +
                    'px',
                }" /><view
                :style="{
                  height:
                    Math.max(1, (Number(d.outboundQuantity) / chartMax) * 72) +
                    'px',
                }" /></view
            ><small>{{ d.date.slice(5).replace("-", "/") }}</small></view
          ></view
        ></view
      >
      <template v-if="!chair && session.canHistory"
        ><view class="desk-heading"
          ><text>{{ post ? "本人最近单据" : "最近出入库" }}</text
          ><button class="link" @click="myDocs">
            {{ post ? "查看本人单据" : "全部" }}　›
          </button></view
        >
        <view class="desk-list"
          ><button
            v-for="r in recent"
            :key="r.direction + r.id"
            class="desk-row"
            @click="openDoc(r)"
          >
            <view class="desk-icon" :class="{ amber: r.direction === 'OUT' }"
              ><AppIcon
                :name="r.direction === 'IN' ? 'entry' : 'out'"
                :size="18" /></view
            ><view class="desk-grow"
              ><b
                >{{
                  r.detail?.boardAttribute ||
                  r.detail?.woodSpeciesName ||
                  warehouse(r.warehouseType).short
                }}
                · {{ r.direction === "IN" ? "入库" : "出库" }}</b
              ><small
                >{{ r.warehouseName }} ·
                {{
                  timeText(r.businessAtMs, session.factory?.timezone).slice(
                    5,
                    16,
                  )
                }}</small
              ></view
            ><b
              >{{ qty(r.quantity) }}
              <small>{{ warehouse(r.warehouseType).unit }}</small></b
            ><AppArrow direction="right" variant="plain" :size="13" /></button
          ><view v-if="!recent.length" class="empty">暂无记录</view></view
        >
      </template>
      <button
        v-if="post && session.workstations.length > 1"
        class="link switch"
        @click="go('workstation')"
      >
        切换上班岗位
      </button>
    </AsyncState>
  </AppShell>
</template>
<style scoped>
.factory-pill,
.hero-number,
.hero-bottom,
.desk-heading,
.desk-row,
.pair,
.sparks,
.bars,
.bar-pair {
  display: flex;
  align-items: center;
}
.factory-pill {
  gap: 4px;
  border: 1px solid #255b70;
  border-radius: 10px;
  background: #0a3147;
  color: #c2e7f3;
  font-size: 11px;
  font-weight: 550;
  padding: 6px 7px;
  max-width: 122px;
}
.factory-pill text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.desk-hero {
  position: relative;
  isolation: isolate;
  overflow: hidden;
  border: 1px solid #26728c;
  border-radius: 15px;
  background: linear-gradient(120deg, #08536e, #063449 80%);
  color: #a4daea;
  padding: 14px 16px;
  margin-bottom: 12px;
  font-size: 12px;
}
.desk-hero:after {
  content: "";
  position: absolute;
  z-index: -1;
  width: 170px;
  height: 170px;
  right: -60px;
  top: -65px;
  border: 1px solid #3bd5e52b;
  border-radius: 50%;
  box-shadow:
    0 0 0 28px #3bd5e506,
    0 0 0 56px #3bd5e506;
  pointer-events: none;
}
.hero-number,
.hero-bottom,
.desk-heading {
  justify-content: space-between;
}
.hero-number {
  align-items: flex-end;
  gap: 12px;
}
.hero-number text {
  font-size: 36px;
  font-weight: 550;
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
  letter-spacing: -1px;
  color: #91f3fb;
}
.hero-number small {
  font-size: 11px;
  color: #a9ccdb;
  margin-left: 5px;
  font-weight: 400;
  letter-spacing: 0;
}
.hero-bottom {
  border-top: 1px solid #2c718788;
  padding-top: 9px;
  margin-top: 10px;
  color: #b9dce9;
  font-size: 11px;
}
.hero-bottom text:last-child {
  font-weight: 550;
  color: #d6f6fc;
}
.sparks {
  align-items: flex-end;
  gap: 3px;
  height: 35px;
}
.sparks > view {
  background: #1385a6;
  width: 5px;
  border-radius: 2px 2px 0 0;
}
.sparks > view:nth-last-child(-n + 3) {
  background: #33dfff;
}
.queue-label {
  font-size: 14px;
  font-weight: 600;
  color: #e9f7ff;
}
.pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
  align-items: stretch;
  margin-bottom: 12px;
}
.pair :deep(.home-action) {
  gap: 8px;
  margin: 0;
  border-radius: 12px;
  min-width: 0;
  min-height: 0;
  padding: 11px 9px;
  align-items: center;
}
.pair :deep(.copy small) {
  font-size: 10px;
}
.pair :deep(.action-arrow) {
  display: none;
}
.desk-heading {
  margin: 12px 0 8px;
  gap: 7px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.4;
  color: #e9f7ff;
}
.desk-heading > text {
  padding-left: 8px;
  border-left: 3px solid #33dfff;
}
.desk-heading .link {
  font-size: 12px;
  font-weight: 550;
  color: #33dfff;
  padding: 4px 0;
}
.desk-list {
  border: 1px solid #17506b;
  border-radius: 15px;
  overflow: hidden;
  background: #062c43;
}
.desk-row {
  width: 100%;
  min-height: 51px;
  gap: 10px;
  padding: 9px 12px;
  text-align: left;
  background: transparent;
  border: 0;
  border-radius: 0;
  color: #e9f7ff;
  line-height: 1.4;
  font-size: 13px;
}
.desk-row:after {
  border: 0;
}
.desk-row + .desk-row {
  border-top: 1px solid #154158;
}
.desk-row > b {
  text-align: right;
  white-space: nowrap;
  font-size: 14px;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: #d6f6fc;
}
.desk-row > b small {
  font-size: 11px;
  font-weight: 400;
  color: #91b5cc;
}
.desk-icon {
  background: #07394e;
  border: 1px solid #1a516b;
  border-radius: 9px;
  flex: none;
  width: 32px;
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.desk-icon.amber,
.desk-icon.DRYING {
  background: #3c352c;
  border-color: #665039;
}
.desk-icon.WOOD_CORE {
  background: #103a54;
  border-color: #1b516c;
}
.desk-icon.RAW_WOOD,
.desk-icon.WHITE_BARK {
  background: #0b3749;
  border-color: #20506a;
}
.desk-grow {
  flex: 1;
  min-width: 0;
}
.desk-grow b,
.desk-grow small {
  display: block;
}
.desk-grow b {
  font-size: 13px;
  font-weight: 600;
}
.desk-grow small {
  font-size: 11px;
  color: #91b5cc;
  line-height: 1.5;
}
.chart {
  padding: 14px;
  margin-top: 12px;
}
.chart .desk-heading {
  margin-top: 0;
}
.bars {
  justify-content: space-between;
  align-items: flex-end;
  gap: 4px;
}
.bar-pair {
  gap: 3px;
  align-items: flex-end;
  justify-content: center;
  height: 85px;
  border-bottom: 1px solid #17506b;
}
.bars {
  background: repeating-linear-gradient(
    to top,
    transparent 0,
    transparent 26px,
    #17435b 26px,
    #17435b 27px
  );
}
.bar-pair > view {
  width: 7px;
  background: #33dfff;
  border-radius: 2px 2px 0 0;
}
.bar-pair > view + view {
  background: #ffbf76;
}
.chart small {
  font-size: 10px;
  color: #91b5cc;
}
.switch {
  margin-top: 12px;
}
.legend {
  display: flex;
  align-items: center;
  gap: 5px;
}
.legend i {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 2px;
  background: #33dfff;
}
.legend i:nth-of-type(2) {
  background: #ffbf76;
}
</style>
