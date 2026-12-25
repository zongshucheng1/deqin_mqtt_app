<script setup lang="ts">
import { computed, ref } from "vue";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import HomeAction from "../../components/HomeAction.vue";
import ReportRow from "../../components/ReportRow.vue";
import AsyncState from "../../components/AsyncState.vue";
import { go, usePage } from "../../composables/page";
import { warehouse } from "../../domain/warehouse";
import { decimalText, timeText } from "../../domain/format";
import type { LedgerMovement } from "../../domain/types";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";

const session = useSession();
const recent = ref<LedgerMovement[]>([]);
const choosing = ref<"IN" | "OUT" | null>(null);
const kinds = computed(() =>
  choosing.value === "IN" ? session.inboundTypes : session.outboundTypes,
);
let initialDirection: "IN" | "OUT" | null = null;
onLoad((query) => {
  if (query?.direction === "IN" || query?.direction === "OUT")
    initialDirection = query.direction;
});
const { loading, error, refresh } = usePage(async () => {
  choosing.value = null;
  recent.value =
    session.manager && session.canHistory
      ? (await api.ledger({ pageNum: 1, pageSize: 8 })).rows
      : [];
  if (initialDirection && session.manager) {
    const direction = initialDirection;
    initialDirection = null;
    pick(direction);
  }
});
function pick(direction: "IN" | "OUT") {
  choosing.value = direction;
  if (kinds.value.length === 1) open(kinds.value[0]);
}
function open(kind: string) {
  const page = choosing.value === "IN" ? "entry" : "scan";
  choosing.value = null;
  go(page, "warehouse=" + kind);
}
function showDocument(row: LedgerMovement) {
  go(
    "ledger",
    "documentId=" +
      row.id +
      "&recordId=" +
      row.recordId +
      "&direction=" +
      row.direction,
  );
}
</script>
<template>
  <AppShell title="仓库作业" active="work">
    <AsyncState :loading="loading" :error="error" @retry="refresh" />
    <template v-if="!loading && !error && session.manager">
      <view class="work-grid">
        <HomeAction
          v-if="session.inboundTypes.length"
          icon="entry"
          label="登记入库"
          detail="选择授权仓库"
          @click="pick('IN')"
        />
        <HomeAction
          v-if="session.outboundTypes.length"
          warm
          icon="out"
          label="扫码整批出库"
          detail="扫描标签识别来源仓"
          @click="go('scan')"
        />
        <HomeAction
          v-if="session.canHistory"
          icon="records"
          label="出入库记录"
          detail="查看单据与进度"
          @click="go('ledger')"
        />
        <HomeAction
          v-if="session.printTypes.length"
          icon="print"
          label="打印中心"
          detail="任务队列与打印状态"
          @click="go('print')"
        />
        <HomeAction
          v-if="session.canApprove"
          warm
          icon="shield"
          label="作废审批"
          detail="查看待办申请"
          @click="go('approvals')"
        />
        <HomeAction
          v-if="
            session.canShift
          "
          icon="shift"
          label="交接班"
          detail="查看当班状态"
          @click="go('handover')"
        />
      </view>
      <view v-if="session.canHistory" class="work-recent">
        <view class="row section"
          ><text>最近单据</text
          ><button class="link" @click="go('ledger')">全部 ›</button></view
        >
        <view class="work-list">
          <ReportRow
            v-for="row in recent"
            :key="row.direction + row.id"
            :warm="row.direction === 'OUT'"
            :icon="row.direction === 'IN' ? 'entry' : 'out'"
            :title="
              warehouse(row.warehouseType).short +
              ' · ' +
              (row.direction === 'IN' ? '入库' : '出库')
            "
            :description="
              row.warehouseName +
              ' · ' +
              timeText(row.businessAtMs, session.factory?.timezone, 'YYYY/MM/DD HH:mm')
            "
            :amount="decimalText(row.quantity)"
            :unit="warehouse(row.warehouseType).unit"
            @select="showDocument(row)"
          />
          <text v-if="!recent.length" class="empty">暂无可见记录</text>
        </view>
      </view>
    </template>
    <view v-if="choosing" class="modal-mask" @click.self="choosing = null">
      <view class="modal" role="dialog" aria-label="选择库类">
        <view class="row"
          ><text>选择{{ choosing === "IN" ? "入库" : "出库" }}库类</text
          ><button class="link" @click="choosing = null">取消</button></view
        >
        <button
          v-for="kind in kinds"
          :key="kind"
          class="work-row"
          @click="open(kind)"
        >
          {{ warehouse(kind).name }} ›
        </button>
      </view>
    </view>
  </AppShell>
</template>
<style scoped>
.work-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
}
.work-grid :deep(.home-action) {
  margin: 0;
  padding: 11px 9px;
  border-radius: 12px;
  gap: 8px;
}
.work-grid :deep(.action-arrow) {
  display: none;
}
.work-list {
  overflow: hidden;
  border: 1px solid #17506b;
  border-radius: 15px;
  background: #062c43;
}
.empty {
  display: block;
  font-size: 11px;
  color: #91b5cc;
  font-weight: 400;
}
.work-recent {
  margin-top: 14px;
}
.section {
  margin: 0 0 8px;
  font-size: 15px;
  font-weight: 600;
  border-left: 3px solid #33dfff;
  padding-left: 8px;
}
.work-row {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  text-align: left;
  padding: 11px 12px;
  font-size: 13px;
  background: transparent;
  border-radius: 0;
}
.work-row + .work-row {
  border-top: 1px solid #16445a;
}
.empty {
  padding: 14px;
}
</style>
