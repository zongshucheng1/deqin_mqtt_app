<script setup lang="ts">
import { onLaunch } from "@dcloudio/uni-app";
// #ifdef APP-PLUS
import { onHide, onShow } from "@dcloudio/uni-app";
import { updates } from "./services/app-update";
import { setupAndroidUpdates } from "./services/update-android";
onShow(() => updates()?.show());
onHide(() => updates()?.hide());
// #endif
import { useSession } from "./stores/session";
import { initializeSessionStorage, nativeHost, stopLegacyPrinting } from "./services/native";
import { sessionToken } from "./services/session-token";
import {
  initializeDeploymentSession,
  recordDeploymentStartupError,
} from "./services/deployment";
// #ifdef H5
import { rememberManualHash } from "./composables/unsaved";
// #endif
onLaunch(() => {
  // #ifdef H5
  window.addEventListener("popstate", rememberManualHash, { passive: true });
  // #endif
  try {
    initializeSessionStorage();
    // A previous app build may have left the phone's print worker running.
    // Stop it without deleting its durable submission evidence.
    stopLegacyPrinting();
    const previousHost = nativeHost.status();
    if (previousHost.binding?.printerIds?.length) nativeHost.stop();
    initializeDeploymentSession({
      get: (key) => uni.getStorageSync(key),
      set: (key, value) => uni.setStorageSync(key, value),
      remove: (key) => uni.removeStorageSync(key),
      clearSession: () => sessionToken.clear(),
      // Native evidence is partitioned by API/factory/host; clearing credentials
      // stops the previous deployment without deleting or importing its evidence.
      stopHost: () => {
        stopLegacyPrinting();
        nativeHost.stop();
        nativeHost.clear();
      },
    });
    useSession().restore();
    // #ifdef APP-PLUS
    try { setupAndroidUpdates(); } catch { /* An unavailable updater must not interrupt business login. */ }
    // #endif
  } catch (error) {
    recordDeploymentStartupError(
      error instanceof Error ? error.message : "应用初始化失败，请联系管理员",
    );
  }
});
</script>
<style lang="scss">
@import "./styles/theme.scss";
</style>
