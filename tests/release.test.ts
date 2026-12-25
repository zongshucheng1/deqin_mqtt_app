import { test } from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const { APP_ID, PRODUCTION, publicKeyFingerprint, sha256, updateConfig, readJson } = require("../tools/release-type.cjs");
const { writeVersion } = require("../tools/release-version.cjs");
const { exportWww, packWgt } = require("../tools/pack-wgt.cjs");
const { verifyWgt } = require("../tools/verify-wgt.cjs");
const { buildNumber } = require("../tools/pack-apk.cjs");
const { buildEnvironment, releaseMetadata } = require("../tools/release-build.cjs");
const { restore, snapshot } = require("../tools/release-source.cjs");
const { publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
const pem = publicKey.export({ type: "spki", format: "pem" }).toString();
const root = path.resolve(import.meta.dirname, "..");
const env = { VITE_APP_UPDATE_PUBLIC_KEY: pem };
test("本机仅接受单个明确的构建号，不能用打包命令指定发布操作", () => {
  assert.equal(buildNumber(["--build", "1"], 1), 1);
  assert.equal(buildNumber(["--build=2100000000"], 1), 2100000000);
  for (const args of [[], ["--build", "0"], ["--build", "1.0"], ["--build", "01"], ["--build", "2100000001"],
    ["--build", "1", "--build", "2"], ["--build", "1", "--force"], ["--resume", "123"]]) {
    assert.throws(() => buildNumber(args, 1));
  }
  assert.throws(() => buildNumber(["--build", "1"], 2));
  assert.ok(!Object.keys(readJson(path.join(root, "package.json")).scripts).some(k => k.startsWith("release")));
});

test("签名前生成限定字段，拒绝缺失指纹、非正式环境及错误地址", () => {
  const proof = { profile: "production", releaseReady: true, sourceRef: "a".repeat(64), runtimeTag: "5.0",
    entrySha256: "b".repeat(64), nativeFingerprint: "c".repeat(64), updateKeySha256: publicKeyFingerprint(pem),
    apiBaseUrl: PRODUCTION, updateBaseUrl: PRODUCTION, output: root, other: "sensitive" };
  assert.deepEqual(releaseMetadata(proof), {
    schemaVersion: 1, sourceRef: proof.sourceRef, runtimeTag: "5.0", nativeFingerprint: proof.nativeFingerprint,
    entrySha256: proof.entrySha256, environment: "production",
    updatePublicKeySha256: sha256(publicKey.export({ type: "spki", format: "der" })),
  });
  for (const patch of [{ releaseReady: false }, { profile: "development" }, { sourceRef: "" }, { updateKeySha256: "broken" },
    { apiBaseUrl: "https://api.invalid" }, { updateBaseUrl: "" }]) assert.throws(() => releaseMetadata({ ...proof, ...patch }));
});

test("发布构建只注入独立公钥，部署改动影响原生指纹，私钥及令牌不传给子进程", () => {
  const a = updateConfig(root, env);
  const b = updateConfig(root, { ...env, VITE_APP_UPDATE_BASE_URL: "https://updates.example.test/api" });
  assert.notEqual(a.nativeFingerprint, b.nativeFingerprint);
  assert.throws(() => updateConfig(root, { ...env, VITE_AUTH_RSA_PUBLIC_KEY: pem }));
  assert.throws(() => updateConfig(root, { ...env, VITE_APP_UPDATE_BASE_URL: "http://127.0.0.1" }));
  const child = buildEnvironment(env, { sourceRef: "a".repeat(64) });
  assert.ok(!Object.keys(child).some(k => /TOKEN|SIGN_KEY|PASSWORD|SIGNING_PROPERTIES/.test(k)));
  assert.equal(child.VITE_APP_UPDATE_PUBLIC_KEY, pem);
});

test("只在隔离目录同步三个版本文件，历史来源必须为本机可信摘要", t => {
  const dest = fs.mkdtempSync(path.join(os.tmpdir(), "deqin-version-"));
  t.after(() => fs.rmSync(dest, { recursive: true, force: true }));
  fs.mkdirSync(path.join(dest, "src"));
  for (const file of ["package.json", "package-lock.json", "src/manifest.json"]) fs.copyFileSync(path.join(root, file), path.join(dest, file));
  const file = path.join(dest, "src/manifest.json");
  const current = readJson(file);
  assert.equal(current.versionName, "1." + (current.versionCode - 1));
  fs.writeFileSync(file, JSON.stringify({ ...current, versionCode: 1, versionName: "1.0" }));
  for (const [buildNo, versionName] of [[1, "1.0"], [2, "1.1"], [3, "1.2"], [11, "1.10"]] as const) {
    assert.deepEqual(writeVersion(dest, buildNo), { buildNo, versionName, resourceCode: buildNo });
    assert.equal(readJson(file).versionCode, buildNo);
    assert.equal(readJson(file).versionName, versionName);
    const lock = readJson(path.join(dest, "package-lock.json"));
    assert.equal(lock.version, versionName + ".0");
    assert.equal(lock.packages[""].version, versionName + ".0");
    assert.equal(readJson(path.join(dest, "package.json")).version, versionName + ".0");
    assert.throws(() => writeVersion(dest, buildNo - 1));
  }
  assert.throws(() => restore(dest, "../active", dest, env));
  assert.throws(() => restore(dest, "b".repeat(64), dest, env));
});

test("WGT 跟同次导出逐文件一致，清单在根目录，排除原生文件和调试脚本", t => {
  const dist = fs.mkdtempSync(path.join(os.tmpdir(), "deqin-wgt-"));
  t.after(() => fs.rmSync(dist, { recursive: true, force: true }));
  const source = path.join(dist, "input"), www = path.join(dist, "www"), file = path.join(dist, "app.wgt");
  fs.mkdirSync(path.join(source, "uni_modules"), { recursive: true });
  fs.writeFileSync(path.join(source, "uni_modules", "bridge.aar"), "native");
  fs.writeFileSync(path.join(source, "manifest.json"), JSON.stringify({ id: APP_ID, version: { code: 2, name: "1.1" } }));
  for (const name of ["app-service.js", "app-config-service.js", "app-config.js", "__uniappview.html"]) fs.writeFileSync(path.join(source, name), name);
  const expected = { buildNo: 2, versionName: "1.1", entrySha256: sha256("app-service.js") };
  assert.equal(exportWww(source, www, expected).size, 5);
  assert.equal(packWgt(file, www, expected).fileCount, 5);
  assert.throws(() => verifyWgt(file, www, { ...expected, buildNo: 3 }));
  fs.writeFileSync(path.join(www, "app-config.js"), "tampered");
  assert.throws(() => verifyWgt(file, www, expected));
  fs.writeFileSync(path.join(www, "debug.map"), "debug");
  assert.throws(() => verifyWgt(file, www, expected), /非运行资源/);
});

test("隔离构建从当前快照取源，拒绝篡改与部署配置漂移", t => {
  const temp = fs.mkdtempSync(path.join(os.tmpdir(), "deqin-source-"));
  t.after(() => fs.rmSync(temp, { recursive: true, force: true }));
  const archive = path.join(temp, "archive"), original = path.join(temp, "original");
  const ref = snapshot(root, archive, env);
  restore(archive, ref, original, env);
  assert.throws(() => restore(archive, ref, path.join(temp, "changed"), {}), /摘要/);
  fs.appendFileSync(path.join(archive, ref, "src/App.vue"), "<!-- changed -->");
  assert.throws(() => restore(archive, ref, path.join(temp, "invalid"), env), /摘要/);
});
