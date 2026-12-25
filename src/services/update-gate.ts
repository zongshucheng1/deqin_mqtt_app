import { ref, shallowRef } from "vue";

/** A mandatory release may finish exactly the work already open, never a newly opened page. */
export type WorkInProgress = {
  kind: "entry" | "scan" | "checkout" | "verify";
  scope: () => string;
  active: () => boolean;
  id: () => string;
};
const blocked = "请先更新 APP 再开始新作业。已有单据仍可查看，原提交结果仍可核对。";
export const mandatoryUpdate = ref(false);
export const installationLocked = ref(false);
export const activeWrites = ref(0);
const work: WorkInProgress[] = [];
type Allowance = { owner: WorkInProgress; scope: string; id: string; nextId?: string };
const allowance = shallowRef<Allowance>();

export function registerWork(item: WorkInProgress) {
  const grace = allowance.value;
  if (item.kind === "checkout" && grace?.owner.kind === "scan" && grace.nextId &&
      grace.nextId === item.id() && grace.scope === item.scope()) {
    allowance.value = { owner: item, scope: grace.scope, id: item.id() };
  }
  work.push(item);
  return () => {
    const i = work.indexOf(item);
    if (i >= 0) work.splice(i, 1);
    if (allowance.value?.owner === item) dropWorkAllowance();
  };
}
export function requireUpdate(required: boolean) {
  if (required === mandatoryUpdate.value) return;
  dropWorkAllowance();
  if (required) {
    const owner = work[work.length - 1];
    if (owner?.active() && owner.scope())
      allowance.value = { owner, scope: owner.scope(), id: owner.id() };
  }
  mandatoryUpdate.value = required;
}

export function canContinue(item: WorkInProgress) {
  const grace = allowance.value;
  return !installationLocked.value && (!mandatoryUpdate.value ||
    (grace?.owner === item && grace.scope === item.scope() && grace.id === item.id()));
}
export function dropWorkAllowance() { allowance.value = undefined; }
export function allowNavigation(page: string, query: string) {
  if (installationLocked.value) return false;
  if (!mandatoryUpdate.value || !["entry", "scan", "checkout"].includes(page)) return true;
  const grace = allowance.value;
  if (page === "checkout" && grace?.owner.kind === "scan" && canContinue(grace.owner)) {
    const id = /(?:^|&)id=(\d+)(?:&|$)/.exec(query)?.[1];
    if (id && !grace.nextId) {
      grace.nextId = id;
      return true;
    }
  }
  uni.showToast({ title: blocked, icon: "none" });
  return false;
}

function currentWrite(grace: Allowance, path: string) {
  const { kind } = grace.owner;
  if (kind === "entry") return path === "/inout/records";
  if (kind === "checkout") return path === "/inout/records/" + grace.id + "/outbound";
  if (kind === "verify") return path === "/inout/print-jobs/" + grace.id + "/verify";
  return false;
}
export function assertAllowedWrite(path: string, scope?: string) {
  if (installationLocked.value) throw new Error("正在应用更新，请稍候");
  if (!mandatoryUpdate.value) return;
  const grace = allowance.value;
  // An existing entry can still select its warehouse and printer before submitting it.
  if (grace && (scope == null || scope === grace.scope) && canContinue(grace.owner) && (
      currentWrite(grace, path) ||
      (grace.owner.kind === "entry" && ["/inout/work-preferences", "/inout/storage-area-preference"].includes(path)) ||
      (grace.owner.kind === "checkout" && path === "/inout/work-preferences")
  )) return;
  throw new Error(blocked);
}
export function finishWrite(path: string, scope: string) {
  const grace = allowance.value;
  // A session refresh can temporarily hide the active factory while a response arrives.
  if (grace && scope === grace.scope && currentWrite(grace, path)) dropWorkAllowance();
}
