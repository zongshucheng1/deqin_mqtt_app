<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import { validSettingInteger } from "../domain/forms";
import type { EntityWarehouse, StorageArea } from "../domain/types";
import { confirm, errorText, toast } from "../composables/page";

const props = defineProps<{ warehouse: EntityWarehouse }>();
const emit = defineEmits<{ close: [] }>();
const session = useSession(), scope = session.currentScope();
const rows = ref<StorageArea[]>([]), busy = ref(false), error = ref("");
const draft = ref<{ original?: StorageArea; areaName: string; areaCode: string; sort: string; enabled: boolean }>();
function open(original?: StorageArea) {
  draft.value = {
    original, areaName: original?.areaName || "", areaCode: original?.areaCode || "",
    sort: String(original?.sortOrder ?? 0), enabled: !original || Number(original.enabled) === 1,
  };
  error.value = "";
}
async function run(action?: () => Promise<void>) {
  if (busy.value || scope !== session.currentScope() || !session.context?.capabilities.factoryManage) return;
  busy.value = true;
  error.value = "";
  try {
    if (action) await action();
    if (scope === session.currentScope()) rows.value = await api.storageAreas(props.warehouse.id);
  } catch (e) {
    error.value = errorText(e);
  } finally {
    busy.value = false;
  }
}
onMounted(() => run());
function toggle(event: Event) {
  if (draft.value) draft.value.enabled = (event as CustomEvent<{ value: boolean }>).detail.value;
}
function save() {
  const data = draft.value;
  if (!data) return;
  if (!data.areaCode.trim() || !data.areaName.trim() || !validSettingInteger(data.sort)) {
    error.value = "请填写区域名称、编码及非负整数排序值（最多 9 位）";
    return;
  }
  void run(async () => {
    await api.saveArea({
      id: data.original?.id, version: data.original?.version, warehouseId: props.warehouse.id,
      areaName: data.areaName.trim(), areaCode: data.areaCode.trim(), enabled: data.enabled, sortOrder: Number(data.sort),
    });
    draft.value = undefined;
    toast("存放区域已保存");
  });
}
async function remove(area: StorageArea) {
  if (!(await confirm("删除存放区域", "确认删除" + props.warehouse.warehouseName + "的“" + area.areaName + "”？有历史记录的区域可改为停用。"))) return;
  await run(async () => { await api.removeArea(area); toast("存放区域已删除"); });
}
</script>
<template>
  <view class="panel">
    <view class="row">
      <text class="form-heading">{{ warehouse.warehouseName }} · 存放区域</text>
      <button class="link" :disabled="busy" @click="emit('close')">返回仓库</button>
    </view>
    <template v-if="draft">
      <view class="field"><text class="field-label">区域名称</text>
        <input class="input-box" maxlength="100" v-model="draft.areaName" placeholder="如 北侧堆场" /></view>
      <view class="field"><text class="field-label">区域编码</text>
        <input class="input-box" maxlength="32" v-model="draft.areaCode" placeholder="如 A01" /></view>
      <view class="field"><text class="field-label">排序</text>
        <input class="input-box" type="text" inputmode="numeric" :maxlength="-1" v-model="draft.sort" /></view>
      <view class="detail-row"><text>启用</text><switch :checked="draft.enabled" @change="toggle" /></view>
      <view class="button-row">
        <button class="secondary" :disabled="busy" @click="draft = undefined">取消</button>
        <button class="primary" :disabled="busy" @click="save">保存区域</button>
      </view>
    </template>
    <template v-else>
      <view v-for="row in rows" :key="row.id" class="detail-row">
        <view>{{ row.areaName }}<view class="subtext">{{ row.areaCode }} · {{ Number(row.enabled) ? "启用" : "停用" }}</view></view>
        <button class="link" :disabled="busy" @click="open(row)">编辑</button>
        <button class="link" :disabled="busy" @click="remove(row)">删除</button>
      </view>
      <view class="subtext" v-if="!busy && !rows.length && !error">本仓未配置存放区域</view>
      <button class="secondary" :disabled="busy" @click="open()">新增区域</button>
    </template>
    <view v-if="error" class="error-box">{{ error }}<button class="link" :disabled="busy" @click="run()">重新读取</button></view>
  </view>
</template>
