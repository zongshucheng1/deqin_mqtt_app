import { test } from "node:test";
import assert from "node:assert/strict";
import { installTestDeployment } from "./helpers/deployment";
import { deployment, normalizeBackendAddress, changeBackendAddress, initializeDeploymentSession, currentDeploymentIdentity, backendAddressInfo } from "../src/services/deployment";
import { request, endpoint } from "../src/services/http";

function fixture() {
  installTestDeployment();
  const data = new Map<string, unknown>();
  const events: string[] = [];
  const ports = {
    get: (key: string) => data.get(key),
    set: (key: string, value: string) => { data.set(key, value); },
    remove: (key: string) => { data.delete(key); },
    stopHost: () => { events.push("stop"); },
    clearSession: () => { events.push("clear"); data.delete("dq.token"); },
  };
  (globalThis as any).uni = { getStorageSync: ports.get, setStorageSync: ports.set, removeStorageSync: ports.remove };
  return { data, events, ports };
}

test("local address accepts bare LAN addresses and rejects public hosts, credentials and paths", () => {
  fixture();
  assert.equal(normalizeBackendAddress("192.168.0.241"), "http://192.168.0.241:8080");
  assert.equal(normalizeBackendAddress(" 192.168.0.241:8080/ "), "http://192.168.0.241:8080");
  assert.equal(normalizeBackendAddress("http://10.0.1.2:9000"), "http://10.0.1.2:9000");
  for (const value of ["", "8.8.8.8:8080", "localhost:8080", "192.168.0.1:0", "192.168.0.1:65536", "192.168.000.1:8080", "192.168.0.1/api", "user@192.168.0.1:8080", "192.168.0.1?x=1", "https://192.168.0.1:8080"])
    assert.throws(() => normalizeBackendAddress(value), /局域网/);
});

test("Meizhi production address can be selected and restored on startup", () => {
  const { ports } = fixture();
  const address = "https://meizhi.deqin.info/prod-api";
  assert.equal(changeBackendAddress(address + "/", ports), true);
  initializeDeploymentSession(ports);
  assert.equal(deployment().apiBaseUrl, address);
  assert.throws(() => normalizeBackendAddress(address + "/other"), /局域网/);
});

test("local display keeps the package default separate from a saved or changed address", () => {
  const { data, ports } = fixture();
  data.set("dq.localServiceAddress.v1", "http://192.168.124.16:8080");
  assert.deepEqual(backendAddressInfo(), {
    apiBaseUrl: "http://192.168.124.16:8080",
    defaultApiBaseUrl: "https://isolated.invalid",
  });
  changeBackendAddress("10.0.0.2:9000", ports);
  assert.deepEqual(backendAddressInfo(), {
    apiBaseUrl: "http://10.0.0.2:9000",
    defaultApiBaseUrl: "https://isolated.invalid",
  });
  assert.equal(deployment().profile, "production");
  assert.equal(changeBackendAddress("https://isolated.invalid", ports), true);
  assert.equal(data.get("dq.localServiceAddress.v1"), "https://isolated.invalid");
  assert.equal(backendAddressInfo().apiBaseUrl, "https://isolated.invalid");
  assert.equal(changeBackendAddress("https://isolated.invalid", ports), false);
});

test("explicitly saving the current official address keeps it and its session after a package URL change", () => {
  const { data, events, ports } = fixture();
  initializeDeploymentSession(ports);
  data.set("dq.token", "synthetic-session");
  events.length = 0;

  assert.equal(changeBackendAddress("https://isolated.invalid", ports), false);
  installTestDeployment({ apiBaseUrl: "https://new-default.invalid" });
  initializeDeploymentSession(ports);

  assert.deepEqual(backendAddressInfo(), {
    apiBaseUrl: "https://isolated.invalid",
    defaultApiBaseUrl: "https://new-default.invalid",
  });
  assert.equal(changeBackendAddress("https://isolated.invalid", ports), false);
  assert.equal(data.get("dq.token"), "synthetic-session");
  assert.deepEqual(events, []);
});

test("changing local address clears old authorization and preserves scoped pending records", () => {
  const { data, events, ports } = fixture();
  const journal = [{ scope: "old-backend", requestKey: "pending-original" }];
  data.set("dq.pending", journal);
  data.set("dq.token", "synthetic-old-token");
  data.set("dq.hostId", "old-host");
  changeBackendAddress("192.168.0.30:8081", ports);
  assert.deepEqual(events, ["stop", "clear"]);
  assert.equal(deployment().apiBaseUrl, "http://192.168.0.30:8081");
  assert.equal(data.has("dq.token"), false);
  assert.equal(data.has("dq.hostId"), false);
  assert.equal(data.get("dq.pending"), journal);
  assert.equal(data.get("dq.deploymentIdentity"), currentDeploymentIdentity());
  initializeDeploymentSession(ports);
  assert.deepEqual(events, ["stop", "clear"]);
  changeBackendAddress("http://192.168.0.30:8081", ports);
  assert.deepEqual(events, ["stop", "clear"]);
});

test("failed native cleanup keeps the production endpoint and invalid HTTP overrides are ignored", () => {
  const { data, ports } = fixture();
  assert.throws(() => changeBackendAddress("192.168.0.30:8080", { ...ports, clearSession() { throw new Error("secure-store-failed"); } }), /secure-store/);
  assert.equal(deployment().apiBaseUrl, "https://isolated.invalid");
  data.set("dq.localServiceAddress.v1", "http://8.8.8.8:8080");
  assert.equal(deployment().apiBaseUrl, "https://isolated.invalid");
  data.set("dq.localServiceAddress.v1", "http://192.168.0.30:8080");
  initializeDeploymentSession(ports);
  assert.equal(deployment().apiBaseUrl, "http://192.168.0.30:8080");
  assert.throws(() => changeBackendAddress("https://other.invalid", ports), /局域网/);
});

test("late response from previous backend cannot expire the new session or supply data", async () => {
  const { ports } = fixture();
  let callback: any;
  (globalThis as any).uni.request = (options: any) => { callback = options; };
  const response = request("/auth/tenant/list", { auth: false });
  changeBackendAddress("10.0.0.2:8080", ports);
  callback.success({ statusCode: 401, data: { code: 401 } });
  await assert.rejects(response, /连接地址已更改/);
});

test("the first authenticated request after a switch uses the LAN address and no previous token", async () => {
  const { data, ports } = fixture();
  initializeDeploymentSession(ports);
  data.set("dq.token", "old-session");
  let sent: any;
  (globalThis as any).uni.request = (options: any) => {
    sent = options;
    options.success({ statusCode: 200, data: { code: 200, data: null } });
  };
  changeBackendAddress("192.168.31.10", ports);
  await request("/inout/context");
  assert.equal(sent.url, "http://192.168.31.10:8080/inout/context");
  assert.equal(sent.header.Authorization, undefined);
  assert.equal(sent.header.clientid, "isolated-test-client");
});

test("switching A to B to A still rejects an old A response", async () => {
  const { ports } = fixture();
  let callback: any;
  (globalThis as any).uni.request = (options: any) => { callback = options; };
  const response = request("/auth/tenant/list", { auth: false });
  changeBackendAddress("10.0.0.2:8080", ports);
  changeBackendAddress("https://isolated.invalid", ports);
  callback.success({ statusCode: 200, data: { code: 200, data: { old: true } } });
  await assert.rejects(response, /连接地址已更改/);
});

test("failed address persistence keeps old endpoint and rechecks authorization on restart", () => {
  const { data, ports, events } = fixture();
  data.set("dq.token", "synthetic-old-token");
  assert.throws(() => changeBackendAddress("10.0.0.2:8080", {
    ...ports, set(key, value) { if (key === "dq.localServiceAddress.v1") throw new Error("disk-full"); ports.set(key, value); },
  }), /disk-full/);
  assert.equal(deployment().apiBaseUrl, "https://isolated.invalid");
  assert.equal(data.has("dq.token"), false);
  initializeDeploymentSession(ports);
  assert.deepEqual(events, ["stop", "clear", "stop", "clear"]);
  assert.equal(data.get("dq.deploymentIdentity"), currentDeploymentIdentity());
});

test("upgrading from a local build restores the old default only after clearing authorization", () => {
  const { data, ports } = fixture();
  const old = JSON.stringify(["development", "http://10.0.0.2:8080", "client", "discovery", "", "key", "local-service"]);
  data.set("dq.deploymentIdentity", old);
  assert.throws(() => initializeDeploymentSession({ ...ports, clearSession() { throw new Error("clear-failed"); } }), /clear-failed/);
  assert.equal(deployment().apiBaseUrl, "https://isolated.invalid");
  initializeDeploymentSession(ports);
  assert.equal(deployment().apiBaseUrl, "http://10.0.0.2:8080");
  assert.equal(data.get("dq.deploymentIdentity"), currentDeploymentIdentity());
});

test("a saved LAN override disables the H5 proxy and restores it when switching back", () => {
  const { ports } = fixture();
  installTestDeployment({ profile: "development", h5Proxy: true });
  assert.equal(endpoint(), "");
  changeBackendAddress("192.168.0.31", ports);
  assert.equal(endpoint(), "http://192.168.0.31:8080");
  changeBackendAddress("https://isolated.invalid", ports);
  assert.equal(endpoint(), "");
});
