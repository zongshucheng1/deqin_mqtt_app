<script setup lang="ts">
import { computed, ref } from "vue";
import { onBackPress, onLoad } from "@dcloudio/uni-app";
import { usePageHelp } from "../../composables/page-help";
import AppShell from "../../components/AppShell.vue";
import AppIcon from "../../components/AppIcon.vue";
import HelpButton from "../../components/HelpButton.vue";
import StorageAreaSettings from "../../components/StorageAreaSettings.vue";
import AsyncState from "../../components/AsyncState.vue";
import { errorText, toast, usePage } from "../../composables/page";
import { request } from "../../services/http";
import { useSession } from "../../stores/session";
import { warehouses, warehouse } from "../../domain/warehouse";
import { validSettingInteger } from "../../domain/forms";
import type { EntityWarehouse, Warehouse } from "../../domain/types";
type WarehouseForm = {
  id?: string;
  version?: number;
  warehouseType: Warehouse;
  warehouseName: string;
  warehouseCode: string;
  enabled: boolean;
};
onBackPress(usePageHelp());
const session = useSession(),
  mode = ref<"policy" | "warehouses">("warehouses");
const minutes = ref(""),
  areaWarehouse = ref<EntityWarehouse>(),
  edit = ref<WarehouseForm>(),
  busy = ref(false),
  message = ref("");
const title = computed(() =>
  mode.value === "policy"
    ? "回退时限"
    : edit.value
      ? edit.value.id
        ? "编辑仓库"
        : "新增仓库"
      : "仓库管理",
);
onLoad((q) => {
  mode.value = q?.view === "policy" ? "policy" : "warehouses";
});
const { error, loading, refresh } = usePage(async () => {
  if (!session.context?.capabilities.factoryManage || session.statisticsOnly)
    throw new Error("当前账号没有本厂管理权限");
  if (mode.value === "policy") {
    const policy = await request<{ directVoidMinutes: number }>(
      "/inout/factory-policy",
      { data: { factoryId: session.factoryId } },
    );
    minutes.value = String(policy.directVoidMinutes);
  }
});
function open(w?: EntityWarehouse & { version?: number }) {
  message.value = "";
  edit.value = w
    ? {
        id: w.id,
        version: w.version,
        warehouseType: w.warehouseType,
        warehouseName: w.warehouseName,
        warehouseCode: w.warehouseCode,
        enabled: Number(w.enabled) === 1,
      }
    : {
        warehouseType: "RAW_WOOD",
        warehouseCode: "",
        warehouseName: "",
        enabled: true,
      };
}
function toggleWarehouse(event: any) {
  if (edit.value) edit.value.enabled = Boolean(event.detail.value);
}
async function save() {
  if (busy.value || !session.context?.capabilities.factoryManage) return;
  busy.value = true;
  message.value = "";
  try {
    const factoryId = session.factoryId;
    if (mode.value === "policy") {
      if (!validSettingInteger(minutes.value))
        throw new Error("请填写非负整数分钟数（最多 9 位）");
      await request("/inout/factory-policy", {
        method: "PUT",
        data: { factoryId, directVoidMinutes: Number(minutes.value) },
        write: true,
      });
    } else if (edit.value) {
      const data = edit.value;
      if (!data.warehouseName.trim() || !data.warehouseCode.trim())
        throw new Error("请填写仓库名称和编码");
      await request("/inout/warehouses", {
        method: data.id ? "PUT" : "POST",
        data: { ...data, factoryId },
        write: true,
      });
      edit.value = undefined;
    }
    await refresh();
    toast("已保存");
  } catch (e) {
    message.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <AppShell
    :title="title"
    :subtitle="session.factory?.factoryName"
    back
    :nav="false"
  >
    <AsyncState :loading="loading" :error="error" @retry="refresh">
      <template v-if="mode === 'policy'"
        ><view class="panel"
          ><view class="form-heading help-heading">
            <text>操作员直接作废时限</text>
            <HelpButton
              title="直接作废时限说明"
              content="从单据实际提交时间起算。超时作废须填写理由并提交审批。"
            />
          </view>
          <text class="field-label">可直接回退的分钟数</text
          ><input
            v-model="minutes"
            type="text"
            inputmode="numeric"
            :maxlength="-1"
            class="input-box"
            aria-label="可直接回退的分钟数" /></view
      ></template>
      <StorageAreaSettings v-else-if="areaWarehouse" :warehouse="areaWarehouse" @close="areaWarehouse = undefined" />
      <template v-else-if="edit"
        ><view class="panel">
          <view class="field"
            ><text class="field-label">仓库名称</text
            ><input
              v-model="edit.warehouseName"
              class="input-box"
              maxlength="100"
              placeholder="如 成品三仓"
          /></view>
          <view class="field"
            ><text class="field-label">仓库编码</text
            ><input
              v-model="edit.warehouseCode"
              class="input-box"
              maxlength="32"
              placeholder="如 DR-03"
          /></view>
          <view class="field"
            ><text class="field-label">库类</text
            ><picker
              :range="warehouses"
              range-key="name"
              :value="
                warehouses.findIndex((w) => w.code === edit?.warehouseType)
              "
              @change="
                edit.warehouseType =
                  warehouses[Number($event.detail.value)].code
              "
              ><view class="input-box">{{
                warehouse(edit.warehouseType).name
              }}</view></picker
            ></view
          >
          <view class="detail-row"
            ><text>启用</text
            ><switch :checked="edit.enabled" @change="toggleWarehouse"
          /></view> </view
      ></template>
      <template v-else
        ><view class="section-heading"
          ><text>{{ session.locations.length }} 个实体仓</text
          ><button class="link" @click="open()">新增仓库</button></view
        >
        <view class="panel"
          ><view v-for="w in session.locations" :key="w.id"><button
            class="record-card"
            @click="open(w)"
          >
            <view class="row"
              ><view class="row-start"
                ><AppIcon :name="w.warehouseType" /><view
                  ><b>{{ w.warehouseName }}</b
                  ><view class="subtext"
                    >{{ warehouse(w.warehouseType).name }} ·
                    {{ w.warehouseCode }}</view
                  ></view
                ></view
              ><text class="tag" :class="{ gray: !Number(w.enabled) }">{{
                Number(w.enabled) ? "启用" : "停用"
              }}</text></view
            >
          </button>
          <button class="link" @click="areaWarehouse = w">
            管理{{ w.warehouseName }}存放区域
          </button>
          </view></view
        >
      </template>
      <view v-if="message" class="error-box">{{ message }}</view>
      <view v-if="mode === 'policy' || edit" class="button-row"
        ><button
          v-if="edit"
          class="secondary"
          :disabled="busy"
          @click="edit = undefined"
        >
          取消</button
        ><button class="primary" :disabled="busy" :loading="busy" @click="save">
          保存
        </button></view
      >
    </AsyncState>
  </AppShell>
</template>
