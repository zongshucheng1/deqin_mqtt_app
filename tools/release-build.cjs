const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const { APP_ID, PACKAGE, HEX, updateConfig, sha256, readJson, PRODUCTION, publicKeyFingerprint } = require("./release-type.cjs");
const { writeVersion } = require("./release-version.cjs");
const { exportWww } = require("./pack-wgt.cjs");

function write(file, data) {
  fs.writeFileSync(file, JSON.stringify(data, null, 2) + "\n", { flag: "wx" });
}

function buildEnvironment(deployment, job) {
  const keep = /^(?:PATH|PATHEXT|SYSTEMROOT|COMSPEC|WINDIR|TEMP|TMP|TMPDIR|HOME|USERPROFILE|LOCALAPPDATA|APPDATA|PROGRAMFILES(?:\(X86\))?|PROGRAMDATA|HOMEDRIVE|HOMEPATH|LANG|JAVA_HOME|GRADLE_USER_HOME|ANDROID_(?:HOME|SDK_ROOT|USER_HOME)|DEQIN_(?:GRADLE_BAT|SHELL_TEMPLATE|SHELL_GRADLE))$/i;
  const env = Object.fromEntries(Object.entries(process.env).filter(([k]) => keep.test(k)));
  return { ...env, ...deployment, DEQIN_RELEASE_SOURCE_REF: job.sourceRef };
}

function build(root, project, job, deployment) {
  const env = buildEnvironment(deployment, job);
  const home = path.dirname(project);
  const version = writeVersion(project, job.buildNo);
  const config = updateConfig(project, deployment);
  if (!config.publicKey) throw new Error("缺少 VITE_APP_UPDATE_PUBLIC_KEY");
  const builder = path.join(project, "tools/pack-android-offline.ps1");
  const cert = (process.env.DEQIN_APK_CERT_SHA256 || "").toLowerCase().replace(/:/g, "");
  const sdk = env.ANDROID_HOME || env.ANDROID_SDK_ROOT;
  const run = (description, command, args, childEnv = env) => {
    console.log(description);
    const result = spawnSync(command, args, { cwd: project, env: childEnv, stdio: "inherit", windowsHide: true });
    if (result.error || result.status !== 0) throw new Error(description + " 失败，请查看上方构建输出");
  };
  const node = (label, ...args) => run(label, process.execPath, args);
  const ps = (label, ...args) => run(label, "powershell.exe", ["-NoProfile", "-NonInteractive", "-File", ...args]);
  for (const name of ["@dcloudio/uni-app-plus", "@dcloudio/vite-plugin-uni", "@dcloudio/uni-uts-v1", "vite", "adm-zip"]) {
    const installed = readJson(require.resolve(name + "/package.json", { paths: [root] }));
    if (installed.version !== readJson(path.join(project, "package-lock.json")).packages["node_modules/" + name].version) {
      throw new Error("依赖与锁文件不一致，需先 npm ci " + name);
    }
  }
  node("检查正式环境", "tools/production-build.cjs", "--check");
  if (!HEX.test(cert)) throw new Error("请配置正式 Android 证书指纹 DEQIN_APK_CERT_SHA256");
  if (!sdk || !fs.existsSync(path.join(sdk, "platforms/android-34/android.jar")) ||
      !fs.existsSync(path.join(sdk, "platforms/android-36/android.jar"))) throw new Error("缺少 ANDROID_HOME 的 SDK 34 或 36");
  if (!env.DEQIN_SHELL_GRADLE || !env.DEQIN_GRADLE_BAT || !process.env.DEQIN_DCLOUD_DEMO ||
      !process.env.DEQIN_ANDROID_SIGNING_PROPERTIES || env.DEQIN_SHELL_TEMPLATE || process.env.DEQIN_APK_BUILDER) {
    throw new Error("请使用内置打包模板并配置离线 SDK、Android 签名配置和 Gradle");
  }
  ps("验证并编译原生运行库", "tools/build-release-native.ps1");
  node("类型检查", require.resolve("vue-tsc/bin/vue-tsc.js"), "--noEmit");
  const tests = fs.readdirSync(path.join(project, "tests")).filter(name => name.endsWith(".test.ts"));
  if (!tests.length) throw new Error("隔离目录缺少测试");
  node("单元测试", require.resolve("tsx/cli"), "--test", ...tests.map(name => path.join("tests", name)));
  node("构建生产运行资源", "tools/production-build.cjs", "app");
  node("校验本次构建记录", "tools/verify-app-build.cjs");
  const proof = readJson(path.join(project, ".test-artifacts", version.versionName, "deployment-build-app.json"));
  const finalConfig = updateConfig(project, deployment);
  if (proof.apiBaseUrl !== deployment.VITE_API_BASE_URL.replace(/\/+$/, "") ||
      proof.nativeFingerprint !== finalConfig.nativeFingerprint ||
      proof.sourceRef !== job.sourceRef || proof.updateKeySha256 !== publicKeyFingerprint(finalConfig.publicKey)) {
    throw new Error("部署或原生基线不匹配");
  }
  const expected = { ...version, entrySha256: proof.entrySha256 };
  const www = path.join(home, "www");
  const contents = exportWww(proof.output, www, expected);
  const service = contents.get("app-service.js").toString();
  if (![PRODUCTION.lan, PRODUCTION.public, finalConfig.runtimeTag, finalConfig.nativeFingerprint, ...finalConfig.publicKey.split("\n").slice(1, -1)]
      .every(value => service.includes(value))) throw new Error("运行资源未包含更新配置");
  const releaseInfo = path.join(home, "release.json");
  const metadata = releaseMetadata(proof);
  write(releaseInfo, metadata);
  const filename = path.join(home, "deqin-inout-" + version.versionName + ".apk");
  const plugin = path.join(proof.output, "uni_modules/deqin-host/utssdk/app-android");
  const context = path.join(home, "android-build.json");
  write(context, { project, www, releaseInfo, output: filename, ...version, packageName: PACKAGE, appId: APP_ID,
    bridge: path.join(plugin, "src/index.kt"), aar: path.join(plugin, "libs/deqin-host-runtime.aar") });
  run("构建签名 APK", "powershell.exe", ["-NoProfile", "-NonInteractive", "-File", builder, context], {
    ...env, DEQIN_DCLOUD_DEMO: process.env.DEQIN_DCLOUD_DEMO,
    DEQIN_ANDROID_SIGNING_PROPERTIES: process.env.DEQIN_ANDROID_SIGNING_PROPERTIES,
  });
  for (const [name, original] of contents) {
    if (!fs.readFileSync(path.join(www, name)).equals(original)) throw new Error("APK 打包修改了运行资源");
  }
  if (JSON.stringify(readJson(releaseInfo)) !== JSON.stringify(metadata)) throw new Error("构建信息被修改");
  const size = fs.statSync(filename).size;
  if (!size || size > 200 * 1024 * 1024) throw new Error("APK 必须大于零且不超过 200 MiB");
  run("验签并逐文件校验 APK", process.env.DEQIN_PYTHON || "python", [
    "tools/verify-apk.py", "--apk", filename, "--report", path.join(home, "verify-apk.json"), "--www", www,
    "--sdk", sdk, "--build-tools", process.env.DEQIN_BUILD_TOOLS || "35.0.0", "--certificate-sha256", cert,
    "--release-info", releaseInfo, "--version-code", String(version.buildNo), "--version-name", version.versionName,
    "--required-abi", "armeabi-v7a", "arm64-v8a", "x86",
  ]);
  const report = readJson(path.join(home, "verify-apk.json"));
  if (!report.staticApkVerified || report.apk.sha256 !== sha256(fs.readFileSync(filename))) throw new Error("成品已变化");
  return filename;
}

function releaseMetadata(proof) {
  if (!proof.releaseReady || proof.profile !== "production" || proof.apiBaseUrl !== PRODUCTION.lan ||
      proof.updateBaseUrl !== PRODUCTION.public || !proof.runtimeTag ||
      ![proof.sourceRef, proof.nativeFingerprint, proof.entrySha256, proof.updateKeySha256].every(v => HEX.test(v))) {
    throw new Error("正式构建信息不完整或服务地址不符");
  }
  return { schemaVersion: 1, sourceRef: proof.sourceRef, runtimeTag: proof.runtimeTag,
    nativeFingerprint: proof.nativeFingerprint, entrySha256: proof.entrySha256,
    environment: proof.profile, updatePublicKeySha256: proof.updateKeySha256 };
}
module.exports = { build, releaseMetadata, buildEnvironment };
