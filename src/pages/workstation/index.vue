<script setup lang="ts">
import { computed, ref } from "vue";
import { onShow } from "@dcloudio/uni-app";
import AppArrow from "../../components/AppArrow.vue";
import AppShell from "../../components/AppShell.vue";
import AsyncState from "../../components/AsyncState.vue";
import { errorText } from "../../composables/page";
import { warehouses } from "../../domain/warehouse";
import { handoverDirections, occupiedPost } from "../../domain/production";
import { api } from "../../services/api";
import { go } from "../../composables/page";
import type { Warehouse, Direction } from "../../domain/types";
import { sessionToken } from "../../services/session-token";
import { useSession } from "../../stores/session";

const session = useSession();
const kind = ref<Warehouse>(),
  conflict = ref<ReturnType<typeof occupiedPost>>(),
  checking = ref(false),
  direction = ref<Direction>("IN");
const loading = ref(true),
  error = ref("");
const posts = computed(() =>
  warehouses.flatMap((w) =>
    (["IN", "OUT"] as const)
      .filter((dir) =>
        session.workstations.some(
          (s) => s.warehouse === w.code && s.direction === dir,
        ),
      )
      .map((dir) => ({
        code: w.code,
        direction: dir,
        name: w.short + (dir === "IN" ? "入库岗" : "出库岗"),
      })),
  ),
);
const postName = computed(
  () =>
    posts.value.find(
      (p) => p.code === kind.value && p.direction === direction.value,
    )?.name,
);
const choice = computed(() =>
  session.workstations.find(
    (s) =>
      s.warehouse === kind.value &&
      s.direction === direction.value,
  ),
);

function pickPost(warehouse?: Warehouse, dir: Direction = "IN") {
  direction.value = dir;
  kind.value = warehouse;
  conflict.value = undefined;
}
async function load() {
  error.value = "";
  loading.value = true;
  try {
    if (!sessionToken.get()) {
      uni.reLaunch({ url: "/pages/login/index" });
      return;
    }
    await session.load();
    if (session.statisticsOnly || !session.workstations.length) {
      uni.reLaunch({ url: "/pages/home/index" });
      return;
    }
    pickPost(
      session.workstation?.warehouse ||
        (posts.value.length === 1 ? posts.value[0].code : undefined),
      session.workstation?.direction || posts.value[0]?.direction,
    );
  } catch (e) {
    error.value = errorText(e);
  } finally {
    loading.value = false;
  }
}
async function switchFactory(index: number) {
  const factory = session.context?.factories[index];
  if (factory && factory.factoryId !== session.factoryId) {
    session.selectFactory(factory.factoryId);
    await load();
  }
}
async function enter() {
  const post = choice.value, scope = session.currentScope();
  if (!post || checking.value) return;
  checking.value = true;
  try {
    const canShift = session.locations.some(w => handoverDirections(w, post).length);
    const current = canShift ? await api.stationDuty(post.warehouse, post.direction) : await api.stationDuty();
    if (scope !== session.currentScope() || choice.value !== post) return;
    conflict.value = current.multiPostAllowed ? undefined : occupiedPost(current, post.warehouse, post.direction);
    if (conflict.value) return;
    session.startWork(post);
    uni.reLaunch({ url: "/pages/home/index" });
  } catch (e) {
    error.value = errorText(e);
  } finally {
    checking.value = false;
  }
}
onShow(load);
</script>
<template>
  <AppShell title="选择上班岗位" :nav="false" :back="true">
    <AsyncState :loading="loading" :error="error" @retry="load">
      <view class="panel">
        <view class="field">
          <text class="field-label">工厂</text>
          <picker
            v-if="(session.context?.factories.length || 0) > 1"
            :range="session.context!.factories"
            range-key="factoryName"
            :value="
              session.context!.factories.findIndex(
                (f) => f.factoryId === session.factoryId,
              )
            "
            aria-label="切换工厂"
            @change="switchFactory(Number($event.detail.value))"
          >
            <view class="input-box picker-value"
              >{{ session.factory?.factoryName }}<AppArrow
            /></view>
          </picker>
          <text v-else>{{ session.factory?.factoryName }}</text>
        </view>
        <view class="field">
          <text class="field-label">上班岗位</text>
          <picker
            v-if="posts.length > 1"
            :range="posts"
            range-key="name"
            aria-label="上班岗位"
            :value="
              Math.max(
                0,
                posts.findIndex(
                  (p) => p.code === kind && p.direction === direction,
                ),
              )
            "
            @change="
              pickPost(
                posts[Number($event.detail.value)]?.code,
                posts[Number($event.detail.value)]?.direction,
              )
            "
          >
            <view class="input-box picker-value"
              >{{ postName || "请选择上班岗位" }}<AppArrow
            /></view>
          </picker>
          <text v-else>{{ postName }}</text>
        </view>
        <view v-if="conflict" class="notice amber">
          当前账号仍在{{ conflict.label }}，切换岗位前请先下班。
          <button class="link" @click="go('handover', 'warehouse=' + conflict.warehouse + '&direction=' + conflict.direction)">前往原岗位</button>
        </view>
      </view>
      <button class="primary" :disabled="!choice || checking" @click="enter">
        进入工作台
      </button>
    </AsyncState>
    <button class="link" @click="session.logout()">退出登录</button>
  </AppShell>
</template>
