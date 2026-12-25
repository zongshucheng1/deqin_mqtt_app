<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import HelpButton from "./HelpButton.vue";
import { warehouses } from "../domain/warehouse";
import { request } from "../services/http";
import { useSession } from "../stores/session";
import { errorText, toast, confirm } from "../composables/page";
import type { Direction, Warehouse, Member } from "../domain/types";
const props = defineProps<{ member: Member }>();
const session = useSession(),
  factory = session.factoryId,
  userId = props.member.userId;
const keys = ref<string[]>([]),
  scope = ref(""),
  grants = ref<{ warehouseId?: string; actionCode: string; effect: string }[]>(
    [],
  ),
  ready = ref(false),
  busy = ref(false),
  error = ref("");
const positions = warehouses.flatMap((w) =>
  (["IN", "OUT"] as const).map((direction) => ({
    key: w.code + "/" + direction,
    warehouseType: w.code,
    direction,
    name: w.short + (direction === "IN" ? "入库" : "出库"),
  })),
);
const actions = [
  ["STOCK", "查看库存"],
  ["HISTORY", "查看流水"],
  ["OUT", "出库"],
  ["VOID_IN", "入库作废"],
  ["VOID_OUT", "出库作废"],
  ["APPROVE", "作废审批"],
  ["EXPORT", "导出"],
  ["PRINT", "打印中心"],
  ["REPRINT", "补打"],
  ["SHIFT", "交接班"],
];
const effects = [
  { code: "RESET", name: "继承" },
  { code: "ALLOW", name: "允许" },
  { code: "DENY", name: "禁止" },
];
const scopes = computed(() => [
  { id: "", warehouseName: "全厂" },
  ...session.locations,
]);
function effect(action: string) {
  return (
    grants.value.find(
      (g) => (g.warehouseId || "") === scope.value && g.actionCode === action,
    )?.effect || "RESET"
  );
}
async function load() {
  ready.value = false;
  error.value = "";
  try {
    const [p, g] = await Promise.all([
      request<{ warehouseType: Warehouse; direction: Direction }[]>(
        "/inout/warehouse-accounts",
        { data: { factoryId: factory, userId } },
      ),
      request<typeof grants.value>("/inout/scope-grants", {
        data: { factoryId: factory, userId },
      }),
    ]);
    keys.value = p.map((x) => x.warehouseType + "/" + x.direction);
    grants.value = g;
    ready.value = true;
  } catch (e) {
    error.value = errorText(e);
  }
}
onMounted(load);
async function save(action?: string, index?: number) {
  if (
    !ready.value ||
    busy.value ||
    session.factoryId !== factory ||
    !session.context?.capabilities.factoryManage
  )
    return;
  const setting = index === undefined ? undefined : effects[index];
  const scopeId = scope.value;
  busy.value = true;
  try {
    if (action && setting) {
      if (!actions.some(([code]) => code === action) || effect(action) === setting.code) return;
      const name = actions.find((x) => x[0] === action)?.[1];
      if (
        !(await confirm(
          "确认变更授权",
          [
            props.member.nickName || props.member.username,
            scopes.value.find((s) => s.id === scopeId)?.warehouseName,
            name,
            setting.name,
          ].join(" · "),
        ))
      )
        return;
      await request("/inout/scope-grants", {
        method: "PUT",
        data: {
          factoryId: factory,
          userId,
          warehouseId: scopeId || null,
          actionCode: action,
          effect: setting.code,
        },
        write: true,
      });
    } else {
      if (
        !(await confirm(
          "保存岗位",
          "将按所选库类和方向更新 " +
            (props.member.nickName || props.member.username) +
            " 的作业岗位。",
        ))
      )
        return;
      await request("/inout/warehouse-accounts", {
        method: "PUT",
        data: {
          factoryId: factory,
          userId,
          positions: positions
            .filter((p) => keys.value.includes(p.key))
            .map((p) => ({
              warehouseType: p.warehouseType,
              direction: p.direction,
            })),
        },
        write: true,
      });
    }
    await load();
    toast("已保存");
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <view class="access"
    ><view class="form-heading help-heading">
      <text>作业岗位</text>
      <HelpButton v-if="ready" title="入库岗位权限说明" content="入库岗可在同库别的所有启用仓入库，不能单独修改某个仓的入库权。" />
    </view>
    <view v-if="error" class="error-box"
      >{{ error }}<button class="link" @click="load">重新读取</button></view
    >
    <template v-if="ready">
      <checkbox-group class="posts" @change="keys = $event.detail.value"
        ><label v-for="p in positions" :key="p.key"
          ><checkbox
            :checked="keys.includes(p.key)"
            :value="p.key"
            :disabled="busy"
          />{{ p.name }}</label
        ></checkbox-group
      >
      <button class="secondary" :disabled="busy" @click="save()">
        保存岗位
      </button>
      <view class="form-heading">仓库权限</view
      ><picker
        :range="scopes"
        range-key="warehouseName"
        :disabled="busy"
        @change="scope = scopes[Number($event.detail.value)]?.id || ''"
        ><view class="input-box">{{
          scopes.find((w) => w.id === scope)?.warehouseName
        }}</view></picker
      >
      <view v-for="a in actions" :key="a[0]" class="detail-row"
        ><text>{{ a[1] }}</text
        ><picker
          :disabled="busy"
          :range="effects"
          range-key="name"
          :value="effects.findIndex((e) => e.code === effect(a[0]))"
          @change="save(a[0], Number($event.detail.value))"
          ><view
            >{{ effects.find((e) => e.code === effect(a[0]))?.name }}　⌄</view
          ></picker
        ></view
      ></template
    >
  </view>
</template>
<style scoped>
.access {
  margin-top: 12px;
  border-top: 1px solid #294355;
  padding: 14px 0;
}
.posts {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  font-size: 13px;
  margin-bottom: 12px;
}
.form-heading {
  margin-top: 12px;
}
</style>
