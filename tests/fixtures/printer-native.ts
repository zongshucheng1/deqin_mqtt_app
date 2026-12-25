/** Test-build alias only. Never imported by a production configuration or source module. */
import type { HostStatus } from "../../src/services/native";
const calls: { method: string }[] = [];
(globalThis as any).__printerFixture = { calls };
const host: HostStatus = {
  supported: true, running: true, state: "RUNNING",
  binding: { configured: true, hostId: "9223372036854775400", factoryId: "9007199254740993", printerIds: ["9223372036854775500"], deviceStreams: [] },
};
export function initializeSessionStorage() {}
export function stopLegacyPrinting() { calls.push({ method: "device.stop" }); }
export const nativeHost = {
  status() { calls.push({ method: "host.status" }); return structuredClone(host); },
  stop() {
    calls.push({ method: "host.stop" });
    host.running = false;
    host.state = "STOPPED";
    return structuredClone(host);
  },
  clear() { throw new Error("Fixture forbids credential/evidence clearing"); },
  async configure() { throw new Error("Unexpected host configuration"); },
  async start() { throw new Error("Unexpected host startup"); },
};
