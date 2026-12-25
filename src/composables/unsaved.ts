import { onMounted, onUnmounted, watch, type Ref } from "vue";
import { onBackPress } from "@dcloudio/uni-app";
import { confirm } from "./page";
import { usePageHelp } from "./page-help";

// #ifdef H5
// Only a user-supplied hash has no router state. Keep its identity until the
// destination form mounts. Back/Forward visits already carry their own state.
let manualHash: string | undefined;
export function rememberManualHash(event: PopStateEvent) {
  manualHash = event.state == null ? window.location.hash : undefined;
}
// #endif

/** A form's inputs remain in memory until it is saved or leaving is explicitly confirmed. */
export function useUnsavedExit(
  dirty: Ref<boolean>,
  busy: Ref<boolean>,
  options: { route?: boolean } = {},
) {
  let accepted = false;
  let asking = false;
  async function allowLeave(): Promise<boolean> {
    if (accepted) return true;
    if (busy.value || asking) return false;
    if (!dirty.value) return true;
    asking = true;
    try {
      accepted = await confirm(
        "放弃未保存内容？",
        "当前填写内容尚未提交，离开将丢失本次输入。请选择取消继续填写，或确认放弃。",
      );
      return accepted;
    } finally {
      asking = false;
    }
  }
  function saved() {
    accepted = true;
  }
  function reset() {
    accepted = false;
  }
  watch(dirty, (value, previous) => {
    if (value && !previous) reset();
  });
  // #ifdef H5
  let removeGuard: (() => void) | undefined;
  let router: any;
  let routePath = "";
  // A manual hash change creates a new browser entry without a router state.
  // Vue Router 4.4 initializes it via replace(), copying the old position.
  // A cancelled Back would then have delta=0 and traverse backward a second time.
  const alignHashPosition = () => {
    const state = router?.options.history.state;
    const current = router?.currentRoute.value.fullPath;
    if (
      !manualHash || manualHash !== window.location.hash ||
      manualHash !== "#" + current || !state?.replaced ||
      state.current !== current || !Number.isInteger(state.position) ||
      window.history.state?.position !== state.position
    ) return;
    manualHash = undefined;
    const position = state.position + 1;
    window.history.replaceState({ ...window.history.state, position }, "");
    state.position = position;
  };
  const beforeUnload = (event: BeforeUnloadEvent) => {
    if (!accepted && (dirty.value || busy.value)) {
      event.preventDefault();
      event.returnValue = "";
    }
  };
  onMounted(() => {
    if (options.route === false) return;
    router = (getApp() as any).$router;
    routePath = router?.currentRoute.value.path || "";
    alignHashPosition();
    removeGuard = router?.beforeEach(
      async (
        to: { fullPath: string },
        from: { path: string; fullPath: string },
      ) => {
        if (from.path !== routePath || to.fullPath === from.fullPath)
          return true;
        return allowLeave();
      },
    );
    window.addEventListener("beforeunload", beforeUnload);
  });
  onUnmounted(() => {
    removeGuard?.();
    window.removeEventListener("beforeunload", beforeUnload);
  });
  // #endif
  return {
    allowLeave,
    saved,
    reset,
    get accepted() {
      return accepted;
    },
  };
}
export function useGuardedBack(
  exit: ReturnType<typeof useUnsavedExit>,
  dirty: Ref<boolean>,
  busy: Ref<boolean>,
  modal?: { isOpen: () => boolean; close: () => Promise<void> },
) {
  const closeHelp = usePageHelp();
  async function back() {
    if (busy.value) return;
    if (modal?.isOpen()) {
      await modal.close();
      return;
    }
    if (!(await exit.allowLeave())) return;
    if (getCurrentPages().length > 1) uni.navigateBack();
    else uni.redirectTo({ url: "/pages/home/index" });
  }
  onBackPress(() => {
    if (closeHelp()) return true;
    if (exit.accepted) return false;
    if (busy.value) return true;
    if (modal?.isOpen() || dirty.value) {
      back();
      return true;
    }
    return false;
  });
  return back;
}
