import { endpoint } from "./http";
import { deployment, deploymentRevision } from "./deployment";
import { sessionToken } from "./session-token";
export type LabelTemplate = "PC_80" | "STANDARD";

export function labelPreview(
  factoryId: string,
  recordId: string,
  template: LabelTemplate,
): Promise<string> {
  const token = sessionToken.get(),
    revision = deploymentRevision();
  return new Promise((resolve, reject) =>
    uni.request({
      url:
        endpoint() +
        "/inout/records/" +
        encodeURIComponent(recordId) +
        "/label-preview",
      method: "GET",
      data: { factoryId, template },
      responseType: "arraybuffer",
      timeout: 20000,
      header: {
        Accept: "image/png",
        clientid: deployment().clientId,
        Authorization: "Bearer " + token,
      },
      success(res) {
        if (revision !== deploymentRevision() || token !== sessionToken.get())
          return reject(new Error("登录或服务地址已变更，请重新打开预览"));
        const bytes = new Uint8Array(res.data as ArrayBuffer);
        if (
          res.statusCode !== 200 ||
          bytes[0] !== 137 ||
          bytes[1] !== 80 ||
          bytes[2] !== 78 ||
          bytes[3] !== 71
        )
          return reject(
            new Error(
              res.statusCode === 403
                ? "当前账号无权预览该标签"
                : "未能获取该批次的标签预览，请重试",
            ),
          );
        resolve(
          "data:image/png;base64," +
            uni.arrayBufferToBase64(res.data as ArrayBuffer),
        );
      },
      fail: () => reject(new Error("无法连接标签服务，请检查网络后重试")),
    }),
  );
}
