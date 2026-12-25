<script setup lang="ts">
import { ref } from "vue";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import { api } from "../../services/api";
import { useSession } from "../../stores/session";
import { decimalText,timeText } from "../../domain/format";
import { warehouse } from "../../domain/warehouse";
import { usePage, confirm, errorText, toast, go } from "../../composables/page";
import type { VoidRequest } from "../../domain/types";
const session = useSession(),
  rows = ref<VoidRequest[]>([]),
  status = ref("PENDING"),
  page = ref(1),
  total = ref(0);
const note = ref(""),
  selected = ref(""),
  busy = ref(false),
  message = ref("");
const statuses: Record<string, string> = {
  PENDING: "待审批",
  APPROVED: "已通过",
  REJECTED: "已驳回",
};
const { loading, error, refresh } = usePage(async () => {
  if (!session.canApprove) throw new Error("当前岗位没有作废审批权限");
  const r = await api.voidRequests({
    status: status.value,
    pageNum: page.value,
    pageSize: 20,
  });
  rows.value = r.rows;
  total.value = r.total;
  selected.value = "";
  message.value = "";
});
async function review(row: VoidRequest, decision: "APPROVE" | "REJECT") {
  if (busy.value) return;
  if (decision === "REJECT" && !note.value.trim()) {
    message.value = "请填写驳回原因";
    return;
  }
  if (
    !(await confirm(
      decision === "APPROVE" ? "批准并回滚库存" : "驳回作废申请",
      row.documentNo || row.recordNo || row.recordId,
    ))
  )
    return;
  busy.value = true;
  try {
    await api.reviewVoid(row.id, decision, note.value.trim());
    toast("已处理");
    await refresh();
  } catch (e) {
    message.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <AppShell title="作废审批" :subtitle="session.factory?.factoryName" back :nav="false">
    <view class="chip-row"
      ><button
        v-for="(label, key) in statuses"
        :key="key"
        class="chip"
        :class="{ active: status === key }"
        @click="
          status = key;
          page = 1;
          refresh();
        "
      >
        {{ label }}
      </button></view
    >
    <view v-if="message" class="error-box">{{ message }}</view>
    <AsyncState
      :loading="loading"
      :error="error"
      :empty="!rows.length"
      @retry="refresh"
    >
      <view v-for="r in rows" :key="r.id" class="panel"
        ><view class="form-heading">{{
          r.documentNo || r.recordNo || r.recordId
        }}</view>
        <view class="detail-row"
          >{{ r.outboundId ? "出库" : "入库" }} · {{ statuses[r.status] }}　{{
            r.warehouseName ||
            session.locations.find((w) => w.id === r.warehouseId)?.warehouseName
          }}</view
        >
        <view v-if="r.applicantName" class="detail-row"
          >申请人　{{ r.applicantName }}</view
        ><view class="detail-row">申请理由　{{ r.reason }}</view
        ><view v-if="r.reviewNote || r.reviewReason" class="detail-row"
          >审批意见　{{ r.reviewNote || r.reviewReason }}</view
        >
        <view v-if="r.requestedAtMs" class="detail-row"><text>申请时间</text><text>{{timeText(r.requestedAtMs,session.factory?.timezone)}}</text></view>
        <view v-if="r.status==='PENDING' && r.quantity!=null" class="detail-row"><text>批准后库存变化</text><b>{{r.outboundId?'＋':'－'}}{{decimalText(r.quantity)}} {{r.warehouseType?warehouse(r.warehouseType).unit:''}}</b></view>
        <button v-if="session.canHistory" class="link" @click="go('ledger','warehouse='+(r.warehouseType || '')+'&direction='+(r.outboundId?'OUT':'IN')+'&documentId='+(r.outboundId || r.recordId))">查看关联单据</button>
        <button
          v-if="r.status === 'PENDING' && selected !== r.id"
          class="link"
          @click="
            selected = r.id;
            note = '';
            message = '';
          "
        >
          处理申请
        </button>
        <template v-if="selected === r.id"
          ><input
            v-model="note"
            class="input-box"
            maxlength="500"
            placeholder="审批意见，驳回时必填"
          />
          <view class="button-row"
            ><button
              class="secondary"
              :disabled="busy"
              @click="review(r, 'REJECT')"
            >
              驳回</button
            ><button
              class="primary"
              :disabled="busy"
              @click="review(r, 'APPROVE')"
            >
              批准
            </button></view
          ></template
        >
      </view> </AsyncState
    ><view class="button-row"
      ><button
        v-if="page > 1"
        class="link"
        @click="
          page--;
          refresh();
        "
      >
        上一页</button
      ><button
        v-if="page * 20 < total"
        class="link"
        @click="
          page++;
          refresh();
        "
      >
        下一页
      </button></view
    >
  </AppShell>
</template>
