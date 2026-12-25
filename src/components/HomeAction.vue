<script setup lang="ts">
import AppIcon from "./AppIcon.vue";
import AppArrow from "./AppArrow.vue";
defineEmits<{ (event: "click"): void }>();
defineProps<{
  icon: string;
  label: string;
  detail: string;
  warm?: boolean;
  primary?: boolean;
}>();
</script>
<template>
  <button
    class="home-action"
    :class="{ warm, primary: primary }"
    @click="$emit('click')"
  >
    <view class="action-icon"
      ><AppIcon
        :name="icon"
        :color="
          primary
            ? warm
              ? '#33261c'
              : '#022c40'
            : warm
              ? '#ffbf76'
              : '#65e1f4'
        "
        :size="21" /></view
    ><view class="copy"
      ><b>{{ label }}</b
      ><small>{{ detail }}</small></view
    ><AppArrow
      class="action-arrow"
      direction="right"
      variant="plain"
      :color="primary ? (warm ? '#33261c' : '#022c40') : '#82bdd1'"
      :size="17"
    />
  </button>
</template>
<style scoped>
.home-action {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 51px;
  margin: 0 0 12px;
  padding: 9px 12px;
  border: 1px solid #17506b;
  background: #062c43;
  border-radius: 15px;
  color: #e9f7ff;
  text-align: left;
  line-height: 1.4;
}
.home-action:after {
  border: 0;
}
.action-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  background: #07394e;
  border: 1px solid #1a516b;
  width: 32px;
  height: 32px;
  border-radius: 9px;
  flex: none;
}
.copy {
  flex: 1;
  min-width: 0;
}
.copy b,
.copy small {
  display: block;
}
.copy b {
  font-size: 13px;
  font-weight: 600;
}
.copy small {
  font-size: 11px;
  color: #91b5cc;
  line-height: 1.5;
}
.warm .action-icon {
  background: #3c352c;
  border-color: #665039;
}
.home-action.primary {
  gap: 12px;
  padding: 13px 14px;
  background: #33dfff;
  color: #022c40;
  border: 0;
  border-radius: 12px;
  box-shadow: none;
}
.home-action.primary.warm {
  background: #ffbf76;
  color: #33261c;
}
.primary .action-icon {
  background: #001e3020;
  border-color: #001e3030;
}
.primary .copy b {
  font-size: 16px;
}
.primary .copy small {
  color: inherit;
}
</style>
