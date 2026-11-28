# 原厂 APK 反编译笔记与实车日志诊断手册

> 本文档汇总了对原厂 App（`sundiro_honda.apk` / 亿连 `net.easyconn.carman`）的反编译关键结论、本地工具链路径以及手机端持久化日志的拉取与分析方法，供后续排查花屏、延迟及协议兼容问题时直接参考。

---

## 1. 本地开发环境与样本路径

| 项目 | 路径 / 值 |
| :--- | :--- |
| 原厂 APK | `e:\workspace\carwith\samples\sundiro_honda.apk` |
| 抓包样本（仅含 10930 握手，LinkType 101 RAW IP） | `e:\workspace\carwith\samples\capture.pcap` |
| 已解压 Dex 目录 | `e:\workspace\carwith\extracted\dex\`（核心逻辑在 `classes5.dex`、`classes8.dex`） |
| 反编译工具 (`dexdump`) | `D:\software\sdk\android-sdk\build-tools\34.0.0\dexdump.exe` |
| Gradle 编译用 JDK 17（带 `jlink.exe`） | `D:\software\sdk\jdk-17` |
| ADB 工具 | `D:\software\sdk\android-sdk\platform-tools\adb.exe` |
| 测试机（小米 13） | Serial: `a00a3f49`，Model: `2211133C`（`fuxi`） |

### 常用编译与安装命令（PowerShell）

```powershell
# 单元测试 + 编译 Debug APK
$env:JAVA_HOME = "D:\software\sdk\jdk-17"
.\gradlew.bat testDebugUnitTest assembleDebug

# 安装到测试机
& "D:\software\sdk\android-sdk\platform-tools\adb.exe" -s a00a3f49 install -r "e:\workspace\carwith\app\build\outputs\apk\debug\app-debug.apk"
```

---

## 2. 原厂 APK 关键反编译结论（`net.easyconn.carman`）

### 2.1 `10921` 控制通道：`0x0060` 扩展配置与 `isMovieMode`

- **类与方法**：`classes5.dex` → `MediaProjectServerCtrlExecuteThread.handleConfigCaptureExtend`
- **关键行为**：
  1. 解析车机发来的 `0x0060 (REQ_CONFIG_CAPTURE_EXTEND)` JSON 载荷中的 `supportFunction`（以及可选的 `viewAreaConfig`）。
  2. 判断 `isMovieMode = (supportFunction & 1) == 1`。
  3. 回复 `0x0061` JSON 时**必须回传** `"supportFunction": req.supportFunction`（若请求包含 `viewAreaConfig`，同时回复 `"viewAreaConfig": {"state": 0}`）。若漏回 `supportFunction`，仪表不会进入 MovieMode。

### 2.2 `10920` 视频流通道：双模式线协议与信用窗口

- **类与方法**：
  - `classes5.dex` → `MediaProjectServerDataExecuteThread.replyMediaCodecStreamData`
  - `classes5.dex` → `MediaProjectServerDataExecuteThread.runAsMovieMode` / `lambda$runAsMovieMode$2`
  - `classes5.dex` → `MediaProjectServerDataExecuteThread.runAsNormalMode`
  - `classes8.dex` → `Protocol$ReqBase.getAckFrames()I`
- **关键行为**：
  1. **`getAckFrames()` 解析规则**：读取 `0x0072` 扩展数据 `mExtData[1]`（第 2 个字节，索引 1）作为信用帧数 `ackFrames`。
  2. **MovieMode (`isMovieMode == true`)**：
     - 采用**读/写双线程信用窗口**：读线程收到 `0x0072` 后将 `mAuto_send_frame_cnt.set(ackFrames)` 并唤醒写线程；写线程在信用 > 0 时连续推帧，无需每帧等待 RTT。
     - 帧格式：`[4B LE (size + 8)] + [H.264 Annex-B] + [8B LE SystemClock.elapsedRealtime()]`。
  3. **NormalMode (`isMovieMode == false`)**：
     - 帧格式：**`[4B LE size] + [纯 H.264 Annex-B]`**（**不含 `+8`，无尾部 8 字节时间戳**）。
     - 若无新帧，回复 4 字节 `00 00 00 00`（`Protocol.INT_ZERO`）。
  4. **线程优先级**：`RV-Data` 线程设置 `Thread.MAX_PRIORITY (10)` 且 `Process.setThreadPriority(-2)`。

### 2.3 H.264 编码器与防花屏/低延迟约束

- **类与方法**：
  - `classes5.dex` → `HardCodec.tryInitCodec`
  - `classes8.dex` → `HardCodecUtil.isNeedResetCodec`
  - `classes5.dex` → `MediaProjectServerCtrlExecuteThread.processRequest`
- **关键行为**：
  1. **AVC Level 上限**：检查 SPS 的 `level_idc`，若 `> 31`（高于 Level 3.1），强制重置编码器并指定 `KEY_LEVEL = AVCLevel31 (512)`。因此编码器必须同时设置 `KEY_PROFILE = AVCProfileBaseline` 与 `KEY_LEVEL = AVCLevel31`。
  2. **低延迟与稳定码率参数**：
     - `KEY_REPEAT_PREVIOUS_FRAME_AFTER = 100_000L`（100ms 静止补帧）
     - `KEY_BITRATE_MODE = BITRATE_MODE_CBR`（恒定码率防码率突刺）
     - `KEY_PRIORITY = 0`（实时编码最高优先级）
     - `KEY_LOW_LATENCY = 1`（Android 11+）
     - 高通平台扩展：`vendor.qti-ext-enc-low-latency.enable = 1`
  3. **首帧 IDR 对齐**：收到 `0x0070 (REQ_RV_DATA_START)` 时立即同步请求 IDR（配合重绘一帧触发编码），避免仪表等待 2~3 秒才等到下一个自然关键帧。
  4. **丢帧防花屏原则**：H.264 队列溢出时**绝不能只丢队头旧帧然后继续发送后续 P 帧**（会破坏参考链导致 2~3 秒花屏）；必须清空队列、丢弃后续 P 帧并立刻调用 `PARAMETER_KEY_REQUEST_SYNC_FRAME` 请求新 IDR，直到新 IDR 到达才恢复推流。

---

## 3. 手机端持久化日志与诊断方法

### 3.1 日志存储机制（`PersistentLogger.kt`）

- **手机本地路径**：
  `/Android/data/com.ns125la.carwith/files/logs/carwith-YYYY-MM-DD.log`
- **持久化特性**：
  - 实时异步写入并 `flush`，**App 重启、被杀或手机重启均不会丢失**。
  - 服务启动时自动回载当天最后 500 行到「设置 → 运行日志」窗口，便于手机端直接查看或复制。
  - 单文件超过 `5 MB` 自动轮转为 `.1.log`，最多保留最近 `10` 个日志文件。

### 3.2 通过 ADB 拉取日志到电脑

```powershell
$adb = "D:\software\sdk\android-sdk\platform-tools\adb.exe"

# 查看手机上有哪些日志文件
& $adb -s a00a3f49 shell ls -lh /sdcard/Android/data/com.ns125la.carwith/files/logs/

# 拉取全部日志到当前目录的 pulled_logs/
& $adb -s a00a3f49 pull /sdcard/Android/data/com.ns125la.carwith/files/logs/ e:\workspace\carwith\pulled_logs\
```

### 3.3 路测日志关键字段排查清单

| 日志关键字 | 含义与诊断要点 |
| :--- | :--- |
| `RV ConfigCapture: ... rawWantFps=... br=... extProto=...` | 车机 `0x0010` 协商的分辨率、帧率、码率及是否支持扩展协议。 |
| `RV ConfigExtend: supportFunction=... movieMode=...` | 确认车机是否触发 `0x0060` 以及是否成功协商进入 `movieMode=true`。 |
| `RV Data connected: ... (movieMode=...)` | 确认 `10920` 视频通道实际运行在 MovieMode 还是 NormalMode。 |
| `帧队列溢出丢帧 (累计=N)，已触发 IDR 关键帧恢复防花屏` | 若实车仍有频繁溢出，说明 Wi-Fi 链路抖动或码率偏高，可据此进一步下调 `bitRate` 或排查车机 Wi-Fi 干扰。 |
| `RV Data closed: ...` | 检查是否出现 `SocketTimeoutException`（9 秒超时断流）或车机主动断链。 |

---

## 4. NS125LA 实车联调与能力摸底结论（2026-11-28 实测）

通过手机本地持久化日志与「探测仪表能力」功能，已对实车 NS125LA 仪表完成完整参数采集与指令探测。

### 4.1 仪表硬件与协议身份（`10922` 端口 `0x00010010` 实测）

| 字段 | 实测值 | 含义 |
| :--- | :--- | :--- |
| `sdkVersion` / `pxcVersion` | `1.0.13.3` / `1.0.2` | 车机端亿连 SDK 与 PXC 协议版本 |
| `uuid` / `channel` | `C34M` / `37511` | 新大洲本田 NS125LA 车机标识与渠道号 |
| `productType` / `screenType` | `3` / `1` | 摩托车仪表形态 |
| `version_name` | `V0.0.1` | 仪表亿连模块版本号 |
| `supportScreenMirroring` | `true` | 支持无线投屏 |
| `supportThirdPartyApp` / `supportLandscapeAdaptive` | `true` / `true` | 支持第三方应用与横屏自适应 |
| `supportScreenTouch` | `false` | 仪表屏幕无触控 |
| `supportBTCall` / `supportMic` | `false` / `false` | 仪表无蓝牙通话与麦克风 |
| `supportHID` | `true` | 支持车把按键（HID）输入 |
| `supportOTAUpdate` | `true` | 支持 OTA 固件升级通道 |
| `supportSyncCorrectTime` | `true` | 支持手机向仪表校准时间 |
| `socketTimeoutPeriodWifi` | `9` | Wi-Fi 数据通道超时时间 9 秒 |
| `supportFunction` | `128` (`0x80`) | 功能位掩码 |

### 4.2 视频流通道实测参数（`10921` 端口 `0x0010`）

- 实测报文解析：`800x480`，`rawWantFps = 0`，`bitRate = 4,194,304 bps`（4 Mbps），`extProto = 0`。
- **关键结论**：NS125LA 仪表**不触发 `0x0060` 扩展协议**，固定运行在 **NormalMode（`movieMode = false`）**，通过 `0x0072` 逐帧拉流，期望每帧为 **`[4B LE size] + [纯 H.264 Annex-B]`**（无 `+8`、无尾部 8 字节时间戳）。

### 4.3 仪表不支持的功能（主动探测实测）

向 `10922` 发送以下只读探测指令后，仪表均返回 `0x80000010 (ECP_UNSUPPORT)`：
- `0x00020530` (`ECP_P2C_QUERY_THEME_INFO`) — **不支持**原厂协议换主题
- `0x00020510` (`ECP_P2C_QUERY_WALLPAPER_INFO`) — **不支持**原厂协议换壁纸
- `0x00020570` (`ECP_P2C_QUERY_AI_PET_INFO`) — **不支持** AI 宠物

> **协议避坑**：`0x80xxxxxx`（如 `0x80000010 ECP_UNSUPPORT`）和 `0x60xxxxxx` 以及所有奇数响应包（`cmdType & 1 == 1`）**绝不能自动回 ACK（`cmdType + 1`）**，否则车机收到无效 ACK 后会再次回 `0x80000010`，形成死循环 ping-pong 刷屏。`CarbitServer.needReceiveReply` 已彻底过滤。

### 4.4 仪表主动请求且原生支持的 4 大可扩展能力（实车已捕获）

连车后仪表主动向手机发送了以下 `C2P` 指令，说明 NS125LA 固件原生实现了对应 UI 与功能，后续可直接按需接入：

| 指令 ID | 原厂类名 | 实测载荷 | 可实现的新玩法 |
| :--- | :--- | :--- | :--- |
| `0x00010040` | `ECP_C2P_ENABLE_DOWNLOAD_PHONE_HUD` | `{"supportFunction":1,"maxNaviIcon":80}` | **原生简易导航 HUD**：直接向仪表原生界面推送转向箭头（最多 80 种图标）、距离、路名、电子眼，无需全屏视频流。 |
| `0x00010450` | `ECP_C2P_QUERY_TIME` | `len=0` | **自动精准校时**：每次连车自动把手机当前时间同步给仪表时钟。 |
| `0x00010630` | `ECP_C2P_QUERY_WEATHER` | `len=0` | **仪表原生天气显示**：向仪表推送当前定位城市天气与温度。 |
| `0x00010740` | `ECP_C2P_REQUEST_PHONE_SYSTEM_MESSAGE_NOTIFICATION` | `{"enabled":1}` | 实测 `0x00020420` 虽返回 `0x00020421` ACK，但投屏期间仪表不渲染原生弹窗；改为在 OpenGL 投屏流顶部直接叠加悬浮横幅（方案 A），仪表和预览屏 100% 可见。 |
| `0x000103E0` | `ECP_C2P_CHECK_SN` | `{"sn":"..."}` | **10 秒首帧卡顿元凶**：仪表发 `0x000103E0` 后会阻塞等待手机通过 `0x000201C0 (ECP_P2C_CHECK_SN_RESULT)` 回复 `{"isOk":true,"errCode":0,"errMsg":"","id":"<sn>","client_set":""}`，否则硬等 ~10.3 秒超时才发 `RV DataStart (0x0070)`。立即回 `0x000201C0` 后可秒出画面。 |
