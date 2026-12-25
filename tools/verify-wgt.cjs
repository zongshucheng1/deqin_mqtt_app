const path = require("node:path");
const fs = require("node:fs");
const AdmZip = require("adm-zip");
const { APP_ID, files, readJson, sha256 } = require("./release-type.cjs");

function resourceSet(www, expected) {
  const manifest = readJson(path.join(www, "manifest.json"));
  if (manifest.id !== APP_ID || Number(manifest.version?.code) !== expected.buildNo ||
      manifest.version?.name !== expected.versionName) throw new Error("运行资源 AppID 或版本错误");
  const resources = new Map();
  files(www, ".", relative => {
    const name = relative.replace(/^\.\//, "");
    if (/(?:^|\/)(?:\.|uni_modules(?:\/|$)|node_modules(?:\/|$))|\\|:|(?:^|\/)(?:debug|private|secret|credential)[-_./]|\.map$/i.test(name) ||
        !/\.(?:html|js|css|json|png|jpe?g|gif|webp|svg|ico|ttf|otf|woff2?|mp3|wav|mp4|wasm)$/i.test(name)) {
      throw new Error("禁止发布非运行资源 " + name);
    }
    const data = fs.readFileSync(path.join(www, name));
    if (/\.(?:html|js|json|css)$/i.test(name) &&
        /-----BEGIN [A-Z ]*PRIVATE KEY-----(?:\\[nr]|[\sA-Za-z0-9+=/]){120,}|sourceMappingURL=data:|DEQIN_BUILD_PROFILE=internal-usb/.test(data.toString())) {
      throw new Error("运行文件含调试或敏感内容 " + name);
    }
    resources.set(name, data);
  });
  for (const name of ["app-service.js", "app-config-service.js", "app-config.js", "__uniappview.html"]) {
    if (!resources.get(name)?.length) throw new Error("缺少运行资源 " + name);
  }
  if (sha256(resources.get("app-service.js")) !== expected.entrySha256) throw new Error("入口不属于本次任务");
  return resources;
}

function verifyWgt(filename, www, expected) {
  const resources = resourceSet(www, expected);
  const entries = new AdmZip(filename).getEntries();
  for (const entry of entries) {
    const source = resources.get(entry.entryName);
    if (!source || entry.isDirectory || entry.header.size !== source.length || !entry.getData().equals(source)) {
      throw new Error("WGT 输出不一致 " + entry.entryName);
    }
    resources.delete(entry.entryName);
  }
  if (resources.size) throw new Error("WGT 缺少运行文件");
  return { fileCount: entries.length, entrySha256: expected.entrySha256, resourceCode: expected.buildNo };
}
module.exports = { resourceSet, verifyWgt };
