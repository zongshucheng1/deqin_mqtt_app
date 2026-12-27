import {
  deploymentIdentity,
  isAllowedApiBase,
  isPrivateLanHttpApi,
  type DeploymentConfig,
} from "../domain/deployment";
import productionUrls from "../domain/production-urls.json";
let bootError = "";
let revision = 0;
export const deploymentRevision = () => revision;
const addressKey = "dq.localServiceAddress.v1";
export const productionLanHost = productionUrls.lan.split("/")[2];
interface DeploymentPorts {
  get(key: string): unknown;
  set(key: string, value: string): void;
  remove(key: string): void;
  clearSession(): void;
  stopHost(): void;
}
let runtimePorts: DeploymentPorts | undefined;
export const deploymentStartupError = () => bootError;
export function recordDeploymentStartupError(message: string) {
  bootError = message;
}

function packageDeployment(): Readonly<DeploymentConfig> {
  if (typeof __DEQIN_DEPLOYMENT__ === "undefined")
    throw new Error("当前安装包部署信息不完整，请联系管理员获取正确版本");
  const config = __DEQIN_DEPLOYMENT__;
  if (!isAllowedApiBase(config) || !config.clientId || !config.rsaPublicKey)
    throw new Error("当前安装包部署信息异常，请联系管理员获取正确版本");
  return config;
}

export function backendAddressInfo() {
  return { apiBaseUrl: deployment().apiBaseUrl, defaultApiBaseUrl: packageDeployment().apiBaseUrl };
}

export function normalizeBackendAddress(value: string): string {
  let address = value.trim().replace(/\/+$/, "");
  if (address === productionLanHost || address === "http://" + productionLanHost)
    return productionUrls.lan;
  if (address === packageDeployment().apiBaseUrl || address === deployment().apiBaseUrl ||
      address === productionUrls.public || address === productionUrls.lan)
    return address;
  if (!address.includes("://")) {
    if (!address.includes(":")) address += ":8080";
    address = "http://" + address;
  }
  if (!isPrivateLanHttpApi(address))
    throw new Error("请输入已配置的生产服务地址，或局域网 IP 和端口，例如 192.168.0.241:8080");
  return address;
}

export function changeBackendAddress(value: string, ports = runtimePorts): boolean {
  const current = deployment();
  const address = normalizeBackendAddress(value);
  if (!ports) throw new Error("应用尚未初始化，请重新打开后再试");
  if (address === current.apiBaseUrl) {
    if (ports.get(addressKey) !== address) ports.set(addressKey, address);
    return false;
  }
  // Clear authorization before publishing a different endpoint; journals retain their original scope.
  ports.stopHost();
  ports.clearSession();
  for (const key of ["dq.factoryId", "dq.workstation", "dq.hostId", "dq.tokenExpiresAt", "dq.tenantId"])
    ports.remove(key);
  const identity = deploymentIdentity({ ...current, apiBaseUrl: address });
  ports.set("dq.deploymentIdentity", identity);
  ports.set(addressKey, address);
  revision++;
  bootError = "";
  return true;
}

export function deployment(): Readonly<DeploymentConfig> {
  const config = packageDeployment();
  const saved = typeof uni !== "undefined" ? uni.getStorageSync(addressKey) : undefined;
  if (typeof saved !== "string" || saved === config.apiBaseUrl) return config;
  // An explicitly saved official address also survives a change of package defaults.
  const override = { ...config, apiBaseUrl: saved, h5Proxy: false };
  return isPrivateLanHttpApi(saved) || isAllowedApiBase(override)
    ? override
    : config;
}
export function apiIdentity(): string {
  return deployment().apiBaseUrl;
}
export function currentDeploymentIdentity(): string {
  return deploymentIdentity(deployment());
}

function previousLocalAddress(identity: unknown): string | undefined {
  if (typeof identity !== "string") return;
  try {
    // A local build stored its default LAN address only as part of the deployment identity.
    const old = JSON.parse(identity);
    if (Array.isArray(old) && old.length === 7 && old[0] === "development" &&
        old[6] === "local-service" && typeof old[1] === "string" && isPrivateLanHttpApi(old[1]))
      return old[1];
  } catch { /* Older identity formats can safely be discarded. */ }
}

export function initializeDeploymentSession(ports: DeploymentPorts): void {
  const previous = ports.get("dq.deploymentIdentity");
  if (previous !== currentDeploymentIdentity()) {
    // Do not reuse a token/host belonging to an address entered in an older build.
    ports.stopHost();
    ports.clearSession();
    for (const key of ["dq.factoryId", "dq.workstation", "dq.hostId", "dq.tokenExpiresAt"])
      ports.remove(key);
    const legacy = previousLocalAddress(previous);
    if (legacy && !ports.get(addressKey)) ports.set(addressKey, legacy);
    ports.set("dq.deploymentIdentity", currentDeploymentIdentity());
  }
  // Pending journals keep their original API/tenant/account/factory identities.
  for (const key of ["dq.server", "dq.clientId", "dq.tenantId", "dq.publicKey"])
    ports.remove(key);
  runtimePorts = ports;
  bootError = "";
}
