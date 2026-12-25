import { reactive, ref, watch } from "vue";
import {
  compatibleManifest, isApplied, nextPolicy, parseDecision, requiresUpgrade, sameRelease,
  validInstallWindow, type Offer, type Policy, type RunningApp, type Stage, type Staged,
  type UpdateEvent,
} from "../domain/app-update";
import { activeWrites, installationLocked, requireUpdate } from "./update-gate";

type Saved = {
  installId: string;
  registered?: boolean;
  policy: Policy;
  pending?: Staged;
  installing?: Staged;
  failedHash?: string;
  events: UpdateEvent[];
};
export interface UpdatePorts {
  info(): Promise<RunningApp>;
  read(): Saved | undefined;
  save(value: Saved): void;
  scope(): string;
  routes(): string[];
  ticket(app: RunningApp): Promise<string | undefined>;
  post(action: "register" | "check" | "confirm" | "report", body: object): Promise<unknown>;
  verify(offer: Offer): Promise<void>;
  stage(offer: Offer, allowDownload: boolean): Promise<{ file: string; canInstall: boolean }>;
  install(file: string): Promise<void>;
  launch(action: "settings" | "install", hash: string): string;
  restart(): void;
  confirm(message: string): Promise<boolean>;
}
export const update = reactive({
  enabled: false, unavailableReason: "", phase: "idle" as "idle" | "checking" | "downloading" | "installing",
  ready: false, message: "", notes: "", version: "", action: "", installId: "", apkCode: 0, resourceCode: 0,
});
export const startingUpdate = ref(false);
export const latestVersionMessage = "已是最新版本";
const pollInterval = 5 * 60 * 1000;
const makeId = () => Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 13);
class CheckFailure extends Error {}
const offline = "暂时无法检查更新，请稍后重试";
const changed = "版本已调整或暂停，请重新检查更新";
const later = "请先完成当前操作，再到「我的 → 应用更新」继续";
const clearOffer = () => Object.assign(update, { ready: false, notes: "", version: "", action: "", message: "" });

// A write can begin and end while the server or native file checker is working.
function trackWrites() {
  let idle = !activeWrites.value;
  const stop = watch(activeWrites, count => { if (count) idle = false; }, { flush: "sync" });
  return { safe: () => idle, stop };
}
export class UpdateController {
  private app!: RunningApp;
  private saved!: Saved;
  private foreground = true;
  private epoch = 0;
  private running?: Promise<void>;
  private timer?: ReturnType<typeof setTimeout>;
  private flushing = false;
  private externalInstall = false;
  private resumeRestart?: () => void;
  private initializing?: Promise<void>;
  private launched = false;
  private lastScope = "";
  private runEpoch = 0;
  private needsCheck = false;

  constructor(private readonly ports: UpdatePorts) {}

  private persist() { this.ports.save(this.saved); }
  private async identify() {
    this.app = await this.ports.info();
    const previous = this.ports.read();
    this.saved = previous?.installId === this.app.installId ? previous : {
      installId: this.app.installId, events: [],
      policy: { revision: 0, minRequiredBuild: 0, mandatory: false },
    };
    const { apkCode, resourceCode, installId } = this.app;
    Object.assign(update, { apkCode, resourceCode, installId });
    requireUpdate(requiresUpgrade(this.saved.policy, this.app));
    const attempted = this.saved.installing;
    if (attempted) {
      this.saved.installing = undefined;
      if (isApplied(attempted, this.app)) {
        this.saved.pending = undefined;
        this.saved.failedHash = undefined;
        this.record(attempted, "APPLIED");
      } else {
        this.saved.failedHash = attempted.sha256;
        this.record(attempted, "FAILED", "VERSION_NOT_CHANGED");
      }
    }
    if (this.saved.pending && this.saved.pending.targetBuild <= Math.max(apkCode, resourceCode))
      this.saved.pending = undefined;
    this.persist();
  }

  /** The login page waits only for a previously staged WGT, never a new network download. */
  start() {
    update.unavailableReason = "";
    update.enabled = true;
    clearOffer();
    const launchEpoch = this.epoch;
    const firstLaunch = !this.launched;
    this.launched = true;
    const previous = this.ports.read();
    const pending = previous?.pending;
    if (previous?.policy.mandatory) requireUpdate(true);
    startingUpdate.value = firstLaunch && pending?.action === "WGT" && !previous?.installing &&
      pending.sha256 !== previous?.failedHash;
    const cold = startingUpdate.value ? trackWrites() : undefined;
    this.initializing = this.identify().catch(() => {
      update.message = "无法读取本机更新信息，请联系管理员";
      startingUpdate.value = false;
      this.initializing = undefined;
      this.schedule();
    });
    // Never install after the user has been allowed through to login. A slow or offline
    // confirmation can finish later as a check, but loses the right to restart this process.
    let timeout: ReturnType<typeof setTimeout> | undefined;
    const fallback = new Promise<void>(resolve => {
      if (!startingUpdate.value) return;
      timeout = setTimeout(() => {
        if (installationLocked.value) return;
        this.epoch++;
        if (this.running) this.needsCheck = true;
        startingUpdate.value = false;
        resolve();
      }, 5000);
    });
    const ready = this.initializing.then(async () => {
      if (!this.initializing) return;
      if (startingUpdate.value && launchEpoch === this.epoch && cold?.safe() && this.saved.pending) {
        try {
          await this.run("cold", cold.safe);
        } finally {
          startingUpdate.value = false;
        }
      } else {
        startingUpdate.value = false;
        void this.run("auto");
      }
    });
    return Promise.race([ready, fallback]).finally(() => {
      clearTimeout(timeout);
      cold?.stop();
    });
  }
  private record(p: Staged, stage: Stage, errorCode?: string) {
    this.saved.events.push({
      eventId: makeId(), releaseId: p.releaseId, attemptId: p.attemptId, stage,
      errorCode, apkCode: this.app.apkCode, resourceCode: this.app.resourceCode,
    });
    this.saved.events = this.saved.events.slice(-100);
    this.persist();
    void this.flush();
  }
  private async flush() {
    if (this.flushing || !this.saved.registered) return;
    this.flushing = true;
    try {
      while (this.saved.events.length) {
        const event = this.saved.events[0];
        await this.ports.post("report", { installId: this.app.installId, ...event });
        this.saved.events = this.saved.events.filter(e => e.eventId !== event.eventId);
        this.persist();
      }
    } catch { /* Keep the original event id for the next successful contact. */ }
    finally { this.flushing = false; }
  }
  private schedule() {
    clearTimeout(this.timer);
    if (this.foreground && !installationLocked.value)
      this.timer = setTimeout(() => this.requestCheck(), pollInterval);
  }
  hide() {
    this.foreground = false;
    this.epoch++;
    clearTimeout(this.timer);
  }
  show() {
    if (this.foreground) return;
    this.foreground = true;
    if (this.resumeRestart) {
      this.resumeRestart();
      this.resumeRestart = undefined;
      return;
    }
    if (this.externalInstall && this.saved?.installing) {
      const p = this.saved.installing;
      this.saved.installing = undefined;
      this.externalInstall = false;
      this.saved.failedHash = p.sha256;
      this.record(p, "FAILED", "INSTALL_NOT_COMPLETED");
      update.message = "安装尚未完成，可再次点击更新";
    }
    this.requestCheck();
  }
  requestCheck() {
    if (!this.foreground || installationLocked.value) return;
    if (!this.initializing) {
      // Retrying a transient native-info failure must not reopen the cold-start window.
      void this.start();
      return;
    }
    if (!this.app) return;
    if (this.running) {
      if (this.epoch !== this.runEpoch || this.lastScope !== this.ports.scope()) this.needsCheck = true;
    }
    else void this.run("auto");
  }
  sessionChanged(check = true) {
    // A → B → A must invalidate the first confirmation even if the final scope looks identical.
    this.epoch++;
    clearOffer();
    if (check) this.requestCheck();
  }

  private async run(mode: "auto" | "manual" | "cold", safe = () => false): Promise<void> {
    if (this.running) return this.running;
    if (!this.foreground || installationLocked.value || !this.app) return;
    this.needsCheck = false;
    this.lastScope = this.ports.scope();
    const epoch = this.runEpoch = this.epoch;
    const current = () => this.foreground && epoch === this.epoch && this.lastScope === this.ports.scope();
    this.running = (async () => {
      update.phase = "checking";
      try {
        if (!this.saved.registered) {
          await this.ports.post("register", { installId: this.app.installId });
          this.saved.registered = true;
          this.persist();
        }
        void this.flush();
        if (!current()) return;
        if (mode === "cold" && this.saved.pending) {
          await this.apply(this.saved.pending, () => current() && safe(), true);
        } else {
          const p = await this.fetch(current);
          if (!p || mode !== "manual") return;
          if (!current() || !safe()) throw new CheckFailure(later);
          const prompt = p.action === "APK" ? "将打开 Android 安装页面，请按系统提示确认安装。"
            : "更新后应用会自动重启，请先保存当前工作。";
          if (!await this.ports.confirm("版本 " + p.versionName + "\n" + prompt)) return;
          await this.apply(p, () => current() && safe(), false);
        }
      } catch (err) {
        if (current()) update.message = err instanceof CheckFailure ? err.message : offline;
      } finally {
        if (!installationLocked.value) update.phase = "idle";
        this.running = undefined;
        this.schedule();
        if (this.needsCheck && this.foreground && !installationLocked.value) this.requestCheck();
      }
    })();
    return this.running;
  }

  async manual(safe: () => boolean) {
    if (!this.initializing) { await this.start(); return; }
    await this.initializing;
    if (!this.app || !safe() || !validInstallWindow(this.ports.routes(), false)) {
      update.message = later;
      return;
    }
    const writes = trackWrites();
    try {
      await this.run("manual", () => safe() && writes.safe());
    } finally {
      writes.stop();
    }
  }

  private async decision(current: () => boolean, pending?: Staged) {
    const { installId, packageName, appId, apkCode, resourceCode, runtimeTag } = this.app;
    const trialTicket = await this.ports.ticket(this.app).catch(() => undefined);
    if (!current()) throw new CheckFailure(later);
    let data: unknown;
    try {
      data = await this.ports.post(pending ? "confirm" : "check", {
        installId, packageName, appId, apkCode, resourceCode, runtimeTag, trialTicket,
        nativeFingerprint: this.app.nativeFingerprint,
        ...(pending && { releaseId: pending.releaseId, revision: pending.revision }),
      });
    } catch (error) {
      // Registration is idempotent. Recover after an outage or a clean server installation.
      this.saved.registered = false;
      this.persist();
      // A 409 is intentionally indistinguishable from a failed request at the bridge.
      // Re-query once even after the cold-start timeout; the new check may unlock work
      // or download a replacement, but must never install during the same session.
      if (pending) this.needsCheck = true;
      throw error;
    }
    if (!current()) throw new CheckFailure(later);
    const decision = parseDecision(data);
    if (decision.action !== "NONE") {
      try {
        compatibleManifest(decision, this.app);
        await this.ports.verify(decision);
      } catch { throw new CheckFailure("更新签名或兼容性校验失败，已停止安装"); }
    }
    if (!current()) throw new CheckFailure(later);
    this.saved.policy = nextPolicy(this.saved.policy, decision);
    requireUpdate(requiresUpgrade(this.saved.policy, this.app));
    this.persist();
    return decision;
  }
  private clearPending() {
    this.saved.pending = undefined;
    clearOffer();
    this.persist();
  }
  private async fetch(current: () => boolean) {
    const offer = await this.decision(current);
    if (offer.action === "NONE") {
      this.clearPending();
      update.message = requiresUpgrade(this.saved.policy, this.app)
        ? "需要更新，暂时没有可安装的版本，请联系管理员" : latestVersionMessage;
      return;
    }
    const manifest = compatibleManifest(offer, this.app);
    const previous = this.saved.pending;
    const same = previous && sameRelease(offer, previous, manifest);
    const pending: Staged = same ? previous : {
      attemptId: makeId(), releaseId: offer.releaseId, revision: offer.revision, targetBuild: offer.targetBuild,
      apkCode: manifest.apkCode,
      action: offer.action, sha256: manifest.sha256, versionName: offer.versionName,
    };
    Object.assign(update, { ready: !!same, version: offer.versionName, notes: offer.notes || "", action: offer.action });
    if (!same) {
      this.saved.pending = undefined;
      this.record(pending, "DOWNLOADING");
      update.phase = "downloading";
      try {
        await this.ports.stage(offer, true);
      } catch {
        this.record(pending, "FAILED", "PACKAGE_VERIFICATION_OR_DOWNLOAD");
        throw new CheckFailure("下载或校验失败，已保留当前版本，可重试");
      }
      // A download already in progress can finish while the app is hidden. Close its
      // event pair and reuse the verified file only in the same account/factory scope.
      if (this.lastScope === this.ports.scope()) this.saved.pending = pending;
      this.record(pending, "DOWNLOADED");
      if (!current()) return;
      update.ready = true;
    }
    update.message = this.saved.failedHash === pending.sha256 ? "上次更新未完成，请手动重试"
      : offer.action === "APK" ? "安装包已下载，需要在 Android 系统页面确认安装。"
      : "更新已下载。下次完全关闭并重新打开应用时，将自动核对并更新。切回前台不会重启应用。";
    return pending;
  }

  private async apply(pending: Staged, current: () => boolean, cold: boolean) {
    const allowed = () => current() && validInstallWindow(this.ports.routes(), cold) && !activeWrites.value;
    if (!allowed()) throw new CheckFailure(later);
    const offer = await this.decision(current, pending);
    if (offer.action === "NONE" || !sameRelease(offer, pending, compatibleManifest(offer, this.app))) {
      this.clearPending();
      throw new CheckFailure(changed);
    }
    let ready;
    try { ready = await this.ports.stage(offer, false); }
    catch {
      this.clearPending();
      this.record(pending, "FAILED", "STAGED_FILE_INVALID");
      throw new CheckFailure("更新文件已失效，请重新检查更新");
    }
    if (!allowed()) throw new CheckFailure(later);
    if (pending.action === "APK" && !ready.canInstall) {
      update.message = this.ports.launch("settings", pending.sha256) === "SETTINGS"
        ? "请开启「允许来自此来源的应用」，返回后再次点安装" : "请在系统设置中允许本应用安装未知应用";
      return;
    }
    // A failed or cancelled attempt is terminal. Retrying reuses the verified file, not its attempt ID.
    if (pending.sha256 === this.saved.failedHash) {
      pending = { ...pending, attemptId: makeId() };
      this.saved.pending = pending;
    }
    this.saved.installing = pending;
    this.record(pending, "INSTALLING");
    update.phase = "installing";
    try {
      if (pending.action === "APK") {
        if (this.ports.launch("install", pending.sha256) !== "STARTED") throw new Error();
        this.externalInstall = true;
        update.message = "请在系统安装页面确认安装";
      } else {
        installationLocked.value = true;
        await this.ports.install(ready.file);
        // The user may have switched apps while the native runtime was writing the files.
        // Do not bring an app in the background back to the front to restart it.
        while (!this.foreground) await new Promise<void>(resolve => { this.resumeRestart = resolve; });
        this.ports.restart();
      }
    } catch {
      installationLocked.value = false;
      this.saved.failedHash = pending.sha256;
      this.saved.installing = undefined;
      this.record(pending, "FAILED", "INSTALL_FAILED");
      throw new CheckFailure("更新安装失败，请手动重试或联系管理员");
    }
  }
}

let instance: UpdateController | undefined;
let boot: Promise<void> | undefined;
export function initializeUpdates(ports: UpdatePorts) {
  if (instance) return;
  instance = new UpdateController(ports);
  boot = instance.start().catch(() => {
    startingUpdate.value = false;
    update.message = "无法读取本机更新信息";
  });
}
export const beforeLogin = async () => { if (startingUpdate.value) await boot; };
export const updates = () => instance;
