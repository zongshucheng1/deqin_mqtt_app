export type Id = string;
export type Warehouse =
  | "RAW_WOOD"
  | "PEELING"
  | "DRYING"
  | "WOOD_CORE"
  | "WHITE_BARK";
export interface EntityWarehouse {
  id: Id;
  warehouseId?: Id;
  warehouseType: Warehouse;
  warehouseCode: string;
  actions?: string[];
  warehouseName: string;
  enabled: number | boolean;
}
export interface StorageArea {
  id: Id;
  warehouseId: Id;
  areaCode: string;
  areaName: string;
  sortOrder: number;
  enabled: number | boolean;
  version: number;
}
export interface AreaChange {
  id: Id;
  fromAreaName?: string;
  toAreaName: string;
  workerName: string;
  changedAtMs: number | string;
  userId: Id;
}
export type MaterialOrigin = "PRODUCTION" | "PURCHASE" | "GENERAL";
export type Direction = "IN" | "OUT";
export interface WorkPreference {
  warehouseType: Warehouse;
  direction: Direction;
  defaultWarehouseId?: Id;
  defaultDeviceId?: Id;
  defaultPrintConfigId?: Id | null;
  targetDryerId?: Id | null;
}
export type QuantitySource =
  | "APP_INPUT"
  | "AUTO_STACK"
  | "MANUAL_CODE"
  | "DEVICE_COUNT";
export type StockStatus = "IN_STOCK" | "OUTBOUND";
export interface Factory {
  factoryId: Id;
  factoryName: string;
  timezone: string;
}
export interface Capabilities {
  factoryManage?: boolean;
  statisticsOnly?: boolean;
  work: boolean;
  manage: boolean;
}
export interface PlatformRoleOption {
  roleId: Id;
  roleName: string;
  roleKey: string;
}
export interface Context {
  tenantId: string;
  userId: Id;
  username: string;
  permissions: string[];
  roleNames: string[];
  capabilities: Capabilities;
  factories: Factory[];
}
export interface PageResult<T> {
  rows: T[];
  total: number;
}
export interface Label {
  id: Id;
  status: "PENDING" | "GENERATING" | "READY" | "FAILED" | "RECYCLED";
  requestKey?: string;
  version?: number;
  templateCode?: string;
  qrContent: string;
  fileOssId?: Id;
  sha256?: string;
  url?: string;
  expiresAtMs?: number;
  errorMessage?: string;
}
export interface RecordItem {
  warehouseId?: Id;
  warehouseName?: string;
  businessAtMs?: string | number;
  id: Id;
  factoryId: Id;
  warehouseType: Warehouse;
  recordNo: string;
  recordDate: string;
  quantity: string;
  stockStatus: StockStatus;
  quantitySource: QuantitySource;
  codingMode?: "NONE" | "AUTO" | "MANUAL";
  version: number;
  inboundAtMs: string | number;
  outboundAtMs?: string | number;
  voidFlag?: number | boolean;
  detail: Record<string, string | number | null>;
  label?: Label;
  latestLabel?: Label;
  qrContent?: string;
  sourceEventId?: Id;
  deviceOccurredAtMs?: string;
  sourceTrace?: {
    deviceId: Id;
    deviceName: string | null;
    sourceTopic: string;
    sourceEventKey: string;
    receivedAtMs: string;
    ruleId: Id;
    ruleRevision: number;
    eventType: "AUTO_INBOUND" | "MANUAL_CODE" | "VOID";
    triggerField: string | null;
    quantityField: string | null;
    quantityDivisor: string | null;
  } | null;
  operations?: {
    id: Id;
    operation: string;
    actorUserId?: Id;
    actorName?: string;
    occurredAtMs: string;
    reason?: string;
  }[];
}
export interface CreateRecord {
  materialOrigin?: MaterialOrigin;
  purchaseSupplierName?: string;
  supplierBatchNo?: string;
  warehouseId?: Id;
  storageAreaId?: Id;
  physicalStackKey?: string;
  businessAtMs?: number;
  deviceId?: string;
  expectedDutyId?: string;
  expectedDeviceDutyId?: Id | null;
  historicalEntry?: boolean;
  proxyConfirmed?: boolean;
  moisturePct?: string;
  upstreamRecordNo?: string;
  printingMode?: "DEVICE" | "SERVER";
  warehouseType: Warehouse;
  recordDate: string;
  recordNo?: string;
  quantity: string;
  detail: Record<string, string | number>;
}
export interface Metric {
  value: string | null;
  unit: string;
  available: boolean;
  reason?: string;
}
export interface VoidRequest {
  warehouseType?: Warehouse;
  requestedAtMs?: string | number;
  id: Id;
  recordId: Id;
  outboundId?: Id;
  warehouseName?: string;
  recordNo?: string;
  documentNo?: string;
  applicantName?: string;
  warehouseId?: Id;
  reviewNote?: string;
  quantity?: string;
  status: string;
  reason: string;
  reviewReason?: string;
}
export interface StationDuty {
  warehouseType?: Warehouse;
  direction?: Direction;
  multiPostAllowed?: boolean;
  canHandover?: boolean;
  note?: string;
  fromWorkerName?: string;
  fromWorkerNo?: string;
  workerNo?: string;
  dutyId?: Id | null;
  workerId?: Id | null;
  workerName?: string | null;
  startedAtMs?: string | number | null;
  candidates: {workerId:Id;workerName:string;workerNo:string}[];
}
export interface ActiveDuty {
  kind: "ACCOUNT" | "DEVICE";
  dutyId: Id;
  userId: Id;
  userName?: string;
  workerNo: string;
  workerName: string;
  warehouseType: Warehouse;
  direction: Direction;
  startedAtMs: number | string;
  deviceName?: string;
  deviceId?: Id;
}
export interface CustomerShipment {
  customerName: string;
  quantity: string;
  batches: number;
  latestAtMs: number | string;
  boardAttribute?: string | null;
  lengthMm?: string | null;
  widthMm?: string | null;
  thicknessMm?: string | null;
  grade?: string | null;
}
export interface LedgerMovement {
  materialOrigin?: MaterialOrigin;
  id: Id;
  recordId: Id;
  direction: Direction;
  documentNo?: string;
  detail?: Record<string, unknown>;
  warehouseId: Id;
  warehouseType: Warehouse;
  warehouseName?: string;
  recordNo: string;
  quantity: string;
  businessAtMs: string | number;
  submittedAtMs?: string | number;
  actorName?: string;
  workerName?: string;
  operatorWorkerName?: string;
  actorUserId?: string;
  customerName?: string;
  destination?: string;
  status?: string;
  version?: number;
  voidMode?: string;
}
export interface WarehouseStatistics {
  currentVolumeM3?: string | null;
  physicalWarehouses?: { warehouseId: Id; warehouseName: string; currentVolumeM3?: string | null; currentQuantity?: string; inboundQuantity?:string; outboundQuantity?:string; currentBatches?: number; inboundBatches?: number; outboundBatches?: number }[];
  dimensions?: Record<string, { value: string; quantity: string; batches: number }[]>;
  measures?: {
    moistureSamples: number; moistureMissing: number;
    moistureUnverified?: number; moistureOtherBasis?: number; volumeMissing?: number; moistureBasis?: "WET" | "DRY" | "UNVERIFIED";
    moistureAvg: string | null; moistureMin: string | null; moistureMax: string | null;
    volumeGe6M3: string; volumeLt6M3: string; volumeM3: string;
  };
  warehouseType: Warehouse;
  currentStock: Metric;
  currentBatches: Metric;
  periodInbound: Metric;
  periodInboundBatches: Metric;
  periodOutbound: Metric;
  periodOutboundBatches: Metric;
  manualQuantity?: Metric;
  machineQuantity?: Metric;
  materialOrigins?: {
    materialOrigin: MaterialOrigin;
    unit: string;
    currentQuantity: string;
    currentBatches: number;
    inboundQuantity: string;
    inboundBatches: number;
    outboundQuantity: string;
    outboundBatches: number;
  }[];
  sources?: {
    quantitySource: QuantitySource;
    recordSource: "APP" | "MQTT";
    codingMode: "NONE" | "AUTO" | "MANUAL";
    unit: string;
    currentQuantity: string;
    currentBatches: number;
    inboundQuantity: string;
    inboundBatches: number;
    outboundQuantity: string;
    outboundBatches: number;
  }[];
  daily?: {
    date: string;
    inboundQuantity: string;
    outboundQuantity: string;
    inboundBatches: number;
    outboundBatches: number;
  }[];
}
export interface Statistics {
  warehouses: WarehouseStatistics[];
  updatedAtMs: number;
  factoryTimezone: string;
}
export interface RecordQuery {
  materialOrigin?: MaterialOrigin;
  dryness?: string;
  woodScalePct?: string;
  woodGrade?: string;
  customerCode?: string;
  densityRatio?: string;
  storageAreaId?: Id;
  warehouseId?: Id;
  rawRecordNo?: string;
  peelingRecordNo?: string;
  customerName?: string;
  deviceId?: string;
  warehouseType?: Warehouse;
  stockStatus?: StockStatus;
  quantitySource?: QuantitySource;
  startDate?: string;
  endDate?: string;
  keyword?: string;
  recordNo?: string;
  pageNum?: number;
  pageSize?: number;
}
export type PrintStatus =
  | "WAITING_LABEL"
  | "QUEUED"
  | "WAITING_PRINTER"
  | "PREPARING"
  | "SENDING"
  | "SUBMITTED"
  | "COMPLETED"
  | "FAILED"
  | "UNKNOWN"
  | "CANCELLED";
/** Read-only Windows queue evidence; it never confirms physical paper output. */
export interface PrintObservation {
  sequence: number;
  state: string;
  observedAtMs: number;
  receivedAtMs?: number;
  spoolJobId?: string;
  printerName: string;
  statusFlags?: number;
  pagesPrinted?: number;
  totalPages?: number;
  physicalCompletionConfirmed: false;
}
export interface PrintDeviceStatus {
  protocol?: "WINDOWS_SPOOL" | "GPRINTER_TSPL";
  monitorTspl?: boolean;
  hardwareState?: string;
}
export interface PrintJob extends PrintDeviceStatus {
  confirmedCopies?: number;
  materialOrigin?: MaterialOrigin;
  productionDeviceId?: Id;
  productionDeviceName?: string;
  warehouseId?: Id;
  executionMode?: "DEVICE" | "HOST" | "PC_AGENT";
  deviceId?: string;
  id: Id;
  recordId: Id;
  labelId: Id | null;
  printerId: Id | null;
  warehouseType: Warehouse;
  recordNo: string;
  status: PrintStatus;
  copies: number;
  version: number;
  jobKind: "INITIAL" | "REPRINT" | "TEST";
  lastError?: string;
  createTime?: string;
  requestedAtMs?: number;
  completionBasis?: string;
  autoVerification?: PrintObservation | null;
  verificationResult?: string;
  labelRevision?: number;
  paperCode?: string | null;
  paperWidthMm?: string | null;
  paperHeightMm?: string | null;
  printerName?: string | null;
  attempts?: {
    id: Id;
    attemptNo: number;
    status: string;
    sendPhase: string;
    startedAtMs?: string;
    sendingAtMs?: string;
    submittedAtMs?: string;
    finishedAtMs?: string;
    remoteJobId?: string;
    remoteJobUri?: string;
    remoteStatus?: {
      state?: string;
      message?: string;
      remoteJobId?: string;
      remoteJobUri?: string;
      deliveryKind?: "USB_BYTES" | "WINDOWS_SPOOL" | "RAW_TCP" | "GPRINTER_TSPL";
      physicalCompletionConfirmed?: boolean;
      confirmedCopies?: number;
      observation?: PrintObservation | null;
    };
    errorCode?: string;
    errorMessage?: string;
  }[];
  operations?: {
    id: Id;
    operation: string;
    actorUserId?: Id;
    occurredAtMs: string;
    reason?: string;
  }[];
}
export interface PrintTarget extends PrintDeviceStatus {
  pendingCount?: number;
  id: Id;
  warehouseType: Warehouse;
  printerId: Id;
  printerName: string;
  hostName: string;
  queueName: string;
  templateCode: string;
  available: boolean;
  online: boolean;
  version: number;
  autoPrint: number;
}
export interface Member {
  id: Id;
  userId: Id;
  username: string;
  nickName: string;
  sex: string;
  phoneNumber?: string;
  email?: string;
  canEditProfile?: boolean;
  canResetPassword?: boolean;
  accountEditReason?: string;
  canChangeStatus?: boolean;
  statusEditReason?: string;
  roleNames: string[];
  capabilities: Capabilities;
  protectedSuperAdmin: boolean;
  status: "0" | "1";
  version: number;
}
