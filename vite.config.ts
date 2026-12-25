import { defineConfig, loadEnv } from "vite";
import { createPublicKey, createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { resolveDeployment } from "./src/domain/deployment";
import { parseInternalUsbSelector, assertSelectorMatches } from "./tools/deployment-selector";
import { createRequire } from "node:module";
import uniImport from "@dcloudio/vite-plugin-uni";
const uni =
  typeof uniImport === "function"
    ? uniImport
    : (uniImport as unknown as { default: typeof uniImport }).default;
export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, process.cwd(), "");
  let deploymentMode = mode;
  if (env.DEQIN_BUILD_PROFILE) {
    const selectorPath = path.resolve(".env.production.local");
    if (
      env.DEQIN_BUILD_PROFILE !== "internal-usb" ||
      !fs.existsSync(selectorPath)
    )
      throw new Error(
        "内部构建须由显式工具创建并审核 .env.production.local selector",
      );
    const development = loadEnv("development", process.cwd(), "");
    const selectorText = fs.readFileSync(selectorPath, "utf8");
    const selected = parseInternalUsbSelector(selectorText);
    assertSelectorMatches(selected, env, development);
    if (env.VITE_API_BASE_URL !== "http://127.0.0.1:8080")
      throw new Error("内部 USB 构建仅限精确本机回环地址");
    deploymentMode = "development";
  }
  const deployment = resolveDeployment(
    env,
    deploymentMode,
    process.env.UNI_PLATFORM || "h5",
  );
  const publicKey = deployment.rsaPublicKey.includes("BEGIN PUBLIC KEY")
    ? deployment.rsaPublicKey
    : `-----BEGIN PUBLIC KEY-----\n${deployment.rsaPublicKey}\n-----END PUBLIC KEY-----`;
  try {
    if (createPublicKey(publicKey).asymmetricKeyType !== "rsa")
      throw new Error("Expected RSA");
  } catch {
    throw new Error(
      "APP 部署配置检查失败：VITE_AUTH_RSA_PUBLIC_KEY 必须是有效的平台 RSA 公钥",
    );
  }
  const { updateConfig, publicKeyFingerprint } = createRequire(import.meta.url)(
    path.resolve("tools/release-type.cjs"),
  ) as typeof import("./tools/release-type.cjs");
  // HBuilderX 不继承 Start.cmd 的进程环境。仅本机 APP 生产构建可从指定文件加载同一份公钥。
  const keyFile = env.DEQIN_APP_UPDATE_PUBLIC_KEY_FILE;
  if (keyFile && deployment.profile === "production" &&
      ["app", "app-plus"].includes(process.env.UNI_PLATFORM || "") &&
      !env.DEQIN_RELEASE_SOURCE_REF && !env.VITE_APP_UPDATE_PUBLIC_KEY) {
    const pem = fs.readFileSync(path.resolve(keyFile), "utf8").trim();
    if (!pem) throw new Error("更新验签公钥文件为空，请检查 DEQIN_APP_UPDATE_PUBLIC_KEY_FILE");
    env.VITE_APP_UPDATE_PUBLIC_KEY = pem;
  }
  const update = updateConfig(process.cwd(), env);
  if (env.DEQIN_RELEASE_SOURCE_REF && (deploymentMode !== "production" || !update.publicKey))
    throw new Error("发布构建要求正式环境和独立的更新验签公钥");
  return {
    // Only the explicitly selected public deployment object reaches the app.
    envPrefix: "DEQIN_DISABLED_AUTO_EXPOSURE_",
    define: {
      __DEQIN_DEPLOYMENT__: JSON.stringify(deployment),
      __DEQIN_UPDATE__: JSON.stringify(update),
    },
    plugins: [
      uni(),
      {
        name: "deqin-public-deployment-proof",
        closeBundle() {
          if (command !== "build") return;
          const platform = process.env.UNI_PLATFORM || "h5";
          const output = path.resolve(
            process.env.UNI_OUTPUT_DIR || `dist/build/${platform}`,
          );
          const entry = path.join(
            output,
            platform === "h5" ? "index.html" : "app-service.js",
          );
          if (!fs.existsSync(entry)) return;
          const manifest = JSON.parse(
            fs.readFileSync(path.resolve("src/manifest.json"), "utf8"),
          );
          const evidence = path.resolve(
            ".test-artifacts",
            manifest.versionName,
          );
          fs.mkdirSync(evidence, { recursive: true });
          const suffix = output.includes(
            `${path.sep}.test-artifacts${path.sep}`,
          )
            ? `-${path.basename(output)}`
            : "";
          fs.writeFileSync(
            path.join(evidence, `deployment-build-${platform}${suffix}.json`),
            JSON.stringify(
              {
                builtAt: new Date().toISOString(),
                sourceRef: env.DEQIN_RELEASE_SOURCE_REF || null,
                updateBaseUrl: update.baseUrl,
                updateKeySha256: update.publicKey ? publicKeyFingerprint(update.publicKey) : null,
                runtimeTag: update.runtimeTag,
                nativeFingerprint: update.nativeFingerprint,
                node: process.version,
                versionCode: Number(manifest.versionCode),
                versionName: manifest.versionName,
                profile: deployment.profile,
                apiBaseUrl: deployment.apiBaseUrl,
                clientId: deployment.clientId,
                tenantMode: deployment.tenantMode,
                rsaPublicKeySha256: createHash("sha256")
                  .update(deployment.rsaPublicKey)
                  .digest("hex"),
                platform,
                output,
                entrySha256: createHash("sha256")
                  .update(fs.readFileSync(entry))
                  .digest("hex"),
                releaseReady: deployment.profile === "production" &&
                  (platform === "h5" || (!!update.publicKey && !!env.DEQIN_RELEASE_SOURCE_REF)),
                encryptedLoginRequired: true,
                buildSelector: env.DEQIN_BUILD_PROFILE || null,
              },
              null,
              2,
            ) + "\n",
          );
        },
      },
    ],
    server: {
      host: "127.0.0.1",
      proxy: {
        "/inout": {
          target: deployment.apiBaseUrl,
          changeOrigin: true,
        },
        "/auth": {
          target: deployment.apiBaseUrl,
          changeOrigin: true,
        },
        "/resource": {
          target: deployment.apiBaseUrl,
          changeOrigin: true,
        },
      },
    },
  };
});
