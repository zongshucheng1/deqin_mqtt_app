import { provide, shallowRef, type InjectionKey, type ShallowRef } from "vue";

export const activeHelpKey: InjectionKey<ShallowRef<symbol | undefined>> = Symbol("activeHelp");

// 每个页面独立记录当前弹框。系统返回时先关闭说明，避免同时退出表单或切换步骤。
export function usePageHelp() {
  const active = shallowRef<symbol>();
  provide(activeHelpKey, active);
  return function closeHelp() {
    if (!active.value) return false;
    active.value = undefined;
    return true;
  };
}
