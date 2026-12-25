const fs = require("node:fs");
const path = require("node:path");
const { createHash, randomUUID } = require("node:crypto");
const { files, HEX, sha256 } = require("./release-type.cjs");

// Never archive the working tree wholesale. Include uncommitted runtime files, but
// not Gradle home, HBuilder state, local selectors, credentials, or package output.
const inputs = [
  "index.html", "package.json", "package-lock.json", "tsconfig.json", "vite.config.ts",
  "src", "tools", "tests", "native/gradle", "native/gradlew", "native/gradlew.bat",
  "native/build.gradle.kts", "native/settings.gradle.kts", "native/gradle.properties",
  "native/host-runtime/build.gradle.kts", "native/host-runtime/consumer-rules.pro",
  "native/host-runtime/src", "native/uni_modules",
];
const publicKeys = [
  "VITE_APP_PROFILE", "VITE_API_BASE_URL", "VITE_AUTH_CLIENT_ID", "VITE_AUTH_RSA_PUBLIC_KEY",
  "VITE_AUTH_TENANT_MODE", "VITE_AUTH_TENANT_ID", "VITE_AUTH_ENCRYPT",
  "VITE_APP_UPDATE_BASE_URL", "VITE_APP_UPDATE_PUBLIC_KEY",
];

async function publicDeployment(root) {
  const { loadEnv } = await import("vite");
  const env = loadEnv("production", root, "");
  if (env.DEQIN_BUILD_PROFILE || env.VITE_APP_PROFILE !== "production") throw new Error("请移除 USB 联调配置并选择 production");
  if (publicKeys.some(key => /PRIVATE KEY|PASSWORD=|SECRET=/i.test(env[key] || ""))) throw new Error("公开部署参数包含敏感内容");
  return Object.fromEntries(publicKeys.filter(k => env[k]).map(k => [k, env[k]]));
}

function put(root, name, bytes) {
  const target = path.join(root, name);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, bytes, { flag: "wx" });
}

function sourceDigest(root, deployment, destination) {
  const hash = createHash("sha256");
  for (const item of inputs) {
    files(root, item, relative => {
      if (/(?:^|\/)\.|(?:secret|credential|keystore|password)|\.(?:jks|pfx|p12|pem|key|apk|wgt|pyc)$/i.test(relative)) {
        throw new Error("构建输入包含未允许的文件 " + relative);
      }
      const bytes = fs.readFileSync(path.join(root, relative));
      if (/\.properties$/i.test(relative) && /^\s*[^#!\n]*(?:password|token|secret|credential|apikey|storefile)\s*[:=]/im.test(bytes.toString())) {
        throw new Error("请将构建凭据移出源码目录 " + relative);
      }
      if (/-----BEGIN [A-Z ]*PRIVATE KEY-----[\sA-Za-z0-9+=/]{120,}/.test(bytes.toString("latin1"))) {
        throw new Error("构建源码不允许嵌入私钥");
      }
      hash.update(relative + "\0" + sha256(bytes));
      if (destination) put(destination, relative, bytes);
    });
  }
  const json = JSON.stringify(deployment);
  hash.update(json);
  if (destination) put(destination, "public-deployment.json", json);
  return hash.digest("hex");
}

function snapshot(root, archive, deployment) {
  const expected = sourceDigest(root, deployment);
  const final = path.join(archive, expected);
  if (!fs.existsSync(final)) {
    const staging = path.join(archive, "staging-" + randomUUID());
    if (sourceDigest(root, deployment, staging) !== expected) throw new Error("生成快照时源文件发生变化，请重新打包");
    try { fs.renameSync(staging, final); }
    catch (err) { if (!fs.existsSync(final)) throw err; }
  }
  if (sourceDigest(final, deployment) !== expected) throw new Error("已有源码快照损坏");
  return expected;
}

function restore(archive, sourceRef, destination, deployment) {
  if (!HEX.test(sourceRef)) throw new Error("非法来源摘要");
  const source = path.join(archive, sourceRef);
  if (!fs.existsSync(source) || fs.lstatSync(source).isSymbolicLink()) throw new Error("找不到本地源码快照");
  const saved = JSON.parse(fs.readFileSync(path.join(source, "public-deployment.json"), "utf8"));
  if (JSON.stringify(saved) !== JSON.stringify(deployment) || sourceDigest(source, saved, destination) !== sourceRef) {
    throw new Error("源码快照摘要或公开部署配置不符，已停止打包");
  }
}
module.exports = { publicDeployment, sourceDigest, snapshot, restore };
