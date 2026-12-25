import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { basename, resolve } from "node:path";
import { parse, compileScript } from "vue/compiler-sfc";
import ts from "typescript";
import { createRenderer, defineComponent, h, nextTick, ref, type Component } from "vue";

const require = createRequire(import.meta.url);
const { initPreContext, preJs } = require("@dcloudio/uni-cli-shared/dist/preprocess");
const src = fileURLToPath(new URL("../src/", import.meta.url));

// Run the project's actual Android branch and SFC templates in Vue's standard component renderer.
// Supply uni lifecycle, camera and service callbacks here so tests can control their ordering.
function compileComponent(relative: string, dependencies: Record<string, unknown>): Component {
  const filename = resolve(src, relative);
  const descriptor = parse(readFileSync(filename, "utf8"), { filename }).descriptor;
  assert.ok(descriptor.scriptSetup);
  initPreContext("app");
  descriptor.scriptSetup.content = preJs(descriptor.scriptSetup.content, filename);
  const script = compileScript(descriptor, {
    id: `upstream-test-${basename(filename)}`,
    inlineTemplate: true,
    templateOptions: {
      compilerOptions: { expressionPlugins: ["typescript"], isCustomElement: (tag) => /^[a-z]/.test(tag) },
    },
  });
  const compiled = ts.transpileModule(script.content, {
    compilerOptions: {
      target: ts.ScriptTarget.ES2020,
      module: ts.ModuleKind.CommonJS,
      esModuleInterop: true,
    },
  });
  const load = createRequire(filename);
  const exports: { default?: Component } = {};
  const run = new Function("require", "exports", compiled.outputText);
  run((id: string) => (Object.hasOwn(dependencies, id) ? dependencies[id] : load(id)), exports);
  assert.ok(exports.default);
  return exports.default;
}

type HostNode = {
  tag: string;
  text: string;
  props: Record<string, any>;
  children: HostNode[];
  parent: HostNode | null;
};
const host = (tag: string, text = ""): HostNode => ({ tag, text, props: {}, children: [], parent: null });
function detach(node: HostNode) {
  if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1);
  node.parent = null;
}
const renderer = createRenderer<HostNode, HostNode>({
  createElement: (tag) => host(tag),
  createText: (text) => host("#text", text),
  createComment: (text) => host("#comment", text),
  setText: (node, text) => {
    node.text = text;
  },
  setElementText: (node, text) => {
    node.text = text;
    node.children = [];
  },
  patchProp: (node, key, _prior, value) => {
    node.props[key] = value;
  },
  remove: detach,
  parentNode: (node) => node.parent,
  nextSibling: (node) => node.parent?.children[node.parent.children.indexOf(node) + 1] || null,
  insert(node, parent, before = null) {
    detach(node);
    const i = before ? parent.children.indexOf(before) : -1;
    parent.children.splice(i < 0 ? parent.children.length : i, 0, node);
    node.parent = parent;
  },
});
function find(node: HostNode, predicate: (node: HostNode) => boolean): HostNode | undefined {
  if (predicate(node)) return node;
  for (const child of node.children) {
    const found = find(child, predicate);
    if (found) return found;
  }
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((yes) => {
    resolve = yes;
  });
  return { promise, resolve };
}
const shell = defineComponent({
  setup:
    (_props, { slots }) =>
    () =>
      h("view", {}, slots.default?.()),
});
const icon = defineComponent({ inheritAttrs: false, setup: () => () => null });

for (const requestAlreadyStarted of [false, true]) {
  const timing = requestAlreadyStarted
    ? "上游请求在卸载前已发出，刷新期间返回"
    : "相机在字段卸载后返回，权限刷新后再请求";
  test(`真实入库页：${timing}，重新挂载的输入框显示业务单号`, async (t) => {
    const lookup = deferred<{ recordNo: string }>();
    const calls: unknown[][] = [];
    const api = {
      storageAreas: async (warehouseId: string) => [{ id: "907404", warehouseId, areaName: "旋切一区", enabled: true }],
      areaPreference: async (warehouseId: string) => ({ warehouseId }),
      resolveUpstream: (...args: unknown[]) => {
        calls.push(args);
        return lookup.promise;
      },
    };
    const session = {
      ready: true,
      manager: true,
      factory: { factoryName: "测试工厂", timezone: "Asia/Shanghai" },
      currentScope: () => "tenant/operator/900201",
      inboundTypes: ["PEELING"],
      production: {
        devices: [{ id: "908012", name: "测试旋切设备", code: "QA-PEEL", warehouseType: "PEELING" }],
      },
      inboundOptions: () => [{ id: "907403", warehouseName: "测试旋切仓" }],
      preference: () => undefined,
    };
    let authorize: Promise<boolean> = Promise.resolve(true);
    const auth = { useSession: () => session, requireSession: () => authorize };
    let load!: (route: { warehouse: string }) => void, show!: () => Promise<void>, hide!: () => void, back!: () => boolean;
    const hooks = {
      onLoad: (fn: typeof load) => {
        load = fn;
      },
      onShow: (fn: typeof show) => {
        show = fn;
      },
      onHide: (fn: typeof hide) => {
        hide = fn;
      },
      onBackPress: (fn: typeof back) => { back = fn; },
    };
    const field = compileComponent("components/FormField.vue", { "./AppArrow.vue": icon });
    const upstream = compileComponent("components/UpstreamField.vue", {
      "./FormField.vue": field,
      "../services/api": { api },
      "../stores/session": auth,
    });
    const entry = compileComponent("pages/entry/index.vue", {
      "@dcloudio/uni-app": hooks,
      "../../components/AppShell.vue": shell,
      "../../components/AppIcon.vue": icon,
      "../../components/HelpButton.vue": compileComponent("components/HelpButton.vue", { "./AppIcon.vue": icon }),
      "../../components/AppArrow.vue": icon,
      "../../components/FormField.vue": field,
      "../../components/UpstreamField.vue": upstream,
      "../../components/AccountDuty.vue": icon,
      "../../components/DeviceDuty.vue": icon,
      "../../components/PrinterPreference.vue": icon,
      "../../stores/session": auth,
      "../../services/api": { api },
      "../../composables/page": {},
      "../../services/inbound-print": {},
      "../../composables/page-visible": { usePageVisible: () => ref(true) },
      "../../composables/unsaved": { useUnsavedExit: () => ({ accepted: false, reset() {} }) },
      "../../services/journal": { canonical: JSON.stringify },
    });
    let camera:
      | { onlyFromCamera: boolean; scanType: string[]; success: (result: { result: string }) => void }
      | undefined;
    const prev = Object.getOwnPropertyDescriptor(globalThis, "uni");
    Object.defineProperty(globalThis, "uni", {
      configurable: true,
      value: {
        scanCode: (options: typeof camera) => {
          camera = options;
        },
      },
    });
    t.after(() => {
      if (prev) Object.defineProperty(globalThis, "uni", prev);
      else Reflect.deleteProperty(globalThis, "uni");
    });
    const root = host("root");
    const app = renderer.createApp(entry);
    app.component("scroll-view", shell);
    app.component(
      "picker",
      defineComponent({
        setup:
          (_props, { attrs, slots }) =>
          () =>
            h("picker", attrs, slots.default?.()),
      }),
    );
    app.mount(root);
    t.after(() => app.unmount());
    load({ warehouse: "PEELING" });
    await show();
    await nextTick();
    const source = () => find(root, (n) => n.tag === "input" && n.props["aria-label"] === "来源原木单号");
    const original = source();
    assert.ok(original);
    assert.equal(original.props.value, "");
    const areaPicker = () => find(root, n => n.tag === "picker" && n.props["aria-label"] === "存放区域");
    assert.equal(areaPicker()!.props.value, 1);
    if (requestAlreadyStarted) await areaPicker()!.props.onChange({ detail: { value: 0 } });
    // A second edited field proves that the resumed screen uses the same draft.
    const quantity = () => find(root, (n) => n.tag === "input" && n.props["aria-label"] === "入库数量（张）");
    assert.ok(quantity());
    quantity()!.props.onInput({ detail: { value: "24" } });
    await nextTick();
    const help = find(root, n => n.tag === "button" && n.props["aria-label"] === "查看存放区域说明");
    assert.ok(help);
    help.props.onClick({ stopPropagation() {} });
    await nextTick();
    assert.ok(find(root, n => n.props.role === "dialog"));
    assert.equal(back(), true, "系统返回键先关闭说明");
    await nextTick();
    assert.equal(find(root, n => n.props.role === "dialog"), undefined);
    assert.equal(quantity()!.props.value, "24");
    const button = find(root, (n) => n.tag === "button" && n.text === "扫描上游批次标签");
    assert.ok(button);
    button.props.onClick();
    assert.ok(camera);
    assert.equal(camera.onlyFromCamera, true);
    assert.deepEqual(camera.scanType, ["qrCode"]);
    const qr = "RAW_WOOD|factory_id=900201|record_id=907411";
    if (requestAlreadyStarted) {
      camera.success({ result: qr });
      await nextTick();
      assert.deepEqual(calls, [["PEELING", "908012", qr]]);
    }
    hide();
    await nextTick();
    assert.equal(source(), undefined);
    const refresh = deferred<boolean>();
    authorize = refresh.promise;
    const resumed = show();
    if (requestAlreadyStarted) {
      lookup.resolve({ recordNo: "RW-QA-907411" });
      await Promise.resolve();
      await nextTick();
    } else {
      camera.success({ result: qr });
      await nextTick();
      assert.deepEqual(calls, []);
    }
    assert.equal(source(), undefined);
    refresh.resolve(true);
    await resumed;
    await nextTick();
    const rebuilt = source();
    assert.ok(rebuilt);
    assert.notEqual(rebuilt, original);
    assert.deepEqual(calls, [["PEELING", "908012", qr]]);
    if (!requestAlreadyStarted) {
      assert.equal(rebuilt.props.value, "");
      lookup.resolve({ recordNo: "RW-QA-907411" });
      await Promise.resolve();
      await nextTick();
    }
    assert.equal(source()!.props.value, "RW-QA-907411");
    assert.equal(areaPicker()!.props.value, requestAlreadyStarted ? 0 : 1, "扫码返回后保留本单区域或手选不分区");
    assert.equal(quantity()!.props.value, "24");
  });
}
