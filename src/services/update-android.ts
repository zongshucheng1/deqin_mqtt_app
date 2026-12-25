import { watch } from "vue";
import { appUpdate, appUpdateActivity } from "@/uni_modules/deqin-host";
import manifest from "../manifest.json";
import { useSession } from "../stores/session";
import { deployment, deploymentRevision } from "./deployment";
import { sessionToken } from "./session-token";
import { initializeUpdates, update, updates } from "./app-update";
import type { Offer } from "../domain/app-update";

const stateKey = "dq.android.update.v1";
async function bridge<T>(command: object): Promise<T> {
  const data = JSON.parse(await appUpdate(JSON.stringify(command)));
  if (!data || data.failed) throw new Error("更新服务或本机校验失败");
  return data as T;
}

function resourceVersion() {
  // This manifest is compiled into the currently executing resource bundle, not the native APK.
  return new Promise<number>((resolve) => {
    const timer = setTimeout(() => resolve(manifest.versionCode), 800);
    plus.runtime.getProperty(manifest.appid, (widget) => {
      clearTimeout(timer);
      const build = Number(widget.versionCode);
      resolve(Number.isSafeInteger(build) && build > 0 ? build : manifest.versionCode);
    });
  });
}

/** The business token goes only to the selected business server. The update service receives an opaque ticket. */
async function trialTicket(installId: string, factoryId: string) {
  const token = sessionToken.get();
  if (!factoryId || !token) return;
  const config = deployment();
  return new Promise<string | false | undefined>(resolve => {
    uni.request({
      method: "POST",
      url: config.apiBaseUrl + "/inout/app-update/trial-ticket",
      timeout: 2500,
      data: { installId, factoryId },
      header: { clientid: config.clientId, Authorization: "Bearer " + token },
      success: response => {
        const body = response.data as { code?: number; data?: { ticket?: string } };
        if ([403, 404].includes(response.statusCode) || [403, 404].includes(Number(body?.code))) {
          resolve(false);
          return;
        }
        resolve(response.statusCode === 200 && Number(body?.code) === 200 && typeof body?.data?.ticket === "string"
          ? body.data.ticket : undefined);
      },
      fail: () => resolve(undefined),
    });
  });
}

export function setupAndroidUpdates() {
  if (uni.getSystemInfoSync().platform !== "android") return;
  // 即使初始化中断，也让 Android 用户能在「我的」查看原因。
  update.unavailableReason = "更新服务启动失败，请重新打开应用或联系管理员。";
  if (deployment().profile !== "production") {
    update.unavailableReason = "当前是调试版本。请安装正式版 Android 应用后检查更新。";
    return;
  }
  if (typeof __DEQIN_UPDATE__ === "undefined" || !__DEQIN_UPDATE__.publicKey) {
    update.unavailableReason = "此安装包缺少更新验签公钥。请联系管理员配置公钥并重新打包安装。";
    return;
  }
  const { baseUrl, publicKey, runtimeTag, nativeFingerprint } = __DEQIN_UPDATE__;
  if (!baseUrl?.startsWith("https://")) {
    update.unavailableReason = "此安装包的更新服务地址无效，请联系管理员。";
    return;
  }
  if (typeof plus === "undefined" || plus.runtime?.appid !== manifest.appid) {
    update.unavailableReason = "当前运行环境与正式应用不匹配，请安装正式版 Android 应用。";
    return;
  }
  const session = useSession();
  const releaseCommand = (offer: Offer) => ({
    publicKey, manifest: offer.manifest, signature: offer.signature,
  });
  // A cached selection only helps request a fresh server-authorized ticket during cold start.
  const selectionKey = "dq.android.update.factory";
  let booting = true;
  let unavailable: { scope: string; until: number } | undefined;
  function scope() {
    return JSON.stringify([deploymentRevision(), session.currentScope(), !!sessionToken.get()]);
  }
  initializeUpdates({
    async info() {
      const native = await bridge<{ installId: string; packageName: string; apkCode: number }>({ op: "info" });
      if (native.packageName !== "com.deqin.inout" || !/^[a-f0-9]{64}$/.test(native.installId) ||
          !Number.isInteger(native.apkCode) || !runtimeTag || !nativeFingerprint)
        throw new Error("不是受支持的正式安装包");
      return { ...native, appId: manifest.appid, resourceCode: await resourceVersion(), runtimeTag, nativeFingerprint };
    },
    read: () => uni.getStorageSync(stateKey) || undefined,
    save: value => uni.setStorageSync(stateKey, value),
    scope,
    routes: () => getCurrentPages().map(page => page.route || ""),
    async ticket(app) {
      const start = scope();
      if (unavailable?.scope === start && unavailable.until > Date.now()) return;
      const selected = session.currentScope() && session.factoryId;
      const last = booting ? uni.getStorageSync(selectionKey) : undefined;
      const factory = selected || (last?.base === deployment().apiBaseUrl ? last.factory : "");
      const ticket = await trialTicket(app.installId, factory);
      // A deployment without trial credentials must not receive a 403 every five minutes.
      // Never cache a positive authorization across confirmations or session changes.
      if (ticket === false && scope() === start)
        unavailable = { scope: start, until: Date.now() + 60 * 60 * 1000 };
      return ticket || undefined;
    },
    async post(action, body) {
      const response = await bridge<{ code: number; data?: unknown }>({ op: "post", baseUrl, action, body });
      if (Number(response.code) !== 200) throw new Error("更新服务暂不可用");
      return response.data;
    },
    async verify(offer) {
      await bridge({ op: "signature", ...releaseCommand(offer) });
    },
    stage: (offer, allowDownload) => bridge({
      op: "stage", ...releaseCommand(offer), ...(allowDownload ? { url: offer.url } : {}),
    }),
    install: file => new Promise((resolve, reject) =>
      plus.runtime.install(file, { force: false }, () => resolve(), () => reject(new Error("安装失败")))),
    restart: () => plus.runtime.restart(),
    launch: (action, hash) => appUpdateActivity(action, hash),
    confirm: content => new Promise(resolve => uni.showModal({
      title: "立即更新", content, confirmText: "更新", cancelText: "稍后",
      success: result => resolve(result.confirm), fail: () => resolve(false),
    })),
  });
  watch(() => session.currentScope(), value => {
    if (value) {
      booting = false;
      uni.setStorageSync(selectionKey, { factory: session.factoryId, base: deployment().apiBaseUrl });
    } else if (!sessionToken.get()) {
      booting = false;
      unavailable = undefined;
      uni.removeStorageSync(selectionKey);
    } else {
      // The session is reloading. Invalidate any old confirmation immediately,
      // but wait for the selected factory before fetching its trial policy.
      updates()?.sessionChanged(false);
      return;
    }
    updates()?.sessionChanged();
  }, { flush: "sync" });
  let connected: boolean | undefined;
  uni.onNetworkStatusChange(({ isConnected }) => {
    if (isConnected && !connected) updates()?.requestCheck();
    connected = isConnected;
  });
}
