const fs = require("node:fs");
const path = require("node:path");
const { createHash, createPublicKey } = require("node:crypto");

const APP_ID = "__UNI__4275A0F";
const PACKAGE = "com.deqin.inout";
const PRODUCTION = require("../src/domain/production-urls.json");
const HEX = /^[a-f0-9]{64}$/;
const sha256 = data => createHash("sha256").update(data).digest("hex");
const readJson = file => JSON.parse(fs.readFileSync(file, "utf8").replace(/^\uFEFF/, ""));

function files(root, relative, visit) {
  const filename = path.join(root, relative);
  const stat = fs.lstatSync(filename);
  if (stat.isSymbolicLink()) throw new Error("构建输入包含链接 " + relative);
  if (stat.isFile()) return visit(relative);
  if (!stat.isDirectory()) throw new Error("未知构建输入 " + relative);
  for (const entry of fs.readdirSync(filename).sort()) files(root, relative + "/" + entry, visit);
}

function updateConfig(root, env) {
  const baseUrl = (env.VITE_APP_UPDATE_BASE_URL || PRODUCTION.public).trim().replace(/\/+$/, "");
  const url = new URL(baseUrl);
  if (url.protocol !== "https:" || url.username || url.password || url.search || url.hash || url.toString().replace(/\/+$/, "") !== baseUrl) {
    throw new Error("更新服务必须使用固定 HTTPS 地址");
  }
  let publicKey = (env.VITE_APP_UPDATE_PUBLIC_KEY || "").replace(/\\n/g, "\n").trim();
  if (publicKey) {
    if (!/^-----BEGIN PUBLIC KEY-----[\sA-Za-z0-9+/=]+-----END PUBLIC KEY-----$/.test(publicKey)) {
      throw new Error("更新公钥应为 SPKI PEM");
    }
    const key = createPublicKey(publicKey);
    if (key.asymmetricKeyType !== "rsa" || key.asymmetricKeyDetails.modulusLength < 2048) {
      throw new Error("更新公钥必须是独立 RSA 2048 位或以上的公钥");
    }
    publicKey = key.export({ format: "pem", type: "spki" }).trim();
    const body = value => value.replace(/-----[A-Z ]+-----|\s/g, "");
    if (body(publicKey) === body((env.VITE_AUTH_RSA_PUBLIC_KEY || "").replace(/\\n/g, "\n"))) {
      throw new Error("更新公钥不能复用登录公钥");
    }
  }
  const pkg = readJson(path.join(root, "package.json"));
  const runtimeTag = pkg.dependencies["@dcloudio/uni-app-plus"];
  const lock = readJson(path.join(root, "package-lock.json"));
  const manifest = readJson(path.join(root, "src/manifest.json"));
  if (manifest.appid !== APP_ID || !runtimeTag || runtimeTag !== lock.packages["node_modules/@dcloudio/uni-app-plus"].version) {
    throw new Error("应用标识或运行时锁定版本不匹配");
  }
  delete lock.version;
  delete lock.packages[""].version;
  delete manifest.versionCode;
  delete manifest.versionName;
  // Changing the signing trust root or update endpoint also requires a new native package.
  const input = { manifest, runtimeTag, baseUrl, publicKey, dependencies: pkg.dependencies, lock };
  const hash = createHash("sha256").update(JSON.stringify(input));
  for (const source of [
    "src/AndroidManifest.xml", "src/Info.plist", "src/uni_modules", "src/assets/app-icons",
    "src/assets/splash", "src/static/app-icons", "native/host-runtime/src/main",
    "native/host-runtime/build.gradle.kts", "native/build.gradle.kts", "native/settings.gradle.kts",
    "native/gradle/wrapper/gradle-wrapper.properties", "native/uni_modules", "tools/android-shell",
  ]) {
    files(root, source, relative => {
      if (/\.(?:jks|keystore|pem|p12|key|pfx)$/i.test(relative)) throw new Error("原生构建目录包含密钥文件");
      hash.update(relative + "\0" + sha256(fs.readFileSync(path.join(root, relative))));
    });
  }
  return { baseUrl, publicKey, runtimeTag, nativeFingerprint: hash.digest("hex") };
}

function publicKeyFingerprint(pem) {
  return sha256(createPublicKey(pem).export({ type: "spki", format: "der" }));
}

module.exports = { APP_ID, PACKAGE, PRODUCTION, HEX, sha256, files, readJson, updateConfig, publicKeyFingerprint };
