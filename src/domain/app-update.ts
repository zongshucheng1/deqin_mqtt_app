/** The installed Android package and active uni-app resources have independent versions. */
export interface RunningApp {
  installId: string;
  packageName: string;
  appId: string;
  apkCode: number;
  resourceCode: number;
  runtimeTag: string;
  nativeFingerprint: string;
}
export type PackageKind = "APK" | "WGT";
export interface PackageManifest {
  packageName: string;
  appId: string;
  packageType: PackageKind;
  buildNo: number;
  versionName: string;
  apkCode: number;
  resourceCode: number;
  minApkCode: number;
  maxApkCode: number;
  runtimeTag: string;
  nativeFingerprint: string;
  bytes: number;
  sha256: string;
  sourceRef: string;
}
export interface Decision {
  action: "NONE" | PackageKind;
  revision: number;
  mandatory: boolean;
  minRequiredBuild: number;
}
export interface Offer extends Decision {
  action: PackageKind;
  releaseId: string;
  targetBuild: number;
  versionName: string;
  notes?: string;
  url: string;
  /** Exact signed UTF-8 text, never serialize a parsed manifest to verify it. */
  manifest: string;
  signature: string;
}
export interface Policy {
  revision: number;
  minRequiredBuild: number;
  mandatory: boolean;
}
export interface Staged {
  releaseId: string;
  revision: number;
  targetBuild: number;
  apkCode: number;
  action: PackageKind;
  sha256: string;
  attemptId: string;
  versionName: string;
}
export type Stage = "DOWNLOADING" | "DOWNLOADED" | "INSTALLING" | "APPLIED" | "FAILED";
export interface UpdateEvent {
  attemptId: string;
  eventId: string;
  releaseId: string;
  stage: Stage;
  errorCode?: string;
  apkCode: number;
  resourceCode: number;
}
const integer = (value: number) => Number.isSafeInteger(value) && value > 0 && value <= 2147483647;
const hex = /^[0-9a-f]{64}$/;
function valid(ok: unknown): asserts ok {
  if (!ok) throw new Error("版本信息不完整或不兼容，请联系管理员");
}
export function parseDecision(data: unknown): Offer | (Decision & { action: "NONE" }) {
  const d = data as Offer | (Decision & { action: "NONE" });
  valid(d && Number.isSafeInteger(d.revision) && d.revision >= 0 && typeof d.mandatory === "boolean");
  valid(d.minRequiredBuild === 0 || integer(d.minRequiredBuild));
  if (d.action === "NONE") return d;
  valid((d.action === "APK" || d.action === "WGT") && integer(d.targetBuild));
  valid(typeof d.releaseId === "string" && !!d.releaseId && typeof d.versionName === "string" && !!d.versionName);
  valid(typeof d.manifest === "string" && typeof d.signature === "string" && !!d.signature);
  valid(typeof d.url === "string" && /^https:\/\/[^/?#@\s]+\/[^#\s]+$/.test(d.url));
  return d;
}
export function compatibleManifest(offer: Offer, app: RunningApp): PackageManifest {
  const m = JSON.parse(offer.manifest) as PackageManifest;
  valid(m && m.packageName === app.packageName && m.appId === app.appId);
  valid(m.packageType === offer.action && m.buildNo === offer.targetBuild && integer(m.buildNo));
  valid(m.resourceCode === m.buildNo && m.versionName === offer.versionName && !!m.versionName);
  valid(m.buildNo > Math.max(app.apkCode, app.resourceCode));
  valid(integer(m.apkCode) && integer(m.minApkCode) && integer(m.maxApkCode));
  valid(m.minApkCode <= app.apkCode && app.apkCode <= m.maxApkCode);
  valid(integer(m.bytes) && m.bytes <= 200 * 1024 * 1024);
  valid([m.sha256, m.nativeFingerprint, m.sourceRef].every(value => typeof value === "string" && hex.test(value)));
  if (m.packageType === "WGT") {
    valid(m.runtimeTag === app.runtimeTag && m.nativeFingerprint === app.nativeFingerprint);
    valid(m.apkCode === m.minApkCode && m.apkCode === m.maxApkCode);
  } else {
    valid(m.apkCode === m.buildNo);
  }
  return m;
}
export function sameRelease(offer: Offer, staged: Staged, meta: PackageManifest) {
  return staged.releaseId === offer.releaseId && staged.revision === offer.revision &&
    staged.targetBuild === offer.targetBuild && staged.action === offer.action &&
    staged.apkCode === meta.apkCode && staged.sha256 === meta.sha256 && staged.versionName === meta.versionName;
}
export function isApplied(staged: Staged, app: RunningApp) {
  return app.resourceCode === staged.targetBuild && app.apkCode === staged.apkCode;
}
export function requiresUpgrade(rule: Policy, app: RunningApp) {
  return rule.mandatory && (!rule.minRequiredBuild ||
    Math.max(app.apkCode, app.resourceCode) < rule.minRequiredBuild);
}
export function nextPolicy(previous: Policy, response: Decision): Policy {
  valid(response.revision >= previous.revision);
  // An absent package, an error or an old cached response cannot revoke a known block.
  if (previous.mandatory && !response.mandatory && previous.revision === response.revision) return previous;
  return { revision: response.revision, minRequiredBuild: response.minRequiredBuild, mandatory: response.mandatory };
}
export function validInstallWindow(routes: string[], cold: boolean) {
  return cold ? routes.length === 0 || (routes.length === 1 && routes[0] === "pages/login/index")
    : routes.length === 1 && routes[0] === "pages/mine/index";
}
