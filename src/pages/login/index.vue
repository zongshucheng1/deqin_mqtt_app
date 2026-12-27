<script setup lang="ts">
import AppArrow from "../../components/AppArrow.vue";
import { ref, computed, onMounted, onUnmounted } from "vue";
import { onBackPress } from "@dcloudio/uni-app";
import { request } from "../../services/http";
import {
  backendAddressInfo,
  productionLanHost,
  deployment,
  currentDeploymentIdentity,
  deploymentStartupError,
} from "../../services/deployment";
import { discoveredTenants, type LoginTenant } from "../../domain/tenants";
import { useSession } from "../../stores/session";
import { errorText } from "../../composables/page";
import { useUnsavedExit } from "../../composables/unsaved";
import { sessionToken } from "../../services/session-token";
import { loginBackHandler } from "../../domain/login-back";
import { beforeLogin, startingUpdate } from "../../services/app-update";
import { installationLocked } from "../../services/update-gate";
let tenantsGeneration = 0,
  captchaGeneration = 0;
const username = ref(""),
  password = ref(""),
  code = ref(""),
  uuid = ref(""),
  captchaImage = ref(""),
  captchaEnabled = ref(false),
  captchaReady = ref(false),
  captchaLoading = ref(false),
  captchaError = ref(""),
  busy = ref(false),
  error = ref(""),
  secureError = ref(""),
  tenants = ref<LoginTenant[]>([]),
  tenantId = ref(""),
  tenantsLoading = ref(false),
  tenantsError = ref("");
const addressDialogOpen = ref(false);
const addressDraft = ref("");
const addressError = ref("");
let logoTaps: number[] = [];
function tapLogo() {
  if (busy.value || addressDialogOpen.value) return;
  const now = Date.now();
  logoTaps = logoTaps.filter(time => now - time <= 900);
  logoTaps.push(now);
  if (logoTaps.length < 4) return;
  logoTaps = [];
  try {
    addressDraft.value = backendAddressInfo().apiBaseUrl;
    addressError.value = "";
    addressDialogOpen.value = true;
  } catch (e) {
    error.value = errorText(e);
  }
}
function saveAddress() {
  try {
    useSession().switchBackendAddress(addressDraft.value);
    addressDialogOpen.value = false;
  } catch (e) {
    addressError.value = errorText(e);
  }
}
const dirty = computed(
  () => !!username.value || !!password.value || !!code.value,
);
const exit = useUnsavedExit(dirty, busy);
const tenantOptions = computed(() => [
  { tenantId: "", companyName: "请选择企业" },
  ...tenants.value,
]);
const selectedCompany = computed(
  () =>
    tenants.value.find((tenant) => tenant.tenantId === tenantId.value)
      ?.companyName,
);
const enterpriseSelectionKey = () =>
  "dq.companySelection:" + currentDeploymentIdentity();
const handleLoginBack = loginBackHandler({
  busy: () => busy.value,
  hasInput: () => dirty.value && !exit.accepted,
  allowExit: () => exit.allowLeave(),
  exit: () => {
    if (getCurrentPages().length > 1) uni.navigateBack();
    // #ifdef APP-PLUS
    else (globalThis as any).plus?.runtime?.quit();
    // #endif
  },
});
onBackPress(() => {
  if (installationLocked.value) return true;
  if (addressDialogOpen.value) {
    addressDialogOpen.value = false;
    return true;
  }
  return handleLoginBack();
});
onUnmounted(() => {
  tenantsGeneration++;
  captchaGeneration++;
});
async function loadTenants() {
  const generation = ++tenantsGeneration;
  const identity = currentDeploymentIdentity();
  const current = () => generation === tenantsGeneration && identity === currentDeploymentIdentity();
  tenantsLoading.value = true;
  tenantsError.value = "";
  tenantId.value = "";
  tenants.value = [];
  try {
    const config = deployment();
    if (config.tenantMode === "fixed") {
      tenantId.value = config.tenantId;
      return;
    }
    const options = discoveredTenants(
      await request("/auth/tenant/list", { auth: false }),
    );
    if (!current()) return;
    tenants.value = options;
    const previous = uni.getStorageSync(enterpriseSelectionKey());
    tenantId.value =
      options.length === 1
        ? options[0].tenantId
        : options.some((tenant) => tenant.tenantId === previous)
          ? String(previous)
          : "";
  } catch (e) {
    if (current()) tenantsError.value = errorText(e);
  } finally {
    if (current()) tenantsLoading.value = false;
  }
}
async function captcha() {
  if (captchaLoading.value) return;
  const generation = ++captchaGeneration;
  const identity = currentDeploymentIdentity();
  const current = () => generation === captchaGeneration && identity === currentDeploymentIdentity();
  captchaLoading.value = true;
  captchaReady.value = false;
  captchaError.value = "";
  code.value = "";
  uuid.value = "";
  captchaImage.value = "";
  try {
    const value = await request<{
      captchaEnabled: boolean;
      uuid?: string;
      img?: string;
    }>("/auth/code", { auth: false });
    if (!current()) return;
    if (
      !value ||
      typeof value.captchaEnabled !== "boolean" ||
      (value.captchaEnabled &&
        (typeof value.uuid !== "string" || !value.uuid.trim() ||
          typeof value.img !== "string" || !value.img.trim()))
    ) {
      throw new Error("验证码响应异常，请重新加载");
    }
    captchaEnabled.value = value.captchaEnabled;
    if (value.captchaEnabled) {
      uuid.value = value.uuid || "";
      captchaImage.value = "data:image/png;base64," + value.img;
      code.value = "";
    }
    captchaReady.value = true;
  } catch (e) {
    if (current()) captchaError.value = errorText(e);
  } finally {
    if (current()) captchaLoading.value = false;
  }
}
async function reloadLogin() {
  if (busy.value) return;
  error.value = "";
  await Promise.all([loadTenants(), captcha()]);
}
async function login() {
  if (addressDialogOpen.value || busy.value || tenantsLoading.value || captchaLoading.value) return;
  error.value = "";
  if (!captchaReady.value) {
    await captcha();
    return;
  }
  if (deploymentStartupError()) {
    secureError.value = deploymentStartupError();
    return;
  }
  if (!username.value.trim() || !password.value) {
    error.value = "请输入登录账号和密码";
    return;
  }
  if (tenantsError.value || !tenantId.value) {
    error.value = tenantsError.value || "请选择所属企业";
    return;
  }
  if (captchaEnabled.value && !code.value.trim()) {
    error.value = "请输入验证码";
    return;
  }
  const selectedTenantId = tenantId.value;
  busy.value = true;
  try {
    const result = await request<{ access_token: string }>(
      "/auth/login",
      {
        method: "POST",
        auth: false,
        data: {
          clientId: deployment().clientId,
          tenantId: selectedTenantId,
          grantType: "password",
          username: username.value.trim(),
          password: password.value,
          code: code.value,
          uuid: uuid.value,
        },
      },
    );
    if (!result.access_token) throw new Error("服务器未返回有效会话");
    const session = useSession();
    session.clearWorkstation();
    sessionToken.set(result.access_token);
    secureError.value = "";
    await session.load();
    uni.setStorageSync(enterpriseSelectionKey(), selectedTenantId);
    password.value = "";
    exit.saved();
    uni.reLaunch({ url: session.workspacePath() });
  } catch (e) {
    error.value = errorText(e);
    await captcha();
  } finally {
    busy.value = false;
  }
}
onMounted(async () => {
  await beforeLogin();
  if (installationLocked.value) return;
  if (deploymentStartupError()) {
    secureError.value = deploymentStartupError();
    return;
  }
  try {
    if (sessionToken.get()) {
      busy.value = true;
      try {
        const session = useSession();
        await session.load();
        uni.reLaunch({ url: session.workspacePath() });
        return;
      } catch (e) {
        error.value = errorText(e);
      } finally {
        busy.value = false;
      }
    }
    await reloadLogin();
  } catch (e) {
    secureError.value = errorText(e);
  }
});
</script>
<template>
  <view v-if="startingUpdate || installationLocked" class="login signin-page" role="status">
    正在核对已下载的更新…
  </view>
  <view v-else class="login signin-page">
    <view class="brand">
      <button class="brand-mark" aria-label="登录页 Logo" :disabled="busy" @click="tapLogo">
        <image src="/static/company-logo.png" class="signin-logo" mode="aspectFit" />
      </button>
      <view>
        <view class="brand-title">德勤智造</view>
        <view class="brand-en">MOM生产运营管理系统</view>
      </view>
    </view>
    <view class="signin-card">
    <view class="login-title">登录</view>
    <view v-if="tenantsLoading" class="subtext enterprise-loading" role="status"
      >正在加载企业信息…</view
    >
    <view v-if="tenantsError" class="error-box" role="alert"
      >{{ tenantsError
      }}<button class="link" :disabled="tenantsLoading || captchaLoading" @click="reloadLogin">重新加载企业</button></view
    >
    <view v-else-if="tenants.length > 1" class="field enterprise-field">
      <text class="field-label">所属企业 <text class="required">*</text></text>
      <picker
        :disabled="busy || tenantsLoading"
        :range="tenantOptions"
        range-key="companyName"
        :value="
          Math.max(
            0,
            tenantOptions.findIndex((tenant) => tenant.tenantId === tenantId),
          )
        "
        @change="tenantId = tenantOptions[Number($event.detail.value)].tenantId"
      >
        <view class="input-box picker-value"
          ><text class="picker-label">{{ selectedCompany || "请选择企业" }}</text
          ><AppArrow /></view
        >
      </picker>
    </view>
    <view v-else-if="tenants.length === 1" class="field enterprise-field"><text class="field-label">所属企业</text><view class="input-box">{{ selectedCompany }}</view></view>
    <view class="field"
      ><text class="field-label">登录账号 <text class="required">*</text></text
      ><view class="input-box"
        ><input
          v-model="username"
          aria-label="登录账号"
          maxlength="30"
          placeholder="请输入账号"
          placeholder-style="color:#739bb0" /></view
    ></view>
    <view class="field"
      ><text class="field-label">登录密码 <text class="required">*</text></text
      ><view class="input-box"
        ><input
          v-model="password"
          :password="true"
          aria-label="登录密码"
          maxlength="128"
          placeholder="请输入密码"
          placeholder-style="color:#739bb0"
          @confirm="login" /></view
    ></view>
    <view v-if="captchaLoading" class="subtext" role="status">正在加载验证码…</view>
    <view v-if="captchaError" class="error-box" role="alert"
      >验证码加载失败：{{ captchaError }}<button class="link" :disabled="busy || captchaLoading" @click="captcha">重新加载验证码</button></view
    >
    <view v-if="captchaEnabled && captchaReady" class="field"
      ><text class="field-label">验证码</text
      ><view class="row"
        ><view class="input-box" style="flex: 1"
          ><input v-model="code" maxlength="16" aria-label="验证码" /></view
        ><image
          :src="captchaImage"
          class="captcha-image"
          @click="!busy && captcha()" /></view
    ></view>
    <view class="subtext">工厂与权限由登录账号确定</view>
    <view v-if="secureError" class="error-box">{{ secureError }}</view>
    <view v-if="error" class="error-box">{{ error }}</view>
    <button
      class="primary action-with-arrow"
      :disabled="busy || tenantsLoading || captchaLoading || !captchaReady || !!tenantsError || !!secureError"
      :loading="busy"
      @click="login"
    >
      <text>{{ busy ? "正在登录" : "登录" }}</text>
    </button>
    </view>
    <view v-if="addressDialogOpen" class="modal-mask" @click="addressDialogOpen = false">
      <view class="modal" role="dialog" aria-modal="true" aria-label="切换后端地址" @click.stop>
        <view class="modal-title">切换后端地址</view>
        <view class="field" :class="{ invalid: addressError }">
          <text class="field-label">后端 IP 或服务地址</text>
          <view class="input-box">
            <input v-model="addressDraft" aria-label="后端地址" maxlength="512"
              placeholder="例如 192.168.1.20:8080" placeholder-style="color:#739bb0"
              confirm-type="done" @input="addressError = ''" @confirm="saveAddress" />
          </view>
          <view v-if="addressError" class="error-text" role="alert">{{ addressError }}</view>
        </view>
        <view class="subtext">输入 {{ productionLanHost }} 可切回生产内网。其他 IP 默认使用 8080 端口。所选地址保存在本机，退出登录或重启后仍会使用。</view>
        <view class="button-row address-actions">
          <button class="secondary" @click="addressDialogOpen = false">取消</button>
          <button class="primary" @click="saveAddress">保存</button>
        </view>
      </view>
    </view>
  </view>
</template>
<style scoped>
.signin-page { display:flex; flex-direction:column; justify-content:center; gap:28px; background:#02182b; padding-left:26px; padding-right:26px; }
.signin-page .brand { display:flex; flex-direction:column; align-items:center; text-align:center; gap:16px; margin:0; }
.signin-page .brand-mark { padding:0; width:92px; height:92px; border-radius:16px; overflow:hidden; margin:0; background:transparent; transform:none; touch-action:manipulation; }
.signin-logo { width:100%; height:100%; display:block; }
.signin-page .brand-title { font-size:25px; font-weight:700; letter-spacing:0; }
.signin-page .brand-en { color:#a9c7d8; font-size:13px; letter-spacing:0; margin:4px 0 0; }
.signin-card { background:#062c43; border:1px solid #22556d; border-radius:16px; padding:17px; }
.signin-card .login-title { margin:0 0 15px; font-size:17px; }
.signin-card .field { margin-bottom:12px; }
.signin-card .input-box { background:#0a3147; border:1px solid #24576e; border-radius:10px; min-height:40px; }
.signin-card .primary { margin-top:8px; width:100%; }
.address-actions { margin-bottom:0; }
.enterprise-loading { margin-bottom:15px; }
.captcha-image { width:110px; height:44px; background:white; border-radius:8px; }
</style>
