<script setup lang="ts">
import { computed, inject, onBeforeUnmount, shallowRef } from "vue";
import { activeHelpKey } from "../composables/page-help";
import AppIcon from "./AppIcon.vue";

const props = defineProps<{ title: string; content?: string | string[] }>();
const paragraphs = computed(() =>
  Array.isArray(props.content) ? props.content : props.content ? [props.content] : [],
);
const active = inject(activeHelpKey, shallowRef<symbol>());
const id = Symbol();
const open = computed(() => active.value === id);
function show() {
  active.value = id;
}
function close() {
  if (open.value) active.value = undefined;
}
onBeforeUnmount(close);
</script>

<template>
  <button
    class="help-button"
    :aria-label="'查看' + title"
    aria-haspopup="dialog"
    :aria-expanded="open"
    @click.stop="show"
  >
    <AppIcon name="circle-help" :size="19" color="#33dfff" aria-hidden="true" />
  </button>
  <view v-if="open" class="modal-mask help-mask" @click.stop="close" @touchmove.stop.prevent>
    <view class="modal help-dialog" role="dialog" :aria-label="title" aria-modal="true" @click.stop>
      <view class="modal-title help-title">
        <text>{{ title }}</text>
        <button class="help-close" :aria-label="'关闭' + title" @click.stop="close">
          <AppIcon name="close" :size="20" color="#a0c5d9" aria-hidden="true" />
        </button>
      </view>
      <scroll-view scroll-y class="help-body" @touchmove.stop>
        <slot>
          <view v-for="(paragraph, index) in paragraphs" :key="index" class="help-paragraph">{{ paragraph }}</view>
        </slot>
      </scroll-view>
      <button class="primary help-ok" @click.stop="close">我知道了</button>
    </view>
  </view>
</template>

<style scoped>
.help-button,
.help-close {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 44px;
  width: 44px;
  height: 44px;
  padding: 0;
  margin: -8px 0;
  background: transparent;
}
.help-button {
  justify-content: flex-start;
  padding-left: 8px;
}
.help-mask {
  z-index: 100;
  background: rgba(0, 6, 14, 0.68);
  color: #e9f7ff;
  text-align: left;
  font-weight: 400;
  white-space: normal;
  line-height: 1.55;
}
.help-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.help-close {
  margin-right: -12px;
}
.help-body {
  max-height: 50vh;
  color: #c6e0ed;
  font-size: 14px;
  line-height: 1.8;
  overflow-wrap: anywhere;
}
.help-paragraph + .help-paragraph {
  margin-top: 12px;
}
.help-ok {
  width: 100%;
  margin-top: 20px;
}
</style>
