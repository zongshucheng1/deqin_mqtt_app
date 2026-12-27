# Android 采集与打印原生模块

2026-11-24 MQTT 当天留存版源码恢复自历史提交 `4fabf8f0`。该提交附带 AAR 与最新版 APP 原 AAR 的 SHA256 均为 `E1B4AC2F8CCD986C520B6D9972DFAFA57C9B72D3FF70291462C45EE7D5187A39`。

采集请求现在携带持久投递序号 `deliverySequence`，接收事务同时保存启动代次、租约 ID、围栏令牌和规则版本。重试沿用原键和序号，每流顺序等待结果；旧代次、旧租约或旧规则只回查已提交结果后退役，不会套用新身份重放旧触发。规则配置仍须停止主机后重新获取，下一次启动建立新基线。`SNAPSHOT_ONLY`、`APPLIED`、`REVIEW_REQUIRED` 确认后删除本机待投递载荷。

SQLite 采集队列最多 4096 条、16 MiB，每条原文最多 256 KiB。本机短期池按接收时间 `receivedAtMs` 的北京时间自然日保留，库存业务 `occurredAt` 保持既有规则。启动及运行中每 10 秒扫描当前与以前配置的本应用 scope 库，物理删除今天之前的待投递原文并执行 WAL checkpoint；已识别的旧无 scope 库也清理过期原文，不导入或执行其中证据。打印和命令证据保持原有业务流程。设备关机或服务停止期间，补扫在下次启动执行。HTTP 回查跨过零点时会重新检查日界，昨日原文不会随后提交。

MQTT 使用稳定 clientId 和持久会话。QoS1 ACK 等待 SQLite 成功完成；写盘失败或队列满会断开连接，不报告虚假的持久化成功。只有成功落盘的请求支持沿用原键与序号进行 HTTP 重试。DUP 报文一律只标记基线缺口，不能把重复低位用于重新布防；首次 SQLite 写入失败后的 Broker 重投也不会自动补交原业务动作，需要核对缺口并等待新可信基线。

开发版 SQLite 从版本 1 升为 2，清除缺少新投递身份的旧采集原文和旧解析状态，重新建立基线。当前信号状态仅覆盖经过验证的规范字段值。167 项 JVM 回归与 release AAR 构建已通过。更新代码后使用本工程的构建命令，再运行 `./package-plugin.ps1 -Destination ../src/uni_modules` 更新 APP 插件。正式 APK 需随后重建自定义基座或重新打包。

本次在独立 `MQTT_Daily_API30` 模拟器的 `com.deqin.inout.sessiontest` 测试包实际执行 11 项 SQLite 隔离及原文删除用例并通过，覆盖日界删除、跨 scope 清理、旧库升级、状态重建、已确认原文删除及数据库字节中原文清除。测试使用合成数据，未接入现场设备。

本目录包含可独立编译的 Kotlin Android library 和 uni-app UTS 插件。0.1.12增加当前设备直接打印，以及指定Android设备处理机器入库标签的后台服务；普通打印无需启动旧主机或完成测试页确认。统一后端管理权限、任务和标签，原生层保留发送证据，结果不明时不自动重发。旧采集主机能力仍供高级后台采集使用。不包含旧MySQL、SSH、MinIO或Broker固定密码。

0.1.15 按用户决定改为局域网打印，启用既有 IPP/IPPS 自动发现、纸张能力检测和默认打印机执行链路。该历史版本使用当时的业务站点（当前美志地址见 [本地打包说明](../APP-RELEASE.md)），独立联网运行无需 ADB reverse。新网络打印机尚未选定，支持网口或 Wi-Fi 本身不等于支持当前 IPP/IPPS 协议，80×80 mm 必须通过实际设备能力检测及出纸验收。

之前的 GE540 USB/OTG 开发代码保留作历史依据，本版停用其发现、授权及发送入口，包括旧冻结 USB 任务；已有发送证据仍可核对，不会改投网络机或自动重发。`USB_BYTES` 仅代表历史字节传输，不代表已出纸。此前单元测试和模拟器标签渲染记录不代表 USB 或新网络机现场验收。

## 构建与接入

使用 JDK 21、Gradle 8.13、AGP 8.13.2、Kotlin 1.8.10 和 compileSdk 34，最低 Android 8.0/API 26。最终 uni-app 包的 targetSdk 由集成工程固定。清单包含采集和打印使用的前台设备服务权限。

```powershell
$env:JAVA_HOME='D:\Development\Java\jdk-21.0.12'
$env:ANDROID_HOME='C:\Users\deqin\AppData\Local\Android\Sdk'
.\gradlew.bat :host-runtime:testDebugUnitTest :host-runtime:assembleRelease --offline --console=plain
.\package-plugin.ps1 -Destination ..\src\uni_modules
```

构建结果为 `host-runtime/build/outputs/aar/host-runtime-release.aar`。`uni_modules/deqin-host/utssdk/app-android/libs/deqin-host-runtime.aar` 是供 HBuilderX 自定义基座使用的副本，修改 Kotlin 后必须重新构建并执行打包脚本。业务工程使用 `// #ifdef APP-PLUS` 条件导入 `@/uni_modules/deqin-host`，再在运行时检查 Android 平台。H5、iOS、小程序不提供持续采集或局域网打印替代实现。

UTS/AAR 接入遵循 [DCloud UTS Android 指南](https://uniapp.dcloud.net.cn/plugin/uts-for-android.html)，需要包含本插件的自定义基座或正式 Android 包，标准基座无法凭 JS 编译获得原生服务。历史0.1.2已打包并在独立API30模拟器完成限定页面验收，自定义基座也已验证安全会话桥；本次0.1.3为新的AAR，需分别核对资源构建、签名包和运行结果，见[实施入口](../implementation/README.md)。

## UTS 接口

| 方法 | 返回 | 用途 |
| --- | --- | --- |
| `getPrintDeviceId()` | string | 本设备独立随机身份，存于Android不参与备份的目录 |
| `printDeviceLabel(apiUrl, clientId, requestJson)` | `Promise<string>` | 读取加密会话，准备同一后端任务、下载并校验标签，发送到冻结的本机默认打印机 |
| `startDevicePrinting(apiUrl, clientId, configurationJson)` | JSON string | 为指定机器仓库启动后台打印；不启动采集或旧主机 |
| `stopDevicePrinting()` | JSON string | 停止后台打印，保留任务和发送证据 |
| `configureFromServer(apiUrl, sessionToken, hostId, factoryId, clientId)` | `Promise<string>` | 原生直接读取后端受权 runtime 配置，Broker 凭据不经过页面 DTO；clientId与平台登录一致 |
| `requestHostPermissions()` | `Promise<string>` | 前台申请 Android 13+ 通知权限；拒绝或永久拒绝均给出可处理状态 |
| `startHost()` | JSON string | 由前台 Activity 申请启动，仍需轮询真实状态 |
| `stopHost()` | JSON string | 停止服务，不删除未结证据 |
| `getHostStatus()` | JSON string | 运行状态、bootId、需人工恢复标记和能力 |
| `clearHostCredentials()` | void | 退出主机授权时停止并清除加密配置，不删除执行证据 |
| `getSessionToken()` | string | 同步读取 Android 登录令牌；未保存返回空串，读取/解密失败抛出明确错误 |
| `setSessionToken(token)` | void | 同步加密并持久提交登录令牌，失败抛错，不返回虚假成功 |
| `clearSessionToken()` | void | 同步删除登录令牌密文，删除失败抛错 |
| `probePrinter(endpointUri, widthMm, heightMm)` | `Promise<string>` | 真实读取 IPP 设备/纸型/格式能力；不出纸 |
| `testPrinter(requestJson)` | `Promise<string>` | 真实人工试打一份专用测试图，持久记录意图与回执 |
| `getPrinterTest(requestKey)` | `Promise<string>` | 查询已有试打和可靠远端状态，不自动再次发送 |
| `startPrinterDiscovery(timeoutMs=12000)` | JSON string | 前台开始有界局域网 DNS-SD 搜索，不要求配置或启动主机 |
| `startUsbPrinterDiscovery()` | JSON string | 保留兼容导出；0.1.15 返回不支持，不访问 USB 硬件 |
| `getPrinterDiscovery(scanId)` | JSON string | 读取该次搜索快照，不启动新网络请求 |
| `cancelPrinterDiscovery(scanId)` | JSON string | 取消搜索、使旧候选失效并释放多播锁 |
| `probeDiscoveredPrinter(scanId,candidateId,widthMm,heightMm)` | `Promise<string>` | 按搜索标识检测局域网候选；返回 `DISCOVERY_ONLY`，不替代实际出纸确认；0.1.15 拒绝 USB 候选 |

网络方法在 UTS IO dispatcher 执行。`configureHost(configurationJson)` 仅供原生集成测试/受控配置使用；生产界面应使用 `configureFromServer`。会话过期后暂停动作，重新获取配置后由前台恢复。

三个会话方法保持同步，供请求头在发出 HTTP 前读取令牌。它们通过独立 AndroidKeyStore 别名 `inout-app-session-token-v1`、AES-256-GCM 和应用私有 `inout_app_session_v1` SharedPreferences 保存单条版本化密文，IV 每次由提供者重新生成，附加认证数据绑定该用途；与固定主机 `HostSecrets` 互不读取或清除。保存和删除使用 `commit()` 并校验结果，错误仅暴露 `SESSION_TOKEN_READ_FAILED` / `SESSION_TOKEN_WRITE_FAILED` / `SESSION_TOKEN_CLEAR_FAILED`，不包含 token 或底层异常详情。读取时密钥缺失或密文损坏必须报错，不生成替代密钥、不把失败当作普通未登录，也不回退普通 storage。旧未发布 Android 的普通 token 不迁移；前端只删除旧 `dq.token`，要求重新登录。恢复了密文而 AndroidKeyStore 密钥未恢复时，需显式清除会话后重新登录。系统/硬件是否将密钥放在 TEE/StrongBox 取决于设备，本实现不要求 StrongBox，也不宣称全部终端都具备硬件密钥保护。实现参照 [Android Keystore 官方说明](https://developer.android.com/privacy-and-security/keystore)。JVM 测试使用真实 JCE AES-GCM 验证加密、篡改和失败语义；不替代目标设备上的 AndroidKeyStore 实机验收。

`getHostStatus()` 的 `binding` 仅返回已保存配置中的工厂、主机、设备流和打印机 ID，不返回 Broker 凭据或执行令牌。`connection` 由实际 HTTP 成功/失败、已确认心跳和 MQTT SUBACK/断线更新；最近消息时间来自与消息同事务持久化的 SQLite 状态，旧证据时间未知时不补造。`evidence` 是当前绑定的本地待同步事件数和未结打印证据数，`countsAvailable=false` 表示读取失败或尚未绑定，不能按零显示，也不能将该计数称为服务端待打印队列。`leases` 是本机缓存的租约观察值，`LOCAL_VALID` 不代替发送前的服务端 fencing 校验；停止后不声称仍持有执行权。诊断 `faults` 只提供经过限制的故障代码与真实观察时间，不泄露 URL、payload、token 或 claim/fence。

### 后端与主机执行证据隔离（0.1.7）

SQLite 文件按完整 API base、工厂 ID 和主机 ID 进行隔离，名称为 `inout_execution_evidence_v2_<SHA256>.db`。身份采用 UTF-8 长度前缀编码后计算摘要，不包含 token、clientId 或账号。仅统一 API 的协议/主机大小写、默认端口和尾部斜线；保留路径大小写、编码、双斜线、点路径及非默认端口，避免不同反向代理路径共用证据。URL 含账号、查询或片段时拒绝配置。文件身份只用于存储隔离，不代替后端授权及网络安全检查。

HostService、停止态状态查询、试打和试打结果查询均必须提供当前配置才能打开对应数据库。没有主机配置时，状态查询不打开或创建数据库。相同 scope 的重新配置保留未结事件与打印证据；后端、工厂或主机改变后，旧记录不会被交给新 scope 的恢复执行器。清除主机凭据仅停止服务并清除 HostSecrets，保留所有 scope 数据库及其 WAL/SHM 文件。

旧固定文件 `inout_execution_evidence.db` 及其 `-wal`、`-shm` 任一存在时，一律原地保留隔离，不打开、不导入、不迁移、不自动清空。旧库缺少可证明的后端身份，本版不宣称恢复其未结动作。状态返回 `EVIDENCE_LEGACY / LEGACY_EVIDENCE_ISOLATED`；计数为不可用及 null，不能显示为零或“全部完成”。需要人工核验旧执行结果后再安排后续处置，切换配置不会解除旧证据隔离。

2026 年 10 月 24 日，本次原生库通过全部 64 项 JVM 测试（含 7 项 scope 回归）、release AAR 与独立测试 APK 构建，并在任务专用 Android 11/API 30 x86 模拟器执行 6 项真实 SQLite 隔离测试及既有 4 项 AndroidKeyStore 测试，共 `OK (10 tests)`。覆盖跨后端/工厂/主机同 ID 的 PENDING、UNKNOWN 和试打证据隔离、同 scope 重开、旧 DB/WAL/SHM 字节不变、未配置状态不建库、清除凭据后保留原 scope。构建产物及两处插件 AAR 的 SHA256 均为 `7c74102b8e108a2d4fb3207b492558a5c6bc14ad5f141b958a13ea992880bdea`。这不代表 0.1.7 APK、华为真机业务、网络打印或现场断电已经验收。见[本次原生隔离验证](../implementation/native-scope-017-verification-20261024.json)及[独立 Android 测试](../implementation/native-scope-017-instrumentation-20261024.json)。

试打请求需携带稳定 `requestKey`、`printerResourceKey`、`configFingerprint`、`endpointUri`、`protocol`、`paperWidthMm`、`paperHeightMm`、偏移及服务端专用测试文件的 `downloadUrl/contentSha256`。试打不建库存、业务标签或第二套业务任务；同请求键返回原证据。`SUBMITTED` 仅表示打印机接受，`COMPLETED` 需 IPP job-state=9，纸张和二维码是否合格仍由现场人工确认。试打证据应上传后端绑定当前配置指纹，再允许确认自动打印。

## 采集与恢复

- MQTT 3.1.1 使用每主机稳定 clientId、`cleanSession=false`、QoS 1 订阅、指数退避重连；TLS 使用系统信任和主机名验证，无忽略证书开关。
- 每个增量、低电平和首快照先与本地状态在 SQLite 同事务持久保存，再 PUBACK。消息保持插入顺序提交；HTTP 超时查询并重放原 `requestKey`。本地日志保存执行证据，不拥有业务队列权威。
- 服务端重新验证规则版本、topic、payload、来源、租约和边沿，独立派生入库。客户端归一化值只用于诊断，不作为接口入库事实。
- 首次、重连、retained、规则版本改变、设备代次变化建立基线，不把高位直接当新入库；缺少/倒退序号和冲突消息保留待核验，不推算缺失批次。
- 烘干保留旧脚本 alias/wrapper/数组解析，`sd` 读取 `sqty`，`offon` 读取 `qty`，尺寸默认除 10，保留等级/进板状态/班组枚举。倍率必须由核验规则下发。
- 按用户2026年10月23日补充，旋切自动入库接入统一后端接口，后续旋切机 MQTT 消息在该链路接入。Android 只领取已核验的烘干采集规则和对应 Broker 主题；旋切规则不申请本机 CAPTURE 租约，不阻断同工厂的烘干与打印。兼容旧完整配置时，旋切诊断标记为 `EXTERNAL_INGESTION`，不代表本机已收到消息，也不计入本机待同步数量。
- HTTP 响应必须是 `code=200` 且具有 `data` 的平台结果对象。空白、HTML、缺少字段或普通404均保留待核验状态；仅事件按键查询明确返回 `404/EVENT_NOT_COMMITTED` 时允许继续原事件提交，打印领取的404不能当作空队列。
- `zf` 不在本地挑选“最新一条”删除。作废范围与结果由后端同规则/流事务判定。
- 设备复位只领取服务端已提交事件派生的命令；验证租约、设备代次、边沿代次、有效期及单一目标字段。发送前持久 `PUBLISHING`，Broker PUBACK 仅为 `PUBLISHED`，目标设备回报低位才为 `ACKNOWLEDGED`。未知不盲重发。若真实网关必须同时发送 sd/zf 完整快照，当前单字段复位适配不得启用，需先核实并改造代次保护。

## 打印安全边界

现场已确认型号为 **Brother DCP-T426W**。0.1.9 改为在打印设置搜索并选择同一局域网中实际公布的打印服务，分别保存各仓库默认打印机；不再手填 IPP/URI，不猜队列路径。纸型须与设备实际装纸一致，继续执行授权能力检测、试打与人工确认。[Brother 官方下载页](https://support.brother.com/g/b/downloadlist.aspx?c=in&lang=en&os=10077&prod=dcpt426w_all)明确该型号不支持 AirPrint；其[官方说明书](https://support.brother.com/g/s/id/htmldoc/mfc/cv_dcp220/ase/html/GUID-9D01DB2B-F5A2-46C0-B3CF-430DE510DE06_1.html)说明 IPP/IPPS。不能据型号或 mDNS 广告推断 PDF/PWG/JPEG 支持。本目录保留旧 APP 已脱敏的实际协议样本用于回归，但不是当前现场连接或本版出纸证据。

### 0.1.9 前台发现和发送网络

发现固定查询 `_ipp._tcp.`、`_ipps._tcp.`，默认12秒，范围5–20秒，每次最多32个候选。原生保存独立 scanId、candidateId 和回调代次，序列解析；取消、页面离开或新搜索使旧候选失效。结束搜索停止对应监听并释放 `MulticastLock`，不启动 HostService，不读取 HostSecrets，不建执行数据库。`READY` 仅说明地址/端口/路径已解析；`probeDiscoveredPrinter` 才读取实际媒体/格式/操作能力。成功返回 `verificationScope=DISCOVERY_ONLY`，不包含或伪造 hostId/bootId 验证依据。实际默认目标仍由后端仓库打印配置和授权资源决定。

SRV 端口和 TXT `rp` 是目标来源；缺少 `rp`、不受支持的地址、缺失 IPv6 scope 或超出后端512字符限制都明确报错。路径保留大小写、内部斜线及 `%2F` 等转义；广告根路径 `/` 保持根路径。IPP 客户端不再为裸地址或根路径尝试其他队列。只读探测不发送 Print-Job、Validate-Job 或测试页；IPPS 继续使用系统信任和数字 IP SAN 检查，不忽略证书，也不遇错降级为 IPP。

搜索枚举所有当前 Wi-Fi/以太网网络，不依赖 `activeNetwork` 或互联网可用标志，也不访问 SSID/位置。Android 26–33 用旧 NSD API，因此只能得到系统提供的单个地址，且系统解析不能真正取消；本地忽略迟到结果、保留至多一个在途解析，并在诊断中如实保留该限制。Android34起以受保护的反射读取全地址并停止解析，编译 SDK 仍33；新框架回调和 JSON DTO 有明确的 consumer keep 规则。停止发现失败最多重试一次，无法确认停止时保留未结监听计数/诊断，不伪报已释放系统监听。

授权检测、试打、试打查询以及固定主机正常发送/恢复查询，均按冻结 URI 地址、当前 Wi-Fi/以太网 on-link 路由和 IPv6 scope 选择唯一网络并调用 `Network.openConnection`。不绑定整个 APP、不持久化 Network handle；4G为默认网络时仍可使用匹配的局域网。VPN、缺少匹配和接口地址重叠会明确失败。队列目标、租约、MAY_HAVE_SENT、UNKNOWN 和 SQLite scope 不因发现或默认选择而改写。地址变化后重新搜索选择；不静默替换旧作业目标，也不自动改用第一台在线打印机。

当前 target35 的局域网访问继续使用 INTERNET；只新增 Wi-Fi 状态和多播锁的普通权限。按[Android 官方局域网权限说明](https://developer.android.com/privacy-and-security/local-network-permission)，不为 target35 请求未来 target37 的 ACCESS_LOCAL_NETWORK，也不增加无关位置/附近设备弹窗。

- 仅实现 IPP/IPPS 的网络协议。复用并扩展旧 APP 的 IPP 编解码、Validate-Job、A4 PDF/PWG/JPEG 渲染；自定义标签尺寸需设备明确报告对应 media 或 media-col，不能“发图片到 9100”冒充支持。RAW TCP/厂商 SDK 没有型号依据，明确不支持。
- 冻结目标、纸型、模板版本/指纹、份数和偏移；下载服务器 MinIO 最终文件，只允许授权 HTTPS origin，限制体积并核验 SHA256；签名 URL 不写日志，不附带 API Authorization，不跟随重定向。
- 发送前持久 `MAY_HAVE_SENT/SENDING`，再向服务器登记意图并验证 PRINT 租约；失败发生在可能发送阶段则为 `UNKNOWN`。库存和业务标签不因打印失败回滚。重启先查询远端状态/补报，不重发文档。
- IPP 仅访问显式选择的局域网地址，限制 DNS/重定向、响应体、超时、媒体/格式能力。IPPS 使用系统证书链和目标校验，当前数字 IP 地址路径要求证书具有匹配 IP SAN。
- 设备接受不等于物理出纸。已取消/中止远端作业也不能证明未出纸。未知结果须现场核验后由服务端允许明确补打。
- 目标 Android 9+ 默认禁用明文 HTTP，IPP 实际通过局域网 HTTP 传输。因此 AAR 清单声明 `usesCleartextTraffic=true`，并由 `IppClient` 在每次解析/发送前限制私有 LAN、路径、端口、无账号及无重定向；正式 API 使用 HTTPS；登录页选择的局域网 API 支持私有 IPv4 上的 HTTP。集成包如另设 Network Security Config，需要确保实际 IPP 目标可访问，不能只修改清单而被更高优先级配置覆盖；使用 IPPS 则保留系统证书校验。

## Android 运行限制及验证边界

### 独立 AndroidKeyStore instrumentation

`host-runtime/src/androidTest` 使用 `AndroidJUnitRunner 1.5.2` 编译为独立测试包 `com.deqin.inout.sessiontest`，测试目标也是该包。每项测试开始与清理前，先断言 test/target/application 三个 context 均属于此包、进程 UID 等于该包 UID、数据目录末级为此包名；全部操作仅使用已通过检查的 context，不使用业务包 `com.deqin.inout` 或旧 APP 的 context、存储与密钥。测试只使用临时合成令牌，运行后清理自身证据。

使用前述 JDK/SDK 环境编译测试 APK，再在已确认的专用模拟器上运行；无需重建 release AAR：

```powershell
.\gradlew.bat :host-runtime:assembleDebugAndroidTest --console=plain
adb -s emulator-5588 emu avd name
adb -s emulator-5588 install -r .\host-runtime\build\outputs\apk\androidTest\debug\host-runtime-debug-androidTest.apk
adb -s emulator-5588 shell am instrument -w -e class com.deqin.inout.sessiontest.SessionBridgeInstrumentationTest com.deqin.inout.sessiontest/androidx.test.runner.AndroidJUnitRunner
```

2026年10月23日在专用 `Inout_Studio_API30`（Android 11/API 30、x86）上安装成功，实际执行结果为 `OK (4 tests)`、退出码0、耗时0.504秒。四项覆盖实际 `SessionBridge`/AndroidKeyStore 保存读取清除、私有 XML 无明文、随机 IV、篡改后失败并保留证据、密钥删除后读取失败且不重建。当时 AAR 的 SHA256 为 `89f7d2a316eff27936c0d5bf67056d6f1acb3c3eeb28f818dc8065dfbc4b0784`。完整记录见[独立安全存储测试报告](../implementation/android-keystore-instrumentation-result.json)。这项历史结果不代表后续 AAR、整 APP 运行、物理设备、其他 Android 版本或 TEE/StrongBox 硬件保护已经验收。

0.1.3 配套源码新增采集范围和响应契约回归，57项 JVM 测试、release AAR 构建及 Lint 通过（0错误、2条原有工具提示）。当时三处 AAR 的 SHA256 均为 `5d320b00cc77197927adf904e7f48a82710de3a3a441df22a4bb7bc18816a34b`，见[0.1.3原生验证](../implementation/native-013-verification.json)。0.1.3已完成一次经用户明确授权的云端打包，实际APK通过122项静态核验，新增类与方法具备真实DEX定义，见[0.1.3静态报告](../implementation/apk-static-verification-0.1.3.json)。2026年10月24日已在专用API30模拟器完成升级安装、测试数据重置及登录/设置页面验证，见[运行报告](../implementation/android-release-runtime-0.1.3.json)；未执行本版本原生主机采集、真实安全会话或现场打印验收。旧0.1.2包保持原样。

按实际网络设备工作声明 `connectedDevice` 前台服务并显示持续通知和停止入口，符合 [Android 前台服务类型要求](https://developer.android.com/develop/background-work/services/fgs/service-types)。Android 13 以上需授予通知权限；Android 14 起合并清单包含对应类型权限。服务只在前台人工操作后启动；BOOT_COMPLETED/升级仅登记需恢复标记，不突破后台启动和用户强停限制。每次服务新建 bootId，旧代次不能恢复执行权。

本机测试使用内存、原 APP 已保存 IPP 协议样本和本地回环假 Broker，未连接真实 MQTT、MinIO、打印机或生产数据库。仍需目标平板上的持续运行、SQLite 断电、网络恢复、平台租约接管、实际打印机纸型和现场扫码验收；自动规则和打印配置在这些验收前保持禁用。

Android 兼容目标覆盖 API 26+，优先验收 Android 10、11、12、13、14、15、16 的常见平板/工控机，不按单一平板型号锁定。API 26 使用 `startForegroundService` 后立即建立通知；API 33 前台显式请求通知；API 34 使用已声明的 `connectedDevice` 及相应权限，实际用途为网络设备采集和打印；API 35 不使用受六小时时限的 `dataSync` 冒充常驻。后台启动、强行停止和厂商电池策略限制仍需分别验收。以上为实现与测试矩阵，不表示这些 Android 版本均已完成实机测试。
