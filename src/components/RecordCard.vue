<script setup lang="ts">
import type { RecordItem } from "../domain/types";
import { warehouse, sourceLabels, originLabel } from "../domain/warehouse";
import { chineseDate, decimalText } from "../domain/format";
const props = defineProps<{
  record: RecordItem;
  selectMode?: boolean;
  selected?: boolean;
}>();
const emit = defineEmits<{ (e: "select", id: string): void }>();
function open(id: string) {
  if (props.selectMode) {
    emit("select", id);
    return;
  }
  uni.navigateTo({ url: "/pages/detail/index?id=" + encodeURIComponent(id) });
}
</script>
<template>
  <button
    class="record-card"
    :class="{ selected }"
    :aria-pressed="selectMode ? !!selected : undefined"
    @click="open(record.id)"
  >
    <view class="row"
      ><text class="record-title"
        >{{ warehouse(record.warehouseType).name }} ·
        {{
          record.detail.woodSpeciesName ||
          record.detail.boardAttribute ||
          record.detail.machineNumber ||
          record.recordNo
        }}</text
      ><text
        class="tag"
        :class="{
          gray: record.stockStatus === 'OUTBOUND',
          red: record.voidFlag,
        }"
        >{{
          record.voidFlag
            ? "已作废"
            : record.stockStatus === "OUTBOUND"
              ? "已出库"
              : "在库"
        }}</text
      ></view
    ><view class="row"
      ><view class="record-meta"
        ><view class="safe-word">{{ record.recordNo }}</view
        ><view v-if="record.detail.lengthMm"
          >{{ [record.detail.lengthMm, record.detail.widthMm, record.detail.thicknessMm].filter(Boolean).join(" × ") }} mm</view
        ><view v-if="record.warehouseType === 'RAW_WOOD'"
          >{{ [record.detail.woodGrade, record.detail.dryness, record.detail.woodScalePct != null ? record.detail.woodScalePct + '%' : ''].filter(Boolean).join(' · ') }}</view
        ><view v-if="record.detail.customerCode">客户代码 {{ record.detail.customerCode }}</view
        ><view v-if="record.warehouseType === 'DRYING' && record.detail.densityRatio">密度比 {{ record.detail.densityRatio }}</view
        ><view v-if="record.warehouseType === 'DRYING' && record.detail.outboundCustomerName">成交客户 {{ record.detail.outboundCustomerName }}</view
        ><view v-if="record.detail.supplierName"
          >{{ record.detail.supplierName }} ·
          {{ record.detail.vehiclePlateNo }}</view
        ><view v-if="record.detail.diameterMm"
          >直径 {{ record.detail.diameterMm }} mm</view
        ></view
      ><text class="record-value"
        >{{
          decimalText(
            record.quantity,
            record.warehouseType === "WHITE_BARK" ? 3 : 0,
          )
        }}<text class="unit">{{
          warehouse(record.warehouseType).unit
        }}</text></text
      ></view
    ><view class="record-foot"
      ><text>{{ [originLabel(record.detail.materialOrigin), sourceLabels[record.quantitySource]].filter(Boolean).join(" · ") }}</text
      ><text>{{ chineseDate(record.recordDate) }}</text></view
    >
  </button>
</template>
