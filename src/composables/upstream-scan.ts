import { onScopeDispose, ref, shallowRef, watchEffect } from "vue";
import type { Warehouse } from "../domain/types";

interface ScanTarget {
  scope: string;
  warehouse: Warehouse;
  deviceId: string;
  draft: object;
}

/** Keep a camera result with the originating draft while the page rechecks its permissions. */
export function useUpstreamScan(
  target: () => ScanTarget | undefined,
  lookup: (warehouse: Warehouse, deviceId: string, code: string) => Promise<{ recordNo: string }>,
  apply: (recordNo: string) => void,
) {
  const busy = ref(false), error = ref("");
  const active = shallowRef<ScanTarget>();
  const pending = shallowRef<() => void>();
  let revision = 0;
  function cancel() {
    revision++;
    active.value = undefined;
    pending.value = undefined;
    busy.value = false;
    error.value = "";
  }
  onScopeDispose(cancel);
  watchEffect(() => {
    const origin = active.value, current = target(), deliver = pending.value;
    if (!origin || !current) return;
    if (origin.scope !== current.scope || origin.draft !== current.draft ||
        origin.deviceId !== current.deviceId || origin.warehouse !== current.warehouse) {
      cancel();
    } else if (deliver) {
      pending.value = undefined;
      deliver();
    }
  });

  function begin() {
    const origin = target();
    if (!origin?.scope || !origin.deviceId || busy.value) return;
    const attempt = ++revision;
    active.value = origin;
    busy.value = true;
    error.value = "";
    function whenReady(action: () => void) {
      if (revision === attempt) pending.value = action;
    }
    function fail(message: string) {
      if (revision !== attempt) return;
      cancel();
      error.value = message;
    }
    return {
      fail,
      decoded(code: string) {
        if (!code) { fail("二维码内容为空，请重新扫描"); return; }
        whenReady(() => {
          void lookup(origin.warehouse, origin.deviceId, code).then(
            result => whenReady(() => { apply(result.recordNo); cancel(); }),
            cause => whenReady(() => fail(cause instanceof Error ? cause.message : String(cause))),
          );
        });
      },
    };
  }
  return { begin, cancel, busy, error };
}

export type UpstreamScanner = ReturnType<typeof useUpstreamScan>;
