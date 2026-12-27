import { createPublicKey } from "node:crypto";
import { loadEnv } from "vite";
import { resolveDeployment } from "../src/domain/deployment";
import productionUrls from "../src/domain/production-urls.json";
try {
  const env = loadEnv("production", process.cwd(), "");
  const config = resolveDeployment(env, "production", "app");
  if (config.apiBaseUrl !== productionUrls.lan || env.VITE_APP_UPDATE_BASE_URL !== productionUrls.public)
    throw new Error("请核对生产内网业务地址和公网 HTTPS 更新地址");
  const pem = config.rsaPublicKey.includes("BEGIN PUBLIC KEY")
    ? config.rsaPublicKey
    : `-----BEGIN PUBLIC KEY-----\n${config.rsaPublicKey}\n-----END PUBLIC KEY-----`;
  if (createPublicKey(pem).asymmetricKeyType !== "rsa")
    throw new Error("必须预置有效的平台RSA公钥");
  console.log(
    "Production deployment PASS (LAN API, HTTPS updates and encrypted login)",
  );
} catch (error) {
  console.error(error instanceof Error ? error.message : "部署配置检查失败");
  process.exitCode = 1;
}
