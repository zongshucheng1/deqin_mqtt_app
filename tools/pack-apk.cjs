const fs = require("node:fs");
const path = require("node:path");
const { parseArgs } = require("node:util");
const { PRODUCTION, readJson, updateConfig } = require("./release-type.cjs");
const { publicDeployment, snapshot, restore } = require("./release-source.cjs");
const { build } = require("./release-build.cjs");
const { FIRST_BUILD } = require("./release-version.cjs");

function buildNumber(args, minimum) {
  const { values } = parseArgs({ args, options: { build: { type: "string", multiple: true } } });
  const raw = values.build?.[0];
  if (values.build?.length !== 1 || !/^[1-9]\d{0,9}$/.test(raw) ||
      !Number.isSafeInteger(minimum) || +raw < Math.max(FIRST_BUILD, minimum) || +raw > 2100000000) {
    throw new Error("请指定一个有效构建号，例如 npm run pack:apk -- --build 1。构建号不得低于源码版本。");
  }
  return +raw;
}

async function pack(root, args) {
  const buildNo = buildNumber(args, Number(readJson(path.join(root, "src/manifest.json")).versionCode));
  const deployment = await publicDeployment(root);
  const config = updateConfig(root, deployment);
  if (deployment.VITE_API_BASE_URL !== PRODUCTION.lan || deployment.VITE_APP_UPDATE_BASE_URL !== PRODUCTION.public ||
      config.baseUrl !== PRODUCTION.public || !config.publicKey) {
    throw new Error(`请核对独立的更新公钥、业务地址 ${PRODUCTION.lan} 和更新地址 ${PRODUCTION.public}`);
  }
  const home = path.join(root, ".offline-build");
  const archive = path.join(home, "update-history");
  const output = path.join(home, "apk");
  fs.mkdirSync(output, { recursive: true });
  const sourceRef = snapshot(root, archive, deployment);
  const folder = fs.mkdtempSync(path.join(output, buildNo + "-"));
  const project = path.join(folder, "project");
  console.log("本地构建目录 " + folder);
  restore(archive, sourceRef, project, deployment);
  const filename = build(root, project, { buildNo, sourceRef }, deployment);
  console.log("APK 本地校验通过，未上传、未发布。请在测试机验证后由 admin 在系统管理 → APP 版本管理中手动上传。\n" + filename);
  return filename;
}

if (require.main === module) {
  pack(path.resolve(__dirname, ".."), process.argv.slice(2)).catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
module.exports = { buildNumber, pack };
