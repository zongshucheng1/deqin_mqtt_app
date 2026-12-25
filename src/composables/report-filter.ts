import type { Direction } from "../domain/types";
import { copyFilter, type StatisticsFilter } from "../domain/statistics-filter";
import { useSession } from "../stores/session";

export interface ReportFilterOptions {
  context: "statistics" | "ledger" | "customer";
  validOnly?: boolean;
  fixedActor?: { id: string; name: string };
  fixedDirection?: Direction;
  fixedCustomer?: string;
}

export function openReportFilter(
  initial: StatisticsFilter,
  options: ReportFilterOptions,
  onApply: (filter: StatisticsFilter) => void,
  onFailure?: () => void,
) {
  const session = useSession();
  const scope = session.currentScope();
  if (!scope) {
    onFailure?.();
    return;
  }
  const seed = copyFilter(initial);
  uni.navigateTo({
    url: "/pages/statistics-filter/index",
    events: {
      apply(selected: StatisticsFilter) {
        if (scope === session.currentScope()) onApply(copyFilter(selected));
      },
    },
    success(res) {
      res.eventChannel.emit("initial", seed, options);
    },
    fail: onFailure,
  });
}
