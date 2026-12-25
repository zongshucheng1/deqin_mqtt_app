import { defineStore } from "pinia";
import { handoverDirections, type ProductionContext } from "../domain/production";
import type { Warehouse, Context, Factory, EntityWarehouse, WorkPreference, Direction } from "../domain/types";
import { request, endpoint } from "../services/http";
import { nativeHost, stopLegacyPrinting } from "../services/native";
import { requestScope } from "../domain/scope";
import { sessionToken } from "../services/session-token";
import { assertContext, platformRoleText } from "../domain/authorization";
import { apiIdentity, changeBackendAddress } from "../services/deployment";
import { dropWorkAllowance } from "../services/update-gate";

type Workstation = { warehouse: Warehouse; direction: Direction; deviceId: string };
const workstationKey = "dq.workstation";

export const useSession = defineStore("session", {
  state: () => ({
    context: null as Context | null,
    production: null as ProductionContext | null,
    locations: [] as EntityWarehouse[],
    preferences: [] as WorkPreference[],
    workstation: null as Workstation | null,
    factoryId: "",
    ready: false,
    loadGeneration: 0,
  }),
  getters: {
    statisticsOnly: state => state.context?.capabilities.statisticsOnly === true,
    warehouseTypes: (state): Warehouse[] => [...new Set(state.locations.filter(w => w.actions?.some(a => ["STOCK","HISTORY","IN","OUT","APPROVE"].includes(a))).map(w => w.warehouseType))],
    printTypes(state): Warehouse[] {
      const context = state.context;
      if (context?.capabilities.statisticsOnly) return [];
      const manages = context?.capabilities.manage;
      const station = state.workstation;
      if (!manages && station?.direction === "OUT") return [];
      return [...new Set(state.locations
        .filter(w => w.actions?.includes("PRINT") && (manages || !station || station.warehouse === w.warehouseType))
        .map(w => w.warehouseType))];
    },
    canReadFinishedHistory: state => state.locations.some(w => w.warehouseType === "DRYING" && w.actions?.includes("HISTORY")),
    canSeeShipments(): boolean { return this.canReadFinishedHistory; },
    canHistory: state => state.locations.some(w => w.actions?.includes("HISTORY")),
    canApprove: state => !state.context?.capabilities.statisticsOnly && state.locations.some(w => w.actions?.includes("APPROVE")),
    canShift(): boolean {
      const post = this.manager ? null : this.workstation;
      return !this.statisticsOnly && (!!this.context?.capabilities.factoryManage ||
        this.locations.some(w => handoverDirections(w, post).length > 0));
    },
    inboundTypes: state => state.context?.capabilities.statisticsOnly ? [] : [...new Set(state.locations.filter(w => Number(w.enabled) === 1 && w.actions?.includes("IN")).map(w => w.warehouseType))],
    outboundTypes: state => state.context?.capabilities.statisticsOnly ? [] : [...new Set(state.locations.filter(w => Number(w.enabled) === 1 && w.actions?.includes("OUT")).map(w => w.warehouseType))],
    workstations(state): Workstation[] {
      const production = state.production;
      if (!production || state.context?.capabilities.statisticsOnly) return [];
      const options: Workstation[] = [];
      for (const { warehouseType: warehouse, direction } of state.preferences) {
        if (!state.locations.some(w => w.warehouseType === warehouse && Number(w.enabled) === 1 && w.actions?.includes(direction))) continue;
        options.push({ warehouse, direction, deviceId: "" });
      }
      return options;
    },
    factory: (state): Factory | undefined =>
      state.context?.factories.find((f) => f.factoryId === state.factoryId),
    manager: (state) =>
      !!state.ready &&
      !state.context?.capabilities.statisticsOnly && state.context?.capabilities.manage === true &&
      !!state.context.factories.some((f) => f.factoryId === state.factoryId),
    worker: (state) =>
      !!state.ready &&
      state.context?.capabilities.work === true &&
      !!state.context.factories.some((f) => f.factoryId === state.factoryId),
    roleLabel: (state) => platformRoleText(state.context?.roleNames),
  },
  actions: {
    preference(type: Warehouse, direction: Direction) {
      return this.preferences.find(p => p.warehouseType === type && p.direction === direction);
    },
    inboundOptions(type: Warehouse) {
      return this.locations.filter(w => w.warehouseType === type && (w.enabled === true || Number(w.enabled) === 1) && w.actions?.includes("IN"));
    },
    // Bind caches and journals to the selected backend, even when H5 uses a proxy.
    currentScope(): string {
      if (!this.ready || !this.context || !this.factory) return "";
      return requestScope(
        apiIdentity(),
        this.context.tenantId,
        this.context.userId,
        this.factoryId,
      );
    },
    restore() {
      this.factoryId = uni.getStorageSync("dq.factoryId") || "";
    },
    async load() {
      const generation = ++this.loadGeneration;
      const origin = endpoint(),
        token = sessionToken.get();
      this.ready = false;
      this.production = null;
      this.context = null;
      const context = await request<Context>("/inout/context");
      if (
        generation !== this.loadGeneration ||
        origin !== endpoint() ||
        token !== sessionToken.get()
      )
        throw new Error("登录身份已变化，请重新读取工厂授权");
      assertContext(context);
      if (!context.capabilities.work)
        throw new Error("当前账号尚未获准出入库作业，请在平台角色管理中授权");
      if (!context.factories.length) {
        this.context = null;
        this.ready = false;
        sessionToken.clear();
        throw new Error(
          context.permissions.includes("*:*:*")
            ? "当前客户暂无启用工厂，请在Web的APP管理→工厂管理维护"
            : "当前账号尚未分配工厂作业权限，请联系管理员或切换账号",
        );
      }
      this.context = context;
      const selected = uni.getStorageSync(this.selectionKey());
      if (typeof selected === "string") this.factoryId = selected;
      if (!context.factories.some((f) => f.factoryId === this.factoryId))
        this.factoryId = context.factories[0]?.factoryId || "";
      uni.setStorageSync(this.selectionKey(), this.factoryId);
      const selectedFactoryId = this.factoryId;
      this.locations = [];
      this.preferences = [];
      const options = { data: { factoryId: selectedFactoryId } };
      const [production, locations, preferences] = await Promise.all([
        request<ProductionContext>("/inout/production/context", options),
        request<EntityWarehouse[]>("/inout/warehouses", options),
        request<WorkPreference[]>("/inout/work-preferences", options),
      ]);
      if (generation !== this.loadGeneration || origin !== endpoint() || token !== sessionToken.get() || this.factoryId !== selectedFactoryId)
        throw new Error("工厂或账号已切换，请重新加载岗位");
      if (!Array.isArray(production?.warehouseTypes)) throw new Error("工厂岗位授权数据异常，请联系管理员");
      if (!Array.isArray(locations) || !Array.isArray(preferences)) throw new Error("实体仓与作业岗位数据异常");
      this.locations = locations.map(w => ({ ...w, id: w.warehouseId || w.id }));
      this.preferences = preferences;
      this.production = production;
      this.ready = true;
      this.restoreWorkstation();
    },
    selectedDevice(warehouse: Warehouse): string {
      return this.ready && this.workstation?.warehouse === warehouse ? this.workstation.deviceId : "";
    },
    restoreWorkstation() {
      const scope = this.currentScope();
      let saved;
      try { saved = JSON.parse(uni.getStorageSync(workstationKey) || "null"); } catch { /* Discard obsolete formats. */ }
      if (saved?.scope === scope) {
          this.workstation = this.workstations.find(w => w.warehouse === saved.warehouse && w.direction === saved.direction) || (this.workstations.length === 1 ? this.workstations[0] : null);
      } else if (this.workstations.length === 1) {
        this.startWork(this.workstations[0]);
      } else {
        this.workstation = null;
      }
    },
    startWork(choice: Workstation) {
      const option = this.workstations.find(w => w.warehouse === choice.warehouse && w.deviceId === choice.deviceId && w.direction === choice.direction);
      if (!this.ready || !option) throw new Error("该岗位或设备已不可用，请重新选择");
      uni.setStorageSync(workstationKey, JSON.stringify({ scope: this.currentScope(), ...option }));
      this.workstation = option;
    },
    clearWorkstation() {
      uni.removeStorageSync(workstationKey);
      this.workstation = null;
    },
    workspacePath(): string {
      return "/pages/home/index";
    },
    selectionKey(): string {
      return (
        "dq.factoryId:" +
        JSON.stringify([
          apiIdentity(),
          this.context?.tenantId,
          this.context?.userId,
        ])
      );
    },
    selectFactory(id: string) {
      if (!this.context?.factories.some((f) => f.factoryId === id))
        throw new Error("无权访问该工厂");
      if (id !== this.factoryId) {
        dropWorkAllowance();
        this.clearWorkstation();
        this.production = null;
        try {
          stopLegacyPrinting();
          const status = nativeHost.status();
          if (status.running) {
            nativeHost.stop();
            nativeHost.clear();
            uni.showToast({
              title: "工厂已切换，原手机采集执行已停止",
              icon: "none",
            });
          }
        } catch {
          /* Native state never changes authorized query scope. */
        }
        uni.removeStorageSync("dq.hostId");
      }
      this.factoryId = id;
      uni.setStorageSync(this.selectionKey(), id);
    },
    can(permission: string) {
      return (
        this.context?.permissions.some(
          (p) => p === "*:*:*" || p === permission,
        ) || false
      );
    },
    switchBackendAddress(value: string): boolean {
      if (!changeBackendAddress(value)) return false;
      dropWorkAllowance();
      this.loadGeneration++;
      this.workstation = null;
      this.production = null;
      this.context = null;
      this.factoryId = "";
      this.ready = false;
      uni.reLaunch({ url: "/pages/login/index" });
      return true;
    },
    logout() {
      dropWorkAllowance();
      this.clearWorkstation();
      this.loadGeneration++;
      try {
        stopLegacyPrinting();
        nativeHost.stop();
        nativeHost.clear();
      } catch {
        /* A missing native module cannot prevent session removal. */
      }
      request("/auth/logout", { method: "POST" }).catch(() => {});
      try {
        sessionToken.clear();
      } catch (e) {
        uni.showToast({
          title: e instanceof Error ? e.message : "安全会话清理失败",
          icon: "none",
        });
      }
      uni.removeStorageSync("dq.tokenExpiresAt");
      this.context = null;
      this.production = null;
      this.ready = false;
      this.factoryId = "";
      uni.reLaunch({ url: "/pages/login/index" });
    },
  },
});
export async function requireSession(): Promise<boolean> {
  const session = useSession();
  if (!sessionToken.get()) {
    uni.reLaunch({ url: "/pages/login/index" });
    return false;
  }
  await session.load();
  if (!session.factoryId) throw new Error("当前账号未分配工厂作业权限");
  if (session.statisticsOnly) {
    const route = getCurrentPages().slice(-1)[0]?.route;
    if (route && !["pages/home/index","pages/statistics/index","pages/statistics-filter/index","pages/customers/index","pages/ledger/index","pages/records/index","pages/detail/index","pages/mine/index","pages/warehouse/index","pages/finished-scan/index"].includes(route)) {
      uni.reLaunch({ url: "/pages/home/index" });
      return false;
    }
  }
  return true;
}
