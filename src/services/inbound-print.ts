import type { CreateRecord } from "../domain/types";
import { useSession } from "../stores/session";
import { api } from "./api";
import { createOperation, pendingWrites } from "./journal";

/** The backend resolves the current device or account preference in the inventory transaction. */
export async function submitInbound(data: CreateRecord) {
  const session = useSession(), scope = session.currentScope();
  if (!scope) throw new Error("登录身份或工厂已变化，请重新提交");
  const warehouseOperation = createOperation(data.warehouseType);
  const operation = createOperation(data.warehouseType, data.deviceId);
  const pending = pendingWrites().find(item => item.scope === scope && (
    item.operation === operation || item.operation === warehouseOperation ||
    (!data.deviceId && item.operation.startsWith(warehouseOperation + ":"))
  ));
  if (pending) {
    // Never rewrite an uncertain legacy request or create a second inventory record.
    if (pending.payload.printingMode !== "SERVER" || pending.operation !== operation)
      throw new Error("存在旧版待确认入库，请先到“我的→待确认操作”核对原结果，勿重复入库");
  }
  const printingMode = "SERVER" as const;
  const record = await api.create({ ...data, printingMode });
  if (scope !== session.currentScope()) throw new Error("登录身份或工厂已变化，请在原账号下核对已提交的入库结果");
  return { record, printingMode };
}
