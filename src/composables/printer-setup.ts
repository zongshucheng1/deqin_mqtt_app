import { computed, ref } from "vue";
import { api } from "../services/api";
import { useSession } from "../stores/session";
import { usePage } from "./page";
import { warehouses } from "../domain/warehouse";
import { targetsFor } from "../domain/print-target";
import type { PrintTarget, Warehouse } from "../domain/types";

export function usePrinterStatus() {
  const session = useSession();
  const allowed = computed(() => warehouses.filter(w => session.printTypes.includes(w.code)));
  const kind = ref<Warehouse>("RAW_WOOD");
  const targets = ref<PrintTarget[]>([]);
  const { loading, error, refresh } = usePage(async () => {
    if (!session.printTypes.includes(kind.value)) {
      if (!allowed.value.length) throw new Error("当前账号没有授权仓库");
      kind.value = allowed.value[0].code;
    }
    const scope = session.currentScope(), selected = kind.value;
    targets.value = [];
    const rows = targetsFor(await api.printTargets(selected), selected);
    if (scope && scope === session.currentScope() && selected === kind.value) targets.value = rows;
  });
  return { kind, allowed, targets, loading, error, refresh };
}
