import type { Duty, ProductionContext } from "../domain/production";
import { useSession } from "../stores/session";
import { ApiError, request } from "./http";
import { write, requestKey, createOperation } from "./journal";
import type {
  CreateRecord,
  StorageArea, AreaChange, ActiveDuty,
  WorkPreference, LedgerMovement, Direction, StationDuty, VoidRequest, CustomerShipment,
  Id,
  Label,
  Member,
  PageResult,
  PrintTarget,
  PrintJob,
  RecordItem,
  RecordQuery,
  Statistics,
  Warehouse,
  PlatformRoleOption,
} from "../domain/types";
import { assertRoleOptions } from "../domain/authorization";
import { factoryTimeZone } from "../domain/format";
const scoped = (payload: Record<string, unknown> = {}) => ({
  ...payload,
  factoryId: useSession().factoryId,
});
const mutation = <T>(
  op: string,
  path: string,
  method: "POST" | "PUT" | "DELETE",
  data: Record<string, unknown>,
) =>
  write<T>(
    useSession().currentScope(),
    op,
    "/inout" + path,
    method,
    scoped(data),
  );
// Versioned settings and account operations have no durable request ledger in the 19-table model.
// Read the resource after an ambiguous response; never persist passwords for later replay.
const settingWrite = <T>(
  path: string,
  method: "POST" | "PUT" | "DELETE",
  data: Record<string, unknown>,
) =>
  request<T>("/inout" + path, {
    method,
    data: scoped({ ...data, requestKey: data.requestKey || requestKey() }),
    write: true,
  });
function recordValid(record: RecordItem) {
  if (
    typeof record.id !== "string" ||
    typeof record.factoryId !== "string" ||
    typeof record.quantity !== "string"
  )
    throw new Error("服务器批次ID/数量必须按字符串传输");
  return record;
}
function labelView(label: any): Label {
  return {
    ...label,
    version: label.versionNo ?? label.version,
    status: label.status === "RENDERING" ? "GENERATING" : label.status,
    sha256: label.contentSha256 ?? label.sha256,
    errorMessage: label.lastError ?? label.errorMessage,
  };
}
export const api = {
  customerShipments(query: Record<string, unknown>) {
    return request<PageResult<CustomerShipment>>("/inout/customer-shipments", { data: scoped(query) });
  },
  ledger(query: Record<string, unknown>) {
    return request<PageResult<LedgerMovement>>("/inout/ledger", { data: scoped(query) });
  },
  async filterActors(warehouseType?: Warehouse, warehouseId?: Id, direction?: Direction) {
    type Actor = { actorId: Id; actorName: string };
    const scope = useSession().currentScope();
    const data = scoped({ warehouseType, warehouseId, direction });
    try {
      return await request<Actor[]>("/inout/filter-actors", { data });
    } catch (error) {
      // Older deployments return this platform envelope for an unmapped route.
      if (!(error instanceof ApiError && Number(error.code) === 404 && error.message === "请求地址不存在")) throw error;
    }
    const actors = new Map<Id, Actor>();
    const pageSize = 100;
    const checkScope = () => {
      if (!scope || useSession().currentScope() !== scope) throw new Error("当前账号或工厂已切换，请重新筛选");
    };
    for (let pageNum = 1; ; pageNum++) {
      checkScope();
      const page = await request<PageResult<{ actorId?: Id | null; actorName?: string | null }>>("/inout/ledger", {
        data: { ...data, pageNum, pageSize },
      });
      checkScope();
      for (const { actorId, actorName } of page.rows) {
        if (actorId && !actors.has(actorId)) actors.set(actorId, { actorId, actorName: actorName || actorId });
      }
      if (!page.rows.length || pageNum * pageSize >= page.total) break;
    }
    return [...actors.values()].sort((a, b) =>
      a.actorName.localeCompare(b.actorName, "zh-CN") || a.actorId.localeCompare(b.actorId, "en", { numeric: true }));
  },
  filterOptions(warehouseType: Warehouse, warehouseId?: Id) {
    return request<Record<string, string[]>>("/inout/filter-options", { data: scoped({ warehouseType, warehouseId }) });
  },
  voidEligibility(recordId: Id, outboundId?: Id) {
    return request<{ mode: "DIRECT" | "REQUEST" | "NONE"; limitMinutes: number; deadlineMs?: number }>("/inout/void-requests/eligibility", { data: scoped({ recordId, outboundId }) });
  },
  voidMovement(recordId: Id, outboundId: Id | undefined, reason: string, version: number | undefined, expectedMode: "DIRECT" | "REQUEST") {
    return mutation<VoidRequest>("document-void:" + (outboundId || recordId), "/void-requests", "POST", { recordId, outboundId, reason, version, expectedMode });
  },
  voidRequests(query: Record<string,unknown>) {
    return request<PageResult<VoidRequest>>("/inout/void-requests", { data: scoped(query) });
  },
  reviewVoid(id: Id, decision: "APPROVE" | "REJECT", reason: string) {
    return mutation<VoidRequest>("review:" + id, "/void-requests/" + id + "/review", "POST", { decision, reason });
  },
  async stationDuty(warehouseType?: Warehouse, direction?: Direction) {
    const duty = await request<StationDuty>("/inout/production/account-duty", {
      data: scoped(warehouseType && direction ? { warehouseType, direction } : {}),
    });
    // 单岗账号可能返回占用中的原岗。多岗账号只可使用所查岗位的班次。
    if (duty.multiPostAllowed && warehouseType && direction &&
        (duty.warehouseType !== warehouseType || duty.direction !== direction))
      throw new Error("返回的班次与所选岗位不符，请刷新后重试");
    return duty;
  },
  onDuty() {
    return request<ActiveDuty[]>("/inout/production/on-duty", { data: scoped() });
  },
  forceEnd(row: ActiveDuty, reason: string) {
    return mutation<{ id: Id; ended: true; forced: true }>("force-end:" + row.kind + ":" + row.dutyId, "/production/force-end",
      "POST", { kind: row.kind, expectedDutyId: row.dutyId, reason });
  },
  handoverStation(warehouseType: Warehouse, direction: Direction, expectedDutyId: Id | null, workerId: Id | null, note: string) {
    if (workerId === null && !expectedDutyId) throw new Error("当前岗位无人当班，请刷新班次");
    // 同一工人只能在一个人工岗位当班，跨岗前须先核对结果未知的交接请求。
    return mutation<StationDuty & { id: Id; ended?: boolean }>("handover:account", "/production/account-duty", "POST", { warehouseType, direction, expectedDutyId, workerId, note });
  },
  saveWorkPreference(data: WorkPreference) {
    return settingWrite<WorkPreference>("/work-preferences", "PUT", { ...data });
  },
  memberPreferences(userId: Id) {
    return request<WorkPreference[]>("/inout/work-preferences", { data: scoped({ userId }) });
  },
  releaseMemberDryer(userId: Id, expectedTargetDryerId: Id) {
    return request<WorkPreference>("/inout/work-preferences", {
      method: "PUT",
      data: scoped({ userId, warehouseType: "PEELING", direction: "OUT", expectedTargetDryerId, targetDryerId: null }),
      write: true,
    });
  },
  storageAreas(warehouseId: Id) {
    return request<StorageArea[]>("/inout/storage-areas", { data: scoped({ warehouseId }) });
  },
  saveArea(area: Omit<StorageArea, "id" | "version"> & Partial<Pick<StorageArea, "id" | "version">>) {
    return settingWrite<StorageArea>("/storage-areas", area.id ? "PUT" : "POST", { ...area });
  },
  removeArea(area: StorageArea) {
    const factory = encodeURIComponent(useSession().factoryId);
    return request<void>("/inout/storage-areas/" + encodeURIComponent(area.id) + "?factoryId=" + factory +
      "&version=" + encodeURIComponent(area.version), { method: "DELETE", write: true });
  },
  areaPreference(warehouseId: Id) {
    return request<{ warehouseId: Id; defaultAreaId?: Id }>("/inout/storage-area-preference", { data: scoped({ warehouseId }) });
  },
  saveAreaPreference(warehouseId: Id, defaultAreaId: Id) {
    return settingWrite("/storage-area-preference", "PUT", { warehouseId, defaultAreaId });
  },
  areaChanges(recordId: Id) {
    return request<AreaChange[]>("/inout/records/" + encodeURIComponent(recordId) + "/area-changes", { data: scoped() });
  },
  changeArea(record: RecordItem, toAreaId: Id, expectedDutyId: Id) {
    return mutation<RecordItem>("change-area:" + record.id, "/records/" + record.id + "/change-area", "POST",
      { version: record.version, toAreaId, expectedDutyId });
  },
  async records(query: RecordQuery & { quantitySource?: string } = {}) {
    const page = await request<PageResult<RecordItem>>("/inout/records", {
      // uni.request 会把 undefined 编成空字符串，数值条件未填写时直接省略。
      data: scoped(Object.fromEntries(Object.entries(query).filter(([, value]) => value != null && value !== ""))),
    });
    page.rows.forEach(recordValid);
    return page;
  },
  async record(id: Id) {
    return recordValid(
      await request<RecordItem>("/inout/records/" + encodeURIComponent(id), {
        data: scoped(),
      }),
    );
  },
  create(data: CreateRecord) {
    const payload = { ...data, detail: { ...data.detail } };
    delete payload.detail.storageArea;
    if (data.warehouseType === "RAW_WOOD") {
      delete payload.moisturePct;
    } else if (data.warehouseType === "PEELING" || data.warehouseType === "DRYING") {
      if (payload.materialOrigin === "PURCHASE") {
        for (const key of ["deviceId", "expectedDeviceDutyId", "physicalStackKey", "upstreamRecordNo", "proxyConfirmed", "historicalEntry"] as const)
          delete payload[key];
        for (const key of ["machineNumber", "team", "boardInStatus", "batchNo"]) delete payload.detail[key];
        for (const key of ["purchaseSupplierName", "supplierBatchNo"] as const) {
          const value = payload[key]?.trim();
          if (value) payload[key] = value;
          else delete payload[key];
        }
        if (!String(payload.detail.qualityRatioPct ?? "").trim()) delete payload.detail.qualityRatioPct;
      }
      for (const key of ["customerCode", "densityRatio"]) {
        const value = String(data.detail[key] ?? "").trim();
        if (value && (key !== "densityRatio" || data.warehouseType === "DRYING")) payload.detail[key] = value;
        else delete payload.detail[key];
      }
    }
    if (["RAW_WOOD", "PEELING", "DRYING"].includes(data.warehouseType)) delete payload.recordNo;
    return mutation<RecordItem>(
      createOperation(payload.warehouseType, payload.deviceId),
      "/records",
      "POST",
      payload as unknown as Record<string, unknown>,
    );
  },
  resolveUpstream(warehouseType: Warehouse, deviceId: string, content: string) {
    return request<{ recordNo: string }>("/inout/production/upstream/resolve", { method:"POST", data:scoped({ warehouseType, deviceId, content }) });
  },
  productionContext(warehouseType?: Warehouse) {
    return request<ProductionContext>("/inout/production/context", { data: scoped({ warehouseType }) });
  },
  duty(deviceId: Id, businessAtMs?: number) {
    return request<Duty | null>("/inout/production/duty", { data: scoped(businessAtMs == null ? { deviceId } : { deviceId, businessAtMs }) });
  },
  changeDuty(deviceId: Id, expectedDutyId: Id | null, workerId: Id | null, accountDutyId?: Id) {
    return mutation<(Duty & { id:string; ended:false }) | { id:string; ended:true }>("device-duty:" + deviceId, "/production/duty", "POST", { deviceId, expectedDutyId, workerId, accountDutyId });
  },
  supplement(record: RecordItem, data: { purchaseSupplierName?: string; supplierBatchNo?: string; expectedDutyId?: Id; moisturePct?: string; upstreamRecordNo?: string; workerId?: Id; reason?: string; lengthMm?: string; widthMm?: string; thicknessMm?: string; customerCode?: string; densityRatio?: string }) {
    return mutation<RecordItem>("supplement:" + record.id, "/records/" + record.id + "/supplement", "POST", { version: record.version, ...data });
  },
  outbound(record: RecordItem, data: { confirmUnknownSource?: boolean; expectedDutyId: Id; targetDeviceIds?: Id[]; customerId?: Id; customerName?: string }) {
    return mutation<RecordItem>(
      "outbound:" + record.id,
      "/records/" + record.id + "/outbound",
      "POST",
      { version: record.version, ...data },
    );
  },
  delete(record: RecordItem, reason: string) {
    return mutation<void>(
      "delete:" + record.id,
      "/records/" + record.id,
      "DELETE",
      { version: record.version, reason },
    );
  },
  async resolve(content: string, warehouseType?: Warehouse) {
    return recordValid(
      await request<RecordItem>("/inout/qr/resolve", {
        method: "POST",
        data: scoped({ content, warehouseType }),
      }),
    );
  },
  async finishedDetail(content: string) {
    return recordValid(await request<RecordItem>("/inout/qr/finished-detail", {
      method: "POST",
      data: scoped({ content }),
    }));
  },
  async statistics(range: Record<string, unknown> = {}) {
    const data = await request<any>("/inout/statistics", {
      data: scoped(range),
    });
    const metric = (
      value: string | number | undefined | null,
      unit: string,
    ) => {
      const valid =
        value != null &&
        (typeof value === "string" ||
          (unit === "批" && Number.isSafeInteger(value))) &&
        /^\d+(\.\d+)?$/.test(String(value));
      return {
        value: valid ? String(value) : null,
        unit,
        available: valid,
        reason: valid ? undefined : "统计值缺失或格式异常",
      };
    };
    return {
      updatedAtMs: data.updatedAtMs || Date.now(),
      factoryTimezone: factoryTimeZone(
        data.factoryTimezone ?? useSession().factory?.timezone,
      ),
      warehouses: data.warehouses.map((w: any) => ({
        ...w,
        currentStock: w.currentStock || metric(w.currentQuantity, w.unit),
        currentBatches:
          w.currentBatches != null && typeof w.currentBatches === "object"
            ? w.currentBatches
            : metric(w.currentBatches, "批"),
        periodInbound: w.periodInbound || metric(w.inboundQuantity, w.unit),
        periodInboundBatches:
          w.periodInboundBatches || metric(w.inboundBatches, "批"),
        periodOutbound: w.periodOutbound || metric(w.outboundQuantity, w.unit),
        periodOutboundBatches:
          w.periodOutboundBatches || metric(w.outboundBatches, "批"),
      })),
    } as Statistics;
  },
  async latestLabel(id: Id) {
    return labelView(
      await request<Label>("/inout/records/" + id + "/labels/latest", {
        data: scoped(),
      }),
    );
  },
  async generateLabel(id: Id) {
    return labelView(
      await mutation<Label>(
        "label:" + id,
        "/records/" + id + "/labels",
        "POST",
        {},
      ),
    );
  },
  generateLabelAndPrint(id: Id, sourceLabelId: Id | null) {
    return mutation<PrintJob>(
      "label-print:" + id,
      "/records/" + id + "/labels/print",
      "POST",
      { sourceLabelId },
    );
  },
  async retryLabel(id: Id, label: Label) {
    if (!label.requestKey)
      throw new Error("当前标签缺少原始生成请求标识，请重新读取详情");
    return labelView(
      await request<Label>("/inout/records/" + id + "/labels", {
        method: "POST",
        data: scoped({ requestKey: label.requestKey }),
        write: true,
      }),
    );
  },
  labelFile(id: Id) {
    return request<{
      url: string;
      sha256: string;
      fileOssId: Id;
      expiresAtMs?: number;
    }>("/inout/labels/" + id + "/file", { data: scoped() });
  },
  jobs(filters: Record<string, unknown> = {}) {
    return request<PageResult<PrintJob>>("/inout/print-jobs", {
      data: scoped({ pageNum: 1, pageSize: 30, ...filters }),
    });
  },
  printTargets(warehouseType: Warehouse) {
    return request<PrintTarget[]>("/inout/print-agent/configs", { data: scoped({ warehouseType }) });
  },
  job(id: Id) {
    return request<PrintJob>("/inout/print-jobs/" + encodeURIComponent(id), {
      data: scoped(),
    });
  },
  jobAction(
    job: PrintJob,
    action: "retry" | "cancel" | "verify" | "reprint",
    extra: Record<string, unknown> = {},
  ) {
    return mutation<PrintJob>(
      action + ":" + job.id,
      "/print-jobs/" + job.id + "/" + action,
      "POST",
      { version: job.version, ...extra },
    );
  },
  members() {
    return request<PageResult<Member>>("/inout/members", {
      data: scoped({ pageNum: 1, pageSize: 100 }),
    });
  },
  memberCandidates(keyword: string) {
    return request<Pick<Member, "userId" | "username" | "nickName" | "roleNames" | "capabilities" | "protectedSuperAdmin">[]>(
      "/inout/members/candidates",
      { data: scoped({ keyword }) },
    );
  },
  async roleOptions() {
    const options = await request<{ rows: PlatformRoleOption[] }>("/inout/roles/options", { data: scoped() });
    assertRoleOptions(options);
    return options.rows;
  },
  addMember(data: Record<string, unknown>) {
    return settingWrite<Member>("/members", "POST", data);
  },
  memberAction(
    member: Member,
    action: "status" | "password" | "profile",
    data: Record<string, unknown>,
  ) {
    return settingWrite<void>("/members/" + member.id + "/" + action, "PUT", {
      version: member.version,
      ...data,
    });
  },
};
