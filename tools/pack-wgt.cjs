const fs = require("node:fs");
const path = require("node:path");
const AdmZip = require("adm-zip");
const { files } = require("./release-type.cjs");
const { verifyWgt, resourceSet } = require("./verify-wgt.cjs");

function exportWww(dist, www, expected) {
  // The app-plus compiler emits generated Kotlin/Swift and AAR files next to www.
  // They are inputs to the Android shell only.
  fs.mkdirSync(www);
  files(dist, ".", relative => {
    if (relative.startsWith("./uni_modules/")) return;
    const target = path.join(www, relative);
    fs.mkdirSync(path.dirname(target), { recursive: true });
    fs.copyFileSync(path.join(dist, relative), target, fs.constants.COPYFILE_EXCL);
  });
  return resourceSet(www, expected);
}

function packWgt(filename, www, expected) {
  const zip = new AdmZip();
  for (const [name, data] of resourceSet(www, expected)) {
    zip.addFile(name, data);
    zip.getEntry(name).header.time = new Date(2000, 0, 1);
  }
  fs.writeFileSync(filename, zip.toBuffer(), { flag: "wx" });
  return verifyWgt(filename, www, expected);
}
module.exports = { exportWww, packWgt };
