import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import ts from "typescript";
import manifest from "../src/manifest.json";

// Node 没有 UTS 插件。执行真实启动代码，只替换平台、部署配置和更新控制器。
const { outputText } = ts.transpileModule(
  readFileSync(new URL("../src/services/update-android.ts", import.meta.url), "utf8"),
  { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020, esModuleInterop: true } },
);
const load = new Function("exports", "require", "uni", "plus", "__DEQIN_UPDATE__", outputText);

function boot({
  platform = "android", profile = "production", publicKey = "test-key",
  baseUrl = "https://updates.invalid", appid = manifest.appid,
} = {}) {
  const update = { unavailableReason: "" };
  let initialized = 0;
  const modules: Record<string, unknown> = {
    vue: { watch() {} },
    "@/uni_modules/deqin-host": {},
    "../manifest.json": manifest,
    "../stores/session": { useSession: () => ({}) },
    "./deployment": { deployment: () => ({ profile }) },
    "./session-token": {},
    "./app-update": { update, initializeUpdates: () => { initialized++; } },
  };
  const adapter = {} as { setupAndroidUpdates(): void };
  load(adapter, (id: string) => modules[id],
    { getSystemInfoSync: () => ({ platform }), onNetworkStatusChange() {} },
    { runtime: { appid } }, { publicKey, baseUrl });
  adapter.setupAndroidUpdates();
  return { initialized, reason: update.unavailableReason };
}

test("Android 缺少更新条件时保留可展示的原因，不启动检查或安装", () => {
  for (const [options, reason] of [
    [{ publicKey: "" }, /验签公钥/],
    [{ profile: "development", publicKey: "" }, /调试版本/],
    [{ baseUrl: "http://updates.invalid" }, /服务地址/],
    [{ appid: "other" }, /运行环境/],
  ] as const) {
    const result = boot(options);
    assert.equal(result.initialized, 0);
    assert.match(result.reason, reason);
  }
});

test("仅配置完整的正式 Android 应用启动更新，其他平台保留原有版本显示", () => {
  assert.equal(boot().initialized, 1);
  assert.deepEqual(boot({ platform: "ios" }), { initialized: 0, reason: "" });
});
