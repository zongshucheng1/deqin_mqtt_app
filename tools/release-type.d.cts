export function updateConfig(root: string, env: Record<string, string | undefined>): {
  baseUrl: string;
  publicKey: string;
  nativeFingerprint: string;
  runtimeTag: string;
};
export function publicKeyFingerprint(pem: string): string;
