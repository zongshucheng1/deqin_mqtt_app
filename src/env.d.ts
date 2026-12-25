/// <reference types="vite/client" />
declare const __DEQIN_DEPLOYMENT__: Readonly<import("./domain/deployment").DeploymentConfig>;
declare const __DEQIN_UPDATE__: Readonly<{ baseUrl: string; publicKey: string; runtimeTag: string; nativeFingerprint: string }>;
declare module "*.vue" {
  import type { DefineComponent } from "vue";
  const component: DefineComponent;
  export default component;
}
declare module "@/uni_modules/deqin-host" {
  export function appUpdate(command: string): Promise<string>;
  export function appUpdateActivity(action: string, sha256: string): string;
  export function configureFromServer(
    apiUrl: string,
    sessionToken: string,
    hostId: string,
    factoryId: string,
    clientId: string,
  ): Promise<string>;
  export function startHost(): string;
  export function stopHost(): string;
  export function getHostStatus(): string;
  export function getSessionToken(): string;
  export function setSessionToken(token: string): string;
  export function clearSessionToken(): string;
  export function requestHostPermissions(): Promise<string>;
  export function clearHostCredentials(): void;
  export function stopDevicePrinting(): string;
}
