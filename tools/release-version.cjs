const fs = require("node:fs");
const path = require("node:path");
const { readJson, APP_ID } = require("./release-type.cjs");

const FIRST_BUILD = 1;

function versionForBuild(buildNo) {
  if (!Number.isSafeInteger(buildNo) || buildNo < FIRST_BUILD || buildNo > 2100000000) {
    throw new Error("构建号超出允许范围");
  }
  const versionName = "1." + (buildNo - FIRST_BUILD);
  // Android 和资源清单显示两段版本，npm 包版本需符合三段式 SemVer。
  return { versionName, packageVersion: versionName + ".0" };
}

function writeVersion(root, buildNo) {
  const manifest = readJson(path.join(root, "src/manifest.json"));
  const { versionName, packageVersion } = versionForBuild(buildNo);
  if (manifest.appid !== APP_ID || !Number.isSafeInteger(Number(manifest.versionCode)) || buildNo < Number(manifest.versionCode)) {
    throw new Error("应用标识不符或版本低于构建输入");
  }
  const pkg = readJson(path.join(root, "package.json"));
  const lock = readJson(path.join(root, "package-lock.json"));
  pkg.version = lock.version = lock.packages[""].version = packageVersion;
  manifest.versionName = versionName;
  manifest.versionCode = buildNo;
  for (const [filename, data] of [["package.json", pkg], ["package-lock.json", lock], ["src/manifest.json", manifest]]) {
    fs.writeFileSync(path.join(root, filename), JSON.stringify(data, null, 2) + "\n");
  }
  return { buildNo, versionName, resourceCode: buildNo };
}
module.exports = { FIRST_BUILD, versionForBuild, writeVersion };
