// #ifdef APP-PLUS
import {
  configureFromServer,
  startHost,
  stopHost,
  getHostStatus,
  clearHostCredentials,
  requestHostPermissions,
  getSessionToken,
  setSessionToken,
  clearSessionToken,
  stopDevicePrinting,
} from "@/uni_modules/deqin-host";
// #endif
import { endpoint } from "./http";
import { deployment } from "./deployment";
import {
  createSessionTokenStore,
  createKeychainSessionPort,
  installSessionTokenStore,
  uniSessionStorage,
  sessionToken,
} from "./session-token";

export function initializeSessionStorage() {
  // #ifdef APP-PLUS
  const platform = uni.getSystemInfoSync().platform;
  const bridge = { get: getSessionToken, set: setSessionToken, clear: clearSessionToken };
  installSessionTokenStore(
    createSessionTokenStore(
      platform === "android" || platform === "ios"
        ? platform
        : "unsupported",
      uniSessionStorage,
      platform === "ios" ? createKeychainSessionPort(bridge) : bridge,
    ),
  );
  // #endif
}
export interface HostStatus {
  supported: boolean;
  running?: boolean;
  started?: boolean;
  state?: string;
  reason?: string;
  bootId?: string;
  lastError?: string;
  needsResume?: boolean;
  binding?: {
    configured: boolean;
    hostId?: string;
    factoryId?: string;
    deviceStreams: {
      ruleId: string;
      deviceId: string;
      streamId: string;
      warehouse: string;
      verified: boolean;
      stateStatus?: string;
      requiresBaseline?: boolean;
      lastMessageAtMs?: string;
    }[];
    printerIds: string[];
  };
  connection?: {
    backend: string;
    mqtt: string;
    lastHeartbeatAtMs?: string;
    lastServerContactAtMs?: string;
    lastMessageAtMs?: string;
  };
  evidence?: {
    pendingEventCount?: number | null;
    unsettledPrintCount?: number | null;
    countsAvailable: boolean;
    scope: "LOCAL_EVIDENCE_CURRENT_BINDING";
  };
  leases?: {
    resourceType: string;
    resourceKey: string;
    status: string;
    expiresAtMs?: string;
    observedAtMs?: string;
    errorCode?: string;
  }[];
  faults?: {
    scope: string;
    code: string;
    occurredAtMs: string;
    resourceKey?: string;
  }[];
}
function unsupported(): HostStatus {
  return {
    supported: false,
    running: false,
    reason:
      "当前平台不支持持续采集，请在已安装原生模块的Android固定主机上操作。",
  };
}
/** Stop any worker left by a previous installation without clearing its evidence. */
export function stopLegacyPrinting() {
  // #ifdef APP-PLUS
  return JSON.parse(stopDevicePrinting());
  // #endif
}
function nativeReason(reason?: string) {
  if (!reason) return undefined;
  return (
    (
      {
        FOREGROUND_ACTIVITY_REQUIRED: "请保持APP前台后启动固定主机",
        NOTIFICATION_PERMISSION_REQUIRED: "请允许出入库固定主机通知",
        ENABLE_NOTIFICATIONS_IN_SYSTEM_SETTINGS:
          "通知权限已被拒绝，请到系统设置中开启固定主机通知",
        HOST_NOT_CONFIGURED: "请先配置当前授权固定主机",
        CONNECTED_DEVICE_ROLE_NOT_CONFIRMED:
          "请先确认当前终端作为现场固定设备执行主机",
      } as Record<string, string>
    )[reason] || reason
  );
}
function parsed(value: string): HostStatus {
  try {
    const result = JSON.parse(value) as HostStatus;
    if (result.running === undefined && result.state)
      result.running = ["RUNNING", "STARTING", "CONNECTING"].includes(
        result.state,
      );
    result.reason = nativeReason(result.reason);
    return result;
  } catch {
    throw new Error("原生模块返回异常，请检查插件版本");
  }
}
export const nativeHost = {
  status(): HostStatus {
    // #ifdef APP-PLUS
    if (uni.getSystemInfoSync().platform !== "android") return unsupported();
    return parsed(getHostStatus());
    // #endif
    // #ifndef APP-PLUS
    return unsupported();
    // #endif
  },
  async configure(hostId: string, factoryId: string): Promise<HostStatus> {
    // #ifdef APP-PLUS
    if (uni.getSystemInfoSync().platform !== "android") return unsupported();
    return parsed(
      await configureFromServer(
        endpoint(),
        sessionToken.get(),
        hostId,
        factoryId,
        deployment().clientId,
      ),
    );
    // #endif
    // #ifndef APP-PLUS
    return unsupported();
    // #endif
  },
  async start(): Promise<HostStatus> {
    // #ifdef APP-PLUS
    if (uni.getSystemInfoSync().platform !== "android") return unsupported();
    const permission = JSON.parse(await requestHostPermissions()) as {
      granted: boolean;
      reason?: string;
    };
    if (!permission.granted)
      return {
        supported: true,
        started: false,
        running: false,
        reason:
          nativeReason(permission.reason) ||
          "请允许出入库固定主机通知；若已永久拒绝，请到系统设置中开启通知权限。",
      };
    return parsed(startHost());
    // #endif
    // #ifndef APP-PLUS
    return unsupported();
    // #endif
  },
  stop(): HostStatus {
    // #ifdef APP-PLUS
    if (uni.getSystemInfoSync().platform !== "android") return unsupported();
    return parsed(stopHost());
    // #endif
    // #ifndef APP-PLUS
    return unsupported();
    // #endif
  },
  clear() {
    // #ifdef APP-PLUS
    clearHostCredentials();
    // #endif
  },
};
