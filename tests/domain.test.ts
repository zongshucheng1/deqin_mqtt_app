import { labelDownloadUrl, labelSummary } from "../src/domain/print-display";
import { defaultFilter, filterFields } from "../src/domain/statistics-filter";
import { sumQuantities } from "../src/domain/report-quantity";
import { currentStationDuty, handoverDirections, manualVolume, occupiedPost, customerDestination, productionDecision } from "../src/domain/production";
import { labelRetiredAfterOutbound, warehouses } from "../src/domain/warehouse";
import { test } from "node:test";
import assert from "node:assert/strict";

test("交接班按登录岗位和实体仓权限筛选方向", () => {
  const location = {
    id: "40", warehouseType: "PEELING", warehouseCode: "P1", warehouseName: "一仓",
    enabled: true, actions: ["IN", "OUT", "SHIFT"],
  } as const;
  const place = { ...location, actions: [...location.actions] };
  const post = { warehouse: "PEELING", direction: "IN" } as const;
  assert.deepEqual(handoverDirections(place, null), ["IN", "OUT"]);
  assert.deepEqual(handoverDirections(place, post), ["IN"]);
  assert.deepEqual(handoverDirections(place, { ...post, warehouse: "DRYING" }), []);
  assert.deepEqual(handoverDirections({ ...place, enabled: 0 }, post), []);
  assert.deepEqual(handoverDirections({ ...place, actions: ["IN"] }, post), []);
  assert.deepEqual(handoverDirections({ ...place, actions: ["OUT", "SHIFT"] }, post), []);
});

test("上岗工人的工号来自班次，候选人中可有其他同名工人", () => {
  const duty = currentStationDuty({
    dutyId: "50", workerId: "71", workerName: "张三", workerNo: "W01", startedAtMs: 10000,
    candidates: [{ workerId: "72", workerName: "张三", workerNo: "W02" }],
  });
  assert.equal(duty?.workerNo, "W01");
});

test("仅原木和旋切标签在出库后停止打印，恢复在库可再生成", () => {
  for (const { code } of warehouses) {
    assert.equal(labelRetiredAfterOutbound({ warehouseType: code, stockStatus: "OUTBOUND" }), code === "RAW_WOOD" || code === "PEELING");
    assert.equal(labelRetiredAfterOutbound({ warehouseType: code, stockStatus: "IN_STOCK" }), false);
  }
});

test("分仓来源与趋势分段合计保留 DECIMAL(18,3) 的有效位", () => {
  assert.equal(sumQuantities(["999999999999999.999","0.001","23.500"]), "1000000000000023.5");
  assert.equal(sumQuantities([]), "0");
});
import {
  initialEntry,
  validateEntry,
  decimalCompare,
} from "../src/domain/forms";
import {
  periodRange,
  chineseDate,
  decimalText,
  validDate,
  batchShare,
} from "../src/domain/format";
import {
  recordDetailFields,
  detailValue,
  sourceChannel,
  codingModeLabel,
} from "../src/domain/record-display";
import { printPaper, printCreatedAt } from "../src/domain/print-display";
import type { PrintJob, RecordItem } from "../src/domain/types";
test("设备只读批次字段不加入人工默认，来源明确且缺值不伪造", () => {
  assert.ok(
    recordDetailFields("DRYING").some((field) => field.key === "customerCode"),
  );
  assert.ok(
    recordDetailFields("DRYING").some((field) => field.key === "batchNo"),
  );
  const manual = initialEntry("DRYING", "2026-10-30");
  for (const key of ["targetDeviceIds", "outboundWorkerName"])
    assert.ok(recordDetailFields("PEELING").some(field => field.key === key));
  assert.ok(recordDetailFields("DRYING").some(field => field.key === "outboundCustomerName" && field.label === "成交客户"));
  assert.equal(manual.detail.customerName, undefined);
  assert.equal(manual.detail.customerCode, "");
  assert.equal(manual.detail.batchNo, undefined);
  assert.equal(detailValue(null), "未提供");
  assert.equal(detailValue(""), "未提供");
  assert.equal(detailValue(0), "0");
  assert.equal(sourceChannel("APP_INPUT"), "APP");
  assert.equal(sourceChannel("APP_INPUT", "WEB"), "网页端");
  assert.equal(sourceChannel("APP_INPUT", "APP"), "手机端");
  assert.equal(sourceChannel("AUTO_STACK", "SCREEN"), "设备屏");
  assert.equal(sourceChannel("MANUAL_CODE", "EDGE"), "边沿采集");
  assert.equal(sourceChannel("MANUAL_CODE"), "设备采集");
  assert.equal(codingModeLabel("MANUAL"), "设备人工打码");
  assert.equal(codingModeLabel(undefined), "未提供");
});
test("打印冻结纸张尺寸保留精确字符串，审计创建时间仅转换中文日期而不套工厂时区", () => {
  const job = {
    paperCode: "CUSTOM",
    paperWidthMm: "101.234",
    paperHeightMm: "50.001",
    createTime: "2026-10-30 23:59:59",
  } as PrintJob;
  assert.equal(printPaper(job), "CUSTOM · 101.234 × 50.001 mm");
  assert.equal(printCreatedAt(job), "2026年10月30日 23:59:59");
  assert.equal(printPaper({} as PrintJob), "纸型未提供 · 尺寸未提供");
});
test("来源占比只用同库服务端期内批次，整数精确计算且不造空账本百分比", () => {
  assert.equal(batchShare(1, "2"), "50.00%");
  assert.equal(batchShare(1, "3"), "33.33%");
  assert.equal(batchShare(2, "3"), "66.67%");
  assert.equal(batchShare(0, "0"), "");
  assert.equal(batchShare(1, null), "");
});
test("原木干湿度与等级只接受下拉项，成数可为零，含水率不参与原木入库和查询", () => {
  const raw = initialEntry("RAW_WOOD", "2026-10-30");
  for (const [key, valid, invalid] of [
    ["woodGrade", ["A","B","C","D"], ["", "a", "E", "A级"]],
    ["dryness", ["干","半干","湿"], ["", "全干", "半湿"]],
    ["woodScalePct", ["0", "0.01", "77.75", "100.00"], ["", "-0.5", "0.001", "100.01", "八成"]],
  ] as const) {
    for (const value of valid) {
      raw.detail[key] = value;
      assert.equal(validateEntry(raw)[key], undefined, value);
    }
    for (const value of invalid) {
      raw.detail[key] = value;
      assert.ok(validateEntry(raw)[key], value);
    }
  }
  for (const fields of [recordDetailFields("RAW_WOOD"),filterFields(defaultFilter("RAW_WOOD"))]) {
    for (const key of ["woodGrade","dryness","woodScalePct"]) assert.ok(fields.some(f => f.key === key));
    for (const key of ["woodScaleCode","woodScaleName","moisturePct"]) assert.ok(!fields.some(f => f.key === key));
  }
});
test("原木标签固定十项，区域取入库时快照，标签数量只使用方量", () => {
  const row = { warehouseType:"RAW_WOOD", quantity:"700", detail:{
    woodSpeciesName:"桉木", warehouseCode:"RW01", storageArea:"二区", inboundAreaName:"一区",
    supplierName:"供应商甲", vehiclePlateNo:"鲁A12345", lengthMm:"2600", woodGrade:"A", woodScalePct:"81.25",
    volumeM3:"17.643184", totalPrice:"10000", dryness:"干", unitPrice:"44", tally6cmCount:"700",
  } } as unknown as RecordItem;
  assert.deepEqual(labelSummary(row),[
    ["原木种类","桉木"],["原木仓号","RW01"],["存放区域","一区"],["供应商","供应商甲"],["车牌号","鲁A12345"],
    ["规格","2600 mm"],["等级","A"],["成数","81.25%"],["数量","17.643184 m³"],["原木总价","10000 元"],
  ]);
  delete row.detail.volumeM3;
  assert.equal(labelSummary(row)[8][1],"—");
  Object.assign(row.detail,{volumeGe6M3:"1.000001",volumeLt6M3:"0.200009",inboundAreaName:null});
  assert.equal(labelSummary(row)[8][1],"1.20001 m³");
  assert.equal(labelSummary(row)[2][1],"未分区");
  assert.equal(row.quantity, "700");
});
test("板材的客户代码保留前导零，密度比选填且限烘干正数六位精度", () => {
  for (const type of ["PEELING","DRYING"] as const) {
    const board = initialEntry(type,"2026-10-30");
    for (const value of ["", "000018", "A".repeat(32)]) {
      board.detail.customerCode = value;
      assert.equal(validateEntry(board).customerCode,undefined);
    }
    board.detail.customerCode = "0".repeat(33);
    assert.ok(validateEntry(board).customerCode);
    for (const fields of [recordDetailFields(type), filterFields(defaultFilter(type))]) {
      assert.equal(fields.filter(f => f.key === "customerCode").length,1);
      assert.equal(fields.some(f => f.key === "densityRatio"),type === "DRYING");
      assert.ok(fields.some(f => f.key === "moisturePct"));
    }
  }
  const drying = initialEntry("DRYING","2026-10-30");
  for (const value of ["", "0.000001", "4.5", "999999.999999"]) {
    drying.detail.densityRatio = value;
    assert.equal(validateEntry(drying).densityRatio,undefined);
  }
  for (const value of ["0", "0.000000", "1234567", "1000000", "0.1234567","-2","1e3"]) {
    drying.detail.densityRatio = value;
    assert.ok(validateEntry(drying).densityRatio,value);
  }
  drying.detail.customerCode = "000007";
  drying.detail.customerName = "客户甲";
  assert.deepEqual(labelSummary(drying as unknown as RecordItem).at(-1),["客户代码","000007"]);
});
test("原木码单按6至42公分累计，有小径方量时允许少于入库总根数", () => {
  const d = initialEntry("RAW_WOOD", "2026-10-30");
  d.expectedDutyId = "12";
  d.quantity = "600";
  Object.assign(d.detail, {
    lengthMm: "2600",
    woodSpeciesCode: "FIR", volumeGe6M3:"2.000", volumeLt6M3:"0.500",
    woodGrade: "A",
    supplierName: "供应商",
    vehiclePlateNo: "鲁A12345",
    woodScalePct: "80.50", dryness: "半干",
    largeDiameterRatioPct: "20",
    diameter14RatioPct: "30",
    storageArea: "A区",
    unitPrice: "1.00",
    totalPrice: "600.00",
    tally12cmCount: "590",
  });
  assert.deepEqual(validateEntry(d), {});
  assert.deepEqual(
    Object.keys(d.detail).filter(k => k.startsWith("tally")).sort(),
    Array.from({ length: 19 }, (_, i) => "tally" + (6 + i * 2) + "cmCount").sort(),
  );
  for (const diameter of [34, 36, 38, 40, 42]) {
    assert.equal(d.detail[`tally${diameter}cmCount`], "");
    d.detail[`tally${diameter}cmCount`] = "2";
  }
  d.detail.volumeLt6M3 = "0.000";
  assert.deepEqual(validateEntry(d), {});
  d.detail.tally42cmCount = "1";
  assert.ok(validateEntry(d).tally);
  d.detail.volumeLt6M3 = "0.500";
  assert.deepEqual(validateEntry(d), {});
  d.detail.tally42cmCount = "3";
  assert.ok(validateEntry(d).tally);
  for (const key of Object.keys(d.detail).filter(k => k.startsWith("tally"))) d.detail[key] = "0";
  d.detail.volumeGe6M3 = "0";
  assert.deepEqual(validateEntry(d), {});
  assert.equal(d.detail.largeDiameterRatioPct, "20");
});
test("五个库类人工入库均须账号接班，只有旋切、烘干强制选择设备", () => {
  for (const warehouse of ["RAW_WOOD", "PEELING", "DRYING", "WOOD_CORE", "WHITE_BARK"] as const) {
    const record = initialEntry(warehouse, "2026-11-26");
    const errors = validateEntry(record);
    assert.equal(!!errors.deviceId, warehouse === "PEELING" || warehouse === "DRYING", warehouse);
    assert.ok(errors.expectedDutyId, warehouse);
    assert.equal(errors.storageArea, undefined);
  }
});
test("账号切岗须下班，同岗切仓、切机不改变班次", () => {
  const duty = { dutyId:"9007199254740993", warehouseType:"PEELING" as const, direction:"IN" as const, candidates:[] };
  assert.equal(occupiedPost(duty, "PEELING", "IN"), undefined);
  assert.equal(occupiedPost(duty, "PEELING", "OUT")?.label, "旋切入库岗");
  assert.equal(occupiedPost(duty, "DRYING", "IN")?.warehouse, "PEELING");
  assert.equal(occupiedPost({ ...duty, dutyId: null }, "DRYING", "IN"), undefined);
});
test("本人、代录、无人接班和历史核验均按所选设备班次判断", () => {
  const shift = { dutyId:"101", workerName:"生产员工", workerId:"12", startedAtMs:1 };
  assert.equal(productionDecision(shift,"12",false),"CURRENT");
  assert.equal(productionDecision(shift,"12",true),"HISTORY");
  assert.equal(productionDecision(shift,"13",false),"PROXY");
  assert.equal(productionDecision(shift,"13",true),"PROXY");
  assert.equal(productionDecision(null,"12",false),"START");
  assert.equal(productionDecision(null,"12",true),"REVIEW");
});
test("客户可留空", () => {
  assert.deepEqual(customerDestination("", "   "), {});
  assert.deepEqual(customerDestination("", " 李先生 "), { customerName: "李先生" });
  assert.deepEqual(customerDestination("9007199254740993", "旧输入"), { customerId: "9007199254740993" });
});
test("白皮吨数精确且最多3位，原木数量不得小数", () => {
  const d = initialEntry("WHITE_BARK", "2026-10-30");
  Object.assign(d, {deviceId:"10", expectedDutyId:"20"});
  d.quantity = "2.450";
  d.detail.woodSpeciesCode = "FIR";
  d.detail.machineNumber = "03号";
  assert.deepEqual(validateEntry(d), {});
  d.quantity = "2.4501";
  assert.ok(validateEntry(d).quantity);
  assert.equal(decimalText("999999999.999", 3), "999,999,999.999");
  assert.equal(decimalCompare("999999999999.99", "999999999999.98"), 1);
});
test("旋切入库班组必选且限早中晚，开单员和质检员可留空", () => {
  const d = initialEntry("PEELING", "2026-10-30");
  Object.assign(d, { deviceId: "10", expectedDutyId: "20", quantity: "900", moisturePct: "20" });
  Object.assign(d.detail, {
    lengthMm: "1270",
    widthMm: "840",
    thicknessMm: "1.8",
    boardAttribute: "面板",
    grade: "A",
  });
  assert.deepEqual(validateEntry(d), { team: "请填写班组" });
  d.detail.team = "甲班";
  assert.deepEqual(validateEntry(d), { team: "请选择有效的班组" });
  for (const team of ["早", "中", "晚"]) {
    d.detail.team = team;
    assert.deepEqual(validateEntry(d), {});
  }
  d.detail.issuerName = "开单测试员";
  d.detail.inspectorName = "质检测试员";
  assert.deepEqual(validateEntry(d), {});
});
test("烘干支持自定三维规格、等级和进板状态，质量比可为0", () => {
  const d = initialEntry("DRYING", "2026-10-30");
  Object.assign(d, {deviceId:"10", expectedDutyId:"20", moisturePct:"12.5"});
  d.recordNo = "HG-01";
  d.quantity = "900";
  Object.assign(d.detail, {
    boardAttribute: "面板",
    thicknessMm: "1.7",
    qualityRatioPct: "0",
    grade: "A",
    boardInStatus: "S",
    team: "早",
  });
  assert.deepEqual(validateEntry(d), {});
  d.detail.widthMm = "840";
  d.detail.grade = "特A";
  d.detail.boardInStatus = "湿板";
  assert.deepEqual(validateEntry(d), {});
  d.moisturePct = "101";
  assert.ok(validateEntry(d).moisturePct);
  d.moisturePct = "100";
  d.detail.widthMm = "630";
  d.detail.qualityRatioPct = "101";
  assert.ok(validateEntry(d).qualityRatioPct);
});
test("中文日期和周一至周日窗口不受终端时区转换", () => {
  assert.equal(chineseDate("2026-10-30"), "2026年10月30日");
  assert.deepEqual(periodRange("周", "2026-11-01"), {
    startDate: "2026-10-26",
    endDate: "2026-11-01",
  });
  assert.deepEqual(periodRange("月", "2026-02-28"), {
    startDate: "2026-02-01",
    endDate: "2026-02-28",
  });
  assert.deepEqual(periodRange("全部", "2026-10-30"), {});
});

test("非法业务日期返回校验失败而非抛出格式异常", () => {
  assert.equal(validDate("2026-13-01"), false);
  assert.equal(validDate("2026-02-30"), false);
  assert.equal(validDate("2026-10-30"), true);
});

test("业务时间按工厂时区转换并拒绝春季跳过的本地时间", async () => {
  const { businessInstant } = await import("../src/domain/format");
  assert.equal(businessInstant("2026-11-27", "14:21", "Asia/Shanghai"), Date.UTC(2026, 10, 27, 6, 21));
  assert.throws(() => businessInstant("2026-03-08", "02:12", "America/New_York"));
});
test("两档原木方量按千分位相加，空值与实测零严格区分", () => {
  assert.equal(manualVolume({ volumeGe6M3: "0.001", volumeLt6M3: "0.099" }), "0.100");
  assert.equal(manualVolume({ volumeGe6M3: "", volumeLt6M3: "0.099" }), null);
  assert.equal(manualVolume({ volumeGe6M3: "0", volumeLt6M3: "0.099" }), "0.099");
});

test("标签下载保留API反代前缀、开发代理和既有绝对地址", () => {
  const ticket = "inout/labels/download/test-ticket";
  assert.equal(labelDownloadUrl("https://example.invalid/prod-api/", ticket), "https://example.invalid/prod-api/" + ticket);
  assert.equal(labelDownloadUrl("", "/" + ticket), "/" + ticket);
  assert.equal(labelDownloadUrl("", "https://oss.invalid/file?sig=test"), "https://oss.invalid/file?sig=test");
  assert.throws(() => labelDownloadUrl("", "//unknown.invalid/file"));
});
