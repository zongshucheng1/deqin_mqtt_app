const fs = require("node:fs"),
  path = require("node:path"),
  assert = require("node:assert/strict"),
  crypto = require("node:crypto");
const root = path.resolve(__dirname, ".."),
  manifest = JSON.parse(fs.readFileSync(path.join(root, "src/manifest.json"), "utf8")),
  evidenceDirectory = path.join(root, ".test-artifacts", manifest.versionName),
  deploymentProof = JSON.parse(fs.readFileSync(path.join(evidenceDirectory, "deployment-build-app.json"), "utf8")),
  dist = path.resolve(deploymentProof.output),
  sha = (p) =>
    crypto.createHash("sha256").update(fs.readFileSync(p)).digest("hex");
assert.ok(["app", "app-plus"].some(name => dist === path.join(root, "dist/build", name)), "构建记录输出目录不属于当前任务");
if (process.env.DEQIN_RELEASE_SOURCE_REF) {
  assert.equal(deploymentProof.sourceRef, process.env.DEQIN_RELEASE_SOURCE_REF);
  assert.equal(deploymentProof.releaseReady, true);
  assert.equal(deploymentProof.versionCode, Number(manifest.versionCode));
  const update = require("./release-type.cjs").updateConfig(root, process.env);
  assert.ok(update.publicKey, "缺少更新公钥");
  assert.equal(deploymentProof.updateKeySha256, require("./release-type.cjs").publicKeyFingerprint(update.publicKey));
  assert.equal(deploymentProof.updateBaseUrl, update.baseUrl);
  assert.equal(deploymentProof.runtimeTag, update.runtimeTag);
  assert.equal(deploymentProof.nativeFingerprint, update.nativeFingerprint);
}
const service = fs.readFileSync(path.join(dist, "app-service.js"), "utf8"),
  bridge = fs.readFileSync(
    path.join(dist, "uni_modules/deqin-host/utssdk/app-android/src/index.kt"),
    "utf8",
  );
const updateMethods = ["appUpdateByJs", "appUpdateActivityByJs"];
const methods = [
  "stopDevicePrintingByJs",
  "configureFromServerByJs",
  "requestHostPermissionsByJs",
  "getHostStatusByJs",
  "getSessionTokenByJs",
  "setSessionTokenByJs",
  "clearSessionTokenByJs",
  "startHostByJs",
  "stopHostByJs",
  "clearHostCredentialsByJs",
];
// Keep the existing native bridge intact. The App may stop an old worker,
// but must not expose direct printing, discovery or test printing to JS.
const compatibilityMethods = [
  "printDeviceLabelByJs",
  "getPrintDeviceIdByJs",
  "startDevicePrintingByJs",
  "probePrinterByJs",
  "getPrinterTestByJs",
  "testPrinterByJs",
  "startPrinterDiscoveryByJs",
  "startUsbPrinterDiscoveryByJs",
  "getPrinterDiscoveryByJs",
  "cancelPrinterDiscoveryByJs",
  "probeDiscoveredPrinterByJs",
];
if (process.env.DEQIN_RELEASE_SOURCE_REF || deploymentProof.updateKeySha256) {
  methods.push(...updateMethods);
} else {
  for (const name of updateMethods) assert.ok(bridge.includes(name), "Missing update bridge " + name);
  console.log("未配置更新公钥，仅验证本地构建，禁止作为自动更新版本发布");
}
for (const name of methods) {
  assert.ok(service.includes(name), "Missing actual UTS proxy " + name);
  assert.ok(bridge.includes(name), "Missing generated Kotlin bridge " + name);
}
for (const name of compatibilityMethods) {
  assert.ok(bridge.includes(name), "Missing native compatibility bridge " + name);
  assert.ok(!service.includes(name), "Unexpected phone printer proxy " + name);
}
assert.ok(
  bridge.includes("paperWidthMm.toDouble()") &&
    bridge.includes("paperHeightMm.toDouble()"),
  "UTS Number must convert to native Kotlin Double",
);
const sourceAar = path.join(
    root,
    "src/uni_modules/deqin-host/utssdk/app-android/libs/deqin-host-runtime.aar",
  ),
  builtAar = path.join(
    dist,
    "uni_modules/deqin-host/utssdk/app-android/libs/deqin-host-runtime.aar",
  );
assert.equal(
  sha(sourceAar),
  sha(builtAar),
  "Native AAR must match the selected plugin input",
);
assert.equal(manifest["app-plus"].distribute.android.minSdkVersion, 26);
assert.equal(manifest["app-plus"].distribute.android.targetSdkVersion, 35);
const builtManifest = JSON.parse(
  fs.readFileSync(path.join(dist, "manifest.json"), "utf8"),
);
assert.equal(
  manifest.appid,
  "__UNI__4275A0F",
  "Use the application ID registered by the user",
);
assert.equal(
  builtManifest.id,
  manifest.appid,
  "Built APP must preserve the configured real AppID",
);
assert.equal(
  builtManifest.version.name,
  manifest.versionName,
  "Built APP version must match manifest",
);
assert.equal(
  String(builtManifest.version.code),
  String(manifest.versionCode),
  "Built APP versionCode must match manifest",
);
const packageJson = JSON.parse(
    fs.readFileSync(path.join(root, "package.json"), "utf8"),
  ),
  packageLock = JSON.parse(
    fs.readFileSync(path.join(root, "package-lock.json"), "utf8"),
  );
const { versionName, packageVersion } = require("./release-version.cjs").versionForBuild(Number(manifest.versionCode));
assert.equal(manifest.versionName, versionName);
assert.equal(packageJson.version, packageVersion);
assert.equal(packageLock.version, packageVersion);
assert.equal(packageLock.packages[""].version, packageVersion);
const report = {
  verifiedAt: new Date().toISOString(),
  resourceBuildVerified: true,
  configuredAppId: manifest.appid,
  builtAppId: builtManifest.id,
  versionName: manifest.versionName,
  versionCode: String(manifest.versionCode),
  actualUtsProxies: methods,
  nativeCompatibilityProxies: compatibilityMethods,
  generatedKotlinSha256: sha(
    path.join(dist, "uni_modules/deqin-host/utssdk/app-android/src/index.kt"),
  ),
  aarSha256: sha(builtAar),
  minSdk: 26,
  targetSdk: 35,
  scope:
    "Verifies APP resources and generated UTS bridge; does not prove signed APK, DCloud runtime loading or physical printer/PLC acceptance.",
};
const expectedProfile = process.argv.includes("--development")
  ? "development"
  : "production";
assert.equal(
  deploymentProof.profile,
  expectedProfile,
  "Explicitly select development verification; production must never silently accept an internal package",
);
assert.equal(
  deploymentProof.entrySha256,
  sha(path.join(dist, "app-service.js")),
  "Deployment proof must match the actual compiled APP resources",
);
assert.equal(deploymentProof.versionName, manifest.versionName);
assert.equal(deploymentProof.encryptedLoginRequired, true);
if (expectedProfile === "development") {
  const { spawnSync } = require("node:child_process");
  const check = spawnSync(
    process.execPath,
    ["--import", "tsx", "--input-type=module", "-e", `
      import { loadEnv } from 'vite';
      import { resolveDeployment } from './src/domain/deployment.ts';
      const config = resolveDeployment(loadEnv('development', process.cwd(), ''), 'development', 'app');
      process.stdout.write(JSON.stringify({ apiBaseUrl: config.apiBaseUrl }));
    `],
    { cwd: root, env: process.env, encoding: "utf8" },
  );
  assert.equal(check.status, 0, "Current development configuration must pass the deployment rules");
  const currentDeployment = JSON.parse(check.stdout);
  assert.equal(
    deploymentProof.apiBaseUrl,
    currentDeployment.apiBaseUrl,
    "Development resources must match the currently configured API address",
  );
} else {
  const { PRODUCTION } = require("./release-type.cjs");
  assert.equal(deploymentProof.apiBaseUrl, PRODUCTION.lan, "正式 APP 默认连接生产内网");
  assert.equal(deploymentProof.updateBaseUrl, PRODUCTION.public, "正式 APP 更新使用公网 HTTPS");
}
report.deployment = deploymentProof;
fs.mkdirSync(evidenceDirectory, { recursive: true });
fs.writeFileSync(
  path.join(evidenceDirectory, "app-resource-verification.json"),
  JSON.stringify(report, null, 2),
);
console.log(
  "APP resource verification PASS: real UTS proxies, explicit native numeric conversion and matching AAR.",
);
