import { test } from "node:test";
import assert from "node:assert/strict";
import {
  resolveDeployment,
  deploymentIdentity,
  isAllowedApiBase,
} from "../src/domain/deployment";
import {
  deployment,
  initializeDeploymentSession,
  apiIdentity,
} from "../src/services/deployment";
import { endpoint } from "../src/services/http";
import { publicKey, encryptionEnabled } from "../src/services/encryption";
import { discoveredTenants } from "../src/domain/tenants";
import { installTestDeployment } from "./helpers/deployment";
import { parseInternalUsbSelector, assertSelectorMatches } from "../tools/deployment-selector";
const env = {
  VITE_API_BASE_URL: "https://api.example.invalid/business",
  VITE_AUTH_CLIENT_ID: "authorized-android",
  VITE_AUTH_RSA_PUBLIC_KEY: "synthetic-public-metadata",
  VITE_AUTH_TENANT_MODE: "discovery",
};
test("正式配置保留已发布版本的会话身份，地址变化后身份随之变化", () => {
  const config = resolveDeployment(env, "production", "app");
  const identity = JSON.stringify([config.profile, config.apiBaseUrl, config.clientId,
    config.tenantMode, config.tenantId, config.rsaPublicKey]);
  assert.equal(deploymentIdentity(config), identity);
  assert.notEqual(deploymentIdentity({ ...config, apiBaseUrl: "http://192.168.0.30:8080" }), identity);
});
test("内部selector严格拒绝重复额外字段和未审核多行值", () => {
  const source = "DEQIN_BUILD_PROFILE=internal-usb\nVITE_APP_PROFILE=development\nVITE_API_BASE_URL=http://127.0.0.1:8080\nVITE_AUTH_CLIENT_ID=reviewed-android\nVITE_AUTH_RSA_PUBLIC_KEY=synthetic-public\nVITE_AUTH_TENANT_MODE=discovery\nVITE_AUTH_ENCRYPT=true\n";
  const selected = parseInternalUsbSelector(source);
  assert.equal(selected.VITE_AUTH_CLIENT_ID, "reviewed-android");
  for (const changed of [source + "VITE_AUTH_CLIENT_ID=other\n", source + "EXTRA_PRIVATE=not-real\n", source.replace("synthetic-public", "line1\nline2"), source.replace("=development", "= development")])
    assert.throws(() => parseInternalUsbSelector(changed), /selector/);
});
test("GUI进程同时覆盖两组env也不能越过磁盘selector审核值", () => {
  const selected = { DEQIN_BUILD_PROFILE: "internal-usb", VITE_APP_PROFILE: "development", VITE_API_BASE_URL: "http://127.0.0.1:8080", VITE_AUTH_CLIENT_ID: "reviewed-android", VITE_AUTH_RSA_PUBLIC_KEY: "public", VITE_AUTH_TENANT_MODE: "discovery", VITE_AUTH_ENCRYPT: "true" };
  assert.doesNotThrow(() => assertSelectorMatches(selected, selected, selected));
  const overridden = { ...selected, VITE_AUTH_CLIENT_ID: "different-process-client" };
  assert.throws(() => assertSelectorMatches(selected, overridden, overridden), /VITE_AUTH_CLIENT_ID/);
});

test("生产配置必须预置API客户端和公钥，缺项在构建入口报出具体缺失字段", () => {
  for (const field of [
    "VITE_API_BASE_URL",
    "VITE_AUTH_CLIENT_ID",
    "VITE_AUTH_RSA_PUBLIC_KEY",
  ])
    assert.throws(
      () => resolveDeployment({ ...env, [field]: "" }, "production", "app"),
      new RegExp(field),
    );
  assert.equal(
    resolveDeployment(env, "production", "app").profile,
    "production",
  );
});
test("生产内网反向代理可作为正式和开发包的默认地址，构建与运行时校验一致", () => {
  const address = "http://192.168.51.99/prod-api";
  for (const mode of ["production", "development"]) {
    const config = resolveDeployment({ ...env, VITE_API_BASE_URL: address + "/" }, mode, "app");
    assert.equal(config.apiBaseUrl, address);
    assert.ok(isAllowedApiBase(config));
    for (const other of ["http://192.168.51.99:8080", address + "/other", address + "?x=1", "http://192.168.51.98/prod-api"]) {
      assert.throws(() => resolveDeployment({ ...env, VITE_API_BASE_URL: other }, mode, "app"), /HTTPS/);
      assert.equal(isAllowedApiBase({ ...config, apiBaseUrl: other }), false);
    }
  }
});
test("生产拒绝明文回环和其他LAN、URL凭据、查询和片段，不能用开发profile环境静默降级", () => {
  for (const address of [
    "http://127.0.0.1:8080",
    "http://192.168.1.1:8080",
    "https://user:pass@example.invalid",
    "https://example.invalid?token=x",
    "https://example.invalid/#fragment",
  ])
    assert.throws(
      () =>
        resolveDeployment(
          { ...env, VITE_API_BASE_URL: address },
          "production",
          "app",
        ),
      /HTTPS/,
    );
  assert.throws(
    () =>
      resolveDeployment(
        { ...env, VITE_APP_PROFILE: "development" },
        "production",
        "app",
      ),
    /mode/,
  );
});
test("开发联调仅额外允许精确127.0.0.1:8080，不允许localhost模拟器别名LAN变端口或路径", () => {
  const allowed = resolveDeployment(
    { ...env, VITE_API_BASE_URL: "http://127.0.0.1:8080" },
    "development",
    "app",
  );
  assert.equal(allowed.profile, "development");
  assert.equal(isAllowedApiBase(allowed), true);
  for (const address of [
    "http://localhost:8080",
    "http://10.0.2.2:8080",
    "http://127.0.0.1:8081",
    "http://127.0.0.1:8080/api",
    "http://192.168.1.8:8080",
    "http://127.1:8080",
  ])
    assert.throws(
      () =>
        resolveDeployment(
          { ...env, VITE_API_BASE_URL: address },
          "development",
          "app",
        ),
      /HTTPS/,
    );
});
test("禁用登录加密或把私钥放到公钥字段均在构建阶段拒绝", () => {
  assert.throws(
    () =>
      resolveDeployment(
        { ...env, VITE_AUTH_ENCRYPT: "false" },
        "production",
        "app",
      ),
    /禁止关闭/,
  );
  assert.throws(
    () =>
      resolveDeployment(
        { ...env, VITE_AUTH_RSA_PUBLIC_KEY: "-----BEGIN PRIVATE KEY-----" },
        "production",
        "app",
      ),
    /公钥/,
  );
});
test("公开部署配置只挑选允许字段，不将环境中的密码或私钥打入前端", () => {
  const config = resolveDeployment(
    {
      ...env,
      DATABASE_PASSWORD: "not-a-real-password",
      PRIVATE_KEY: "not-a-real-key",
      VITE_OTHER_SECRET: "not-a-real-secret",
    },
    "production",
    "app",
  );
  assert.equal(Object.isFrozen(config), true);
  assert.equal(JSON.stringify(config).includes("not-a-real"), false);
  assert.equal(config.tenantId, "");
});
test("HTTP公钥和客户端只取构建预置，旧版连接storage无法覆盖", () => {
  installTestDeployment({
    apiBaseUrl: "https://built.invalid",
    clientId: "built-client",
    rsaPublicKey: "built-public",
  });
  (globalThis as any).uni = { getStorageSync: () => "http://attacker.invalid" };
  assert.equal(endpoint(), "https://built.invalid");
  assert.equal(deployment().clientId, "built-client");
  assert.equal(publicKey(), "built-public");
  assert.equal(encryptionEnabled(), true);
});
test("H5代理使用相对请求，业务命名空间仍绑定真实后端而非same-origin", () => {
  const config = installTestDeployment({
    profile: "development",
    apiBaseUrl: "http://127.0.0.1:8080",
    h5Proxy: true,
  });
  assert.equal(endpoint(), "");
  assert.equal(apiIdentity(), "http://127.0.0.1:8080");
  assert.notEqual(
    deploymentIdentity(config),
    deploymentIdentity({ ...config, apiBaseUrl: "https://another.invalid" }),
  );
});
test("部署身份切换清会话和主机但保留结果不明journal及其原scope", () => {
  installTestDeployment();
  const pending = [
    { scope: '["https://old.invalid","a","u","f"]', key: "original" },
  ];
  const store = new Map<string, unknown>([
    ["dq.deploymentIdentity", "old-deployment"],
    ["dq.pending", pending],
    ["dq.server", "https://old.invalid"],
    ["dq.clientId", "old-client"],
  ]);
  let clears = 0,
    stops = 0;
  const ports = {
    get: (key: string) => store.get(key),
    set: (key: string, value: string) => {
      store.set(key, value);
    },
    remove: (key: string) => {
      store.delete(key);
    },
    clearSession: () => {
      clears++;
    },
    stopHost: () => {
      stops++;
    },
  };
  initializeDeploymentSession(ports);
  assert.equal(clears, 1);
  assert.equal(stops, 1);
  assert.equal(store.get("dq.pending"), pending);
  assert.equal(store.has("dq.server"), false);
  assert.equal(store.has("dq.clientId"), false);
  initializeDeploymentSession(ports);
  assert.equal(clears, 1);
  assert.equal(stops, 1);
});
test("会话清理失败不承认新部署身份，不能跳过下次清理", () => {
  installTestDeployment();
  let identity = "old";
  assert.throws(
    () =>
      initializeDeploymentSession({
        get: () => identity,
        set: (_key, value) => {
          identity = value;
        },
        remove() {},
        stopHost() {},
        clearSession() {
          throw new Error("secure-store-failure");
        },
      }),
    /secure-store-failure/,
  );
  assert.equal(identity, "old");
});
test("公共企业发现只接受实际企业名称和唯一字符串身份，空或格式异常不默认000000", () => {
  assert.deepEqual(
    discoveredTenants({
      tenantEnabled: true,
      voList: [
        { tenantId: "000001", companyName: "客户甲" },
        { tenantId: "000002", companyName: "客户乙" },
      ],
    }),
    [
      { tenantId: "000001", companyName: "客户甲" },
      { tenantId: "000002", companyName: "客户乙" },
    ],
  );
  for (const value of [
    undefined,
    {},
    { tenantEnabled: false },
    { tenantEnabled: true, voList: [] },
    { tenantEnabled: true, voList: [{ tenantId: 1, companyName: "甲" }] },
    { tenantEnabled: true, voList: [{ tenantId: "1", companyName: " " }] },
    {
      tenantEnabled: true,
      voList: [
        { tenantId: "1", companyName: "甲" },
        { tenantId: "1", companyName: "乙" },
      ],
    },
  ])
    assert.throws(() => discoveredTenants(value), /企业/);
});
