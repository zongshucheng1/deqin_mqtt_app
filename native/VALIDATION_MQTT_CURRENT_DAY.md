# MQTT 当天留存实现验证记录

验证日期：2026-11-24。正式源码目录：`D:/Project/app/deqin_mqtt_app/native`。

## 来源与交付

源码恢复自历史提交 `4fabf8f0`；历史随附 AAR 与实施前最新 APP AAR 的 SHA256 一致：`E1B4AC2F8CCD986C520B6D9972DFAFA57C9B72D3FF70291462C45EE7D5187A39`。当前 APP 插件的 package、配置及 UTS 包装层变动已保留并同步到 native 插件副本。

最终 AAR SHA256：`65870AF9CC68ED06F549872EFBD9012B17494937A7C5FA17153EF33127FF6AD7`。

下列三个文件哈希一致，正式源码目录重新构建也生成相同字节：

- `native/host-runtime/build/outputs/aar/host-runtime-release.aar`
- `native/uni_modules/deqin-host/utssdk/app-android/libs/deqin-host-runtime.aar`
- `src/uni_modules/deqin-host/utssdk/app-android/libs/deqin-host-runtime.aar`

恢复目录与已验证工作源码的 113 个代码/资源文件逐文件哈希核对一致（不含构建缓存、local.properties 和本记录）。未发布或生成正式 APP APK。

## 构建与测试

在正式 `native` 目录执行下列命令成功：

```powershell
$env:JAVA_HOME='D:/Development/Java/jdk-21.0.12'
$env:ANDROID_HOME='C:/Users/deqin/AppData/Local/Android/Sdk'
./gradlew.bat :host-runtime:testDebugUnitTest :host-runtime:assembleRelease --offline --console=plain
```

JVM 共 167 项，失败 0、错误 0。报告位于 `host-runtime/build/reports/tests/testDebugUnitTest/index.html`，XML 位于 `host-runtime/build/test-results/testDebugUnitTest/`。

使用同一最终源码生成自目标 Android 测试包，在专用 `MQTT_Daily_API30` 模拟器执行 `com.deqin.inout.sessiontest.EvidenceScopeInstrumentationTest`，结果 `OK (11 tests)`。测试仅使用该测试包 UID 的合成数据；专用模拟器在完成后已关闭。

关键回归覆盖：

- HTTP 丢失响应后沿用原请求键及持久投递序号，按流串行发送。
- 接收时事务保存 boot、lease、fence、规则版本；旧任期和旧规则仅回查结果、退役，禁止套新身份重放。
- 旧低/高待投递项退役不能覆盖新租约已经形成的低基线。
- MQTT DUP 低位不重新布防；存储失败不发送 QoS1 PUBACK，持久会话不清空。
- HTTP 回查跨零点后不提交昨日载荷。
- SQLite 当前与以前配置的 scope 库、已识别旧库清理；打印和命令证据保留。
- 日界补扫不覆盖今日新基线；数据库字节中已删除原文不可检索。
- 开发旧库升级后重建信号状态及新 boot 投递序号。

## 保留与恢复边界

本地待投递原文按 `receivedAtMs` 的北京时间自然日保存；成功获得 `SNAPSHOT_ONLY`、`APPLIED`、`REVIEW_REQUIRED` 后删除。启动及运行中每 10 秒清理此前原文并执行 WAL checkpoint。设备关闭或服务停止期间，清理在下次启动补扫。库存业务 `occurredAt` 维持既有规则。

仅成功落盘的请求支持原键/原序号 HTTP 重试。SQLite 首写失败后的 DUP 一律形成基线缺口，不保证原业务动作自动补交，需要核对缺口并等待可信新基线。测试未接入现场 MQTT、生产后端或打印设备，正式 APK 仍需后续重新打包。
