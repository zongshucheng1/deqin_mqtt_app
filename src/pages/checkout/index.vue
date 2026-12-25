<script setup lang="ts">
import { ref, computed, onScopeDispose } from "vue";
import { canContinue, registerWork } from "../../services/update-gate";
import { useSession } from "../../stores/session";
import AccountDuty from "../../components/AccountDuty.vue";
import { usePageVisible } from "../../composables/page-visible";
import { customerDestination, type ProductionContext } from "../../domain/production";
import { onLoad } from "@dcloudio/uni-app";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import type { RecordItem } from "../../domain/types";
import { warehouse } from "../../domain/warehouse";
import { api } from "../../services/api";
import { usePage, confirm, errorText, go } from "../../composables/page";
import { decimalText } from "../../domain/format";
const live = usePageVisible(), expectedDutyId = ref(""), shift = ref<InstanceType<typeof AccountDuty>>();
const session = useSession(),
  context = ref<ProductionContext>(),
  targetDeviceIds = ref<string[]>([]),
  customerId = ref(""),
  customerName = ref("");
const dryer = computed(() =>
  targets.value.find(
    (d) => d.id === session.preference("PEELING", "OUT")?.targetDryerId,
  ),
);
const targets = computed(() =>
  (context.value?.targetDevices || []).filter(
    (d) =>
      d.warehouseType ===
      (record.value?.warehouseType === "RAW_WOOD" ? "PEELING" : "DRYING"),
  ),
);
function selectTargets(e: any) {
  targetDeviceIds.value = e.detail.value;
}
const code = ref("");
const id = ref(""),
  record = ref<RecordItem>(),
  busy = ref(false),
  operationError = ref(""),
  done = ref(false);
const checkoutWork = {
  kind: "checkout" as const, scope: () => session.currentScope(),
  active: () => !!id.value && !done.value, id: () => id.value,
};
let unregister: (() => void) | undefined;
onScopeDispose(() => unregister?.());
onLoad((q) => {
  id.value = String(q?.id || "");
  unregister = registerWork(checkoutWork);
  const scanned = String(q?.code || "");
  try {
    code.value = decodeURIComponent(scanned);
  } catch {
    code.value = scanned;
  }
});
const { loading, error, refresh } = usePage(async () => {
  targetDeviceIds.value = [];
  customerId.value = "";
  customerName.value = "";
  const current = code.value
    ? await api.resolve(
        code.value,
        session.manager ? undefined : session.workstation?.warehouse,
      )
    : await api.record(id.value);
  if (
    current.id !== id.value ||
    (!session.manager &&
      (session.workstation?.direction !== "OUT" ||
        session.workstation.warehouse !== current.warehouseType))
  )
    throw new Error("请选择该库的出库岗位");
  if (
    !session.outboundTypes.includes(current.warehouseType) ||
    (current.warehouseId &&
      !session.locations.some(
        (w) =>
          w.id === current.warehouseId &&
          Number(w.enabled) === 1 &&
          w.actions?.includes("OUT"),
      ))
  )
    throw new Error("当前岗位不能办理该仓出库");
  context.value = await api.productionContext(current.warehouseType);
  record.value = current;
});
async function outbound() {
  if (busy.value || !record.value || !expectedDutyId.value) return;
  const snapshot = record.value, scope = session.currentScope();
  const wh = record.value.warehouseType;
  operationError.value = "";
  if (wh === "RAW_WOOD" && !targetDeviceIds.value.length) {
    operationError.value = "请选择至少一台接收设备";
    return;
  }
  if (wh === "PEELING" && !dryer.value) {
    operationError.value = "请先在我的页面指定本岗烘干机";
    return;
  }
  const unknownSource =
    (wh === "PEELING" || wh === "DRYING") &&
    record.value.detail.traceStatus !== "COMPLETE";
  const payload = {
    expectedDutyId: expectedDutyId.value,
    ...(unknownSource ? { confirmUnknownSource: true } : {}),
    ...(wh === "RAW_WOOD" ? { targetDeviceIds: [...targetDeviceIds.value] }
      : wh === "PEELING" ? { targetDeviceIds: [dryer.value!.id] }
        : customerDestination(customerId.value, customerName.value)),
  };
  const receiver = wh === "PEELING" ? dryer.value?.name :
    wh === "RAW_WOOD" ? targets.value.filter(d => targetDeviceIds.value.includes(d.id)).map(d => d.name).join("、") :
      context.value?.customers.find(c => c.id === customerId.value)?.name || customerName.value.trim() || "未知客户";
  if (
    !(await confirm(
      "确认整批出库",
      `本次出库 ${record.value.quantity} ${warehouse(record.value.warehouseType).unit}，${wh === "DRYING" ? "成交客户" : "去向"}为${receiver}，不拆分批次。${unknownSource ? "该批上游来源尚未核实，确认继续出库并保留待核对标记？" : "确认继续？"}`,
    ))
  )
    return;
  if (busy.value || snapshot !== record.value || scope !== session.currentScope() || payload.expectedDutyId !== expectedDutyId.value) return;
  busy.value = true;
  operationError.value = "";
  try {
    record.value = await api.outbound(record.value, payload);
    done.value = true;
  } catch (e) {
    operationError.value = errorText(e);
    void shift.value?.refresh();
  } finally {
    busy.value = false;
  }
}
const material = computed(() => {
  const d = record.value?.detail || {};
  return (
    [
      d.boardAttribute || d.woodSpeciesName || d.woodSpeciesCode,
      d.grade || d.woodGrade,
    ]
      .filter(Boolean)
      .join(" · ") ||
    (record.value && warehouse(record.value.warehouseType).short)
  );
});
const spec = computed(() => {
  const d = record.value?.detail || {};
  return [d.lengthMm, d.widthMm, d.thicknessMm]
    .filter((v) => v != null && v !== "")
    .join(" × ");
});
</script>
<template>
  <AppShell
    :title="done ? '出库完成' : '办理出库'"
    :subtitle="
      record
        ? warehouse(record.warehouseType).short +
          '出库 · ' +
          (session.factory?.factoryName || '')
        : ''
    "
    back
    :nav="false"
    :class="{ 'checkout-pending': record && !done }"
  >
    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <template v-if="record">
        <AccountDuty v-if="!done && record.stockStatus === 'IN_STOCK' && !record.voidFlag"
          ref="shift" v-model="expectedDutyId" :warehouse="record.warehouseType" direction="OUT" :live="live" :disabled="busy" />
        <view v-if="done" class="panel center"
          ><view class="form-heading">整批出库已确认</view
          ><text class="subtext">库存和批次状态已更新</text></view
        >
        <view class="panel"
          ><view class="row"
            ><text class="form-heading">已识别整批</text
            ><button
              v-if="!done"
              class="link"
              @click="go('scan', 'warehouse=' + record.warehouseType)"
            >
              重新扫码
            </button></view
          >
          <view class="detail-row"
            ><text>来源仓库</text
            ><b>{{
              record.warehouseName ||
              session.locations.find((w) => w.id === record?.warehouseId)
                ?.warehouseName
            }}</b></view
          >
          <view class="detail-row"><text>存放区域</text><b>{{ record.detail.storageArea || '未分区' }}</b></view>
          <template v-if="record.warehouseType === 'RAW_WOOD'">
            <view class="detail-row"><text>干湿度</text><b>{{ record.detail.dryness || '未登记' }}</b></view>
            <view class="detail-row"><text>原木成数</text><b>{{ record.detail.woodScalePct != null ? record.detail.woodScalePct + '%' : '未登记' }}</b></view>
          </template>
          <view v-if="record.warehouseType === 'PEELING' || record.warehouseType === 'DRYING'" class="detail-row">
            <text>客户代码</text><b>{{ record.detail.customerCode || '未登记' }}</b>
          </view>
          <view v-if="record.warehouseType === 'DRYING'" class="detail-row">
            <text>密度比</text><b>{{ record.detail.densityRatio || '未登记' }}</b>
          </view>
          <view v-if="record.warehouseType === 'DRYING' && record.detail.outboundCustomerName" class="detail-row">
            <text>成交客户</text><b>{{ record.detail.outboundCustomerName }}</b>
          </view>
          <view class="detail-row"><text>批次码</text><b>{{ record.recordNo }}</b></view
          >
          <view class="detail-row"
            ><text>整批数量</text
            ><b
              >{{
                decimalText(
                  record.quantity,
                  record.warehouseType === "WHITE_BARK" ? 3 : 0,
                )
              }}
              {{ warehouse(record.warehouseType).unit }}</b
            ></view
          >
          <view class="detail-row"
            ><text>物料</text><b>{{ material }}</b></view
          >
          <view v-if="spec" class="detail-row"
            ><text>规格</text><b>{{ spec }} mm</b></view
          > </view
        ><view v-if="operationError" class="error-box">{{
          operationError
        }}</view
        ><view v-if="record.voidFlag" class="notice amber"
          >本批已作废，不能执行出库。</view
        ><template
          v-if="!done && record.stockStatus === 'IN_STOCK' && !record.voidFlag"
        >
          <view v-if="record.warehouseType === 'RAW_WOOD'" class="panel">
            <view class="form-heading">目标旋切机（可多选）</view>
            <checkbox-group @change="selectTargets"
              ><label v-for="d in targets" :key="d.id" class="detail-row"
                ><checkbox
                  :value="d.id"
                  :checked="targetDeviceIds.includes(d.id)"
                />{{ [d.name, d.code].filter(Boolean).join(" · ") }}</label
              ></checkbox-group
            >
            <view v-if="!targets.length" class="notice">暂无本厂接收设备</view>
          </view>
          <view v-if="record.warehouseType === 'PEELING'" class="panel"
            ><view class="form-heading">指定烘干机</view>
            <template v-if="dryer"
              ><view class="detail-row"
                ><text>设备名称</text><b>{{ dryer.name }}</b></view
              ><view class="detail-row"
                ><text>设备编号</text><b>{{ dryer.code || "—" }}</b></view
              ></template
            ><view v-else class="notice amber"
              >请先选择本账号作业的烘干机。</view
            ><button class="link" @click="go('mine')">
              修改指定设备
            </button></view
          >
          <view
            v-if="
              ['DRYING', 'WOOD_CORE', 'WHITE_BARK'].includes(
                record.warehouseType,
              )
            "
            class="panel"
          >
            <view class="form-heading">{{ record.warehouseType === "DRYING" ? "成交客户" : "收货客户" }}（选填）</view>
            <picker
              :range="[
                { id: '', name: '手填客户' },
                ...(context?.customers || []),
              ]"
              range-key="name"
              @change="
                customerId =
                  context?.customers[Number($event.detail.value) - 1]?.id || '';
                customerName = '';
              "
            >
              <view class="input-box">{{
                context?.customers.find((c) => c.id === customerId)?.name ||
                "选择客户或手填"
              }}</view>
            </picker>
            <input
              v-if="!customerId"
              class="input-box"
              v-model="customerName"
              maxlength="100"
              :placeholder="record.warehouseType === 'DRYING' ? '可输入成交客户，留空记为未知客户' : '可输入客户名称，留空记为未知客户'"
            />
          </view>
          <view
            v-if="
              ['PEELING', 'DRYING'].includes(record.warehouseType) &&
              record.detail.traceStatus !== 'COMPLETE'
            "
            class="notice amber"
            >该批来源尚未确认，可继续出库并在详情中补录来源。</view
          > </template
        ><template v-if="!done"
          ><view class="out-footer"
            ><button
              class="out-submit"
              :disabled="
                !canContinue(checkoutWork) || busy || !expectedDutyId || record.stockStatus !== 'IN_STOCK' || !!record.voidFlag
              "
              :loading="busy"
              @click="outbound"
            >
              {{
                record.stockStatus === "OUTBOUND"
                  ? "该批已出库"
                  : "确认整批出库"
              }}
            </button></view
          ></template
        ><view v-else class="button-row"
          ><button
            class="primary"
            @click="go('scan', 'warehouse=' + record.warehouseType)"
          >
            继续扫码</button
          ><button class="secondary" @click="go('detail', 'id=' + record.id)">
            查看详情
          </button></view
        ></template
      ></AsyncState
    ></AppShell
  >
</template>
<style scoped>
.detail-row b {
  text-align: right;
  overflow-wrap: anywhere;
}
.checkout-pending.screen-secondary {
  --out-submit-height: 52px;
  /* Reserve the button, both 8px insets and the footer border while scrolling. */
  padding-bottom: calc(var(--out-submit-height) + 17px + env(safe-area-inset-bottom, 0px));
}
.out-footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  max-width: 900px;
  margin: 0 auto;
  padding: 8px 16px calc(8px + env(safe-area-inset-bottom, 0px));
  background: #03243a;
  z-index: 4;
  border-top: 1px solid #254355;
}
.out-submit {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: var(--out-submit-height);
  background: #ffbf76;
  color: #33261c;
  border: 0;
  border-radius: 12px;
  font-size: 16px;
  font-weight: 700;
}
.out-submit[disabled] {
  opacity: 0.55;
}
@media (min-width: 700px) {
  .out-footer {
    padding-left: 35px;
    padding-right: 35px;
  }
}
</style>
