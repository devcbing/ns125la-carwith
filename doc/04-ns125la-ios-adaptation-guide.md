# 2025 款新大洲本田 NS125LA 仪表投屏协议实测总结（供 CarWithIn iOS 适配参考）

> 本文档基于 **2025 款新大洲本田 NS125LA（ABS 版 5 寸 TFT 仪表）** 官方 APK 逆向、抓包分析，以及 **Android 独立客户端实车联调成功出图** 的完整实测结果整理，可直接用于 iOS 端（CarWithIn）快速适配。

---

## 一、车机基础信息与连接方式

1. **底层协议栈**：**亿连（EasyConnection / CarbitLink）PXC + RV 协议**
   - 实车握手信息：`sdkVersion = "1.0.13.3"`，`pxcVersion = "1.0.2"`，`transportType = 2`。
   - 仪表默认协商分辨率：**`800 x 480 @ 30fps`**，码率 `4194304` bps（约 4 Mbps）。
2. **无线链路（无需蓝牙）**：
   - 车机自身作为 Wi-Fi Direct Group Owner（SoftAP），车机二维码包含完整直连参数：
     ```text
     http://www.carbit.com.cn/downsdk/738/739/_sdk?modelid=37511&sn=GP8z&action=9&ssid=DIRECT-LA-016700&pwd=12345678&auth=WPA-PSK&name=LA-016700
     ```
   - 热点 SSID：`DIRECT-LA-xxxxxx`（如 `DIRECT-LA-016700`），密码：`12345678`（WPA2-PSK）。
   - 车机网关固定 IP：**`192.168.13.1`**。
   - mDNS 服务名：`_EasyConn._tcp.local.`（端口 `10930`）。
   - **iOS 适配建议**：使用 `NEHotspotConfigurationManager` 直连车机热点，或引导用户在系统 Wi-Fi 连接 `DIRECT-LA-xxxxxx`。由于车机热点无公网，注意 iOS 需避免把蜂窝 4G/5G 路由全切走，或按需绑定 Socket 到 Wi-Fi 接口。

---

## 二、完整建连与推流时序（已实车验证出图）

整个过程分为 **1 个主动出站握手（10930）** + **3 个手机本地监听端口（10922 / 10921 / 10920）**：

```text
手机 (192.168.13.x)                           车机仪表 (192.168.13.1)
  |                                              |
  |--- 1. 连接热点 DIRECT-LA-xxxxxx ------------->|
  |--- 2. TCP Connect 192.168.13.1:10930 ------->|
  |--- 0x70000010 {"phoneType":"Android",...} -->|
  |<-- 0x70000011 {"status": true} --------------|
  |                                              |
  |<== 3. 车机回连 10922 (PXC C2P: 0x00010000) ==|
  |--- 0x00010001 (空包) ----------------------->|
  |<-- 0x00010010 ECP_C2P_CLIENT_INFO (JSON) ----|
  |--- 0x00010011 (手机 JSON + RSA HUID 签名) --->|
  |                                              |
  |<== 4. 车机回连 10922 (PXC P2C: 0x00020000) ==|
  |--- 0x00020001 (空包) ----------------------->|
  |<-- 0x00010040 / 0x000103E0 / 0x70000000 -----|
  |--- 对应回复 cmdType + 1 --------------------->|
  |                                              |
  |<== 5. 车机回连 10921 (RV Ctrl) ==============|
  |<-- 0x0010 REQ_RV_CONFIG_CAPTURE (32B+) ------|
  |--- 0x0011 RLY_RV_CONFIG_CAPTURE (8B/9B) ---->|
  |<-- 0x0070 REQ_RV_DATA_START -----------------|
  |--- 0x0071 RLY_RV_DATA_START ---------------->|
  |                                              |
  |<== 6. 车机回连 10920 (RV Data) ==============|
  |<-- 0x0072 REQ_RV_DATA_NEXT ------------------|
  |--- [4B len+8][H.264 Annex-B][8B timestamp] ->| (循环拉流)
```

---

## 三、二进制协议细节（全小端序 Little-Endian）

### 1. `10930` 与 `10922` 通道：`CmdBaseHead`（16 字节帧头）

| 偏移 | 长度 | 类型 | 说明 |
| :--- | :--- | :--- | :--- |
| `0x00` | 4 | `uint32 LE` | `cmdType` |
| `0x04` | 4 | `uint32 LE` | `length`（总包长 = `16 + payload.size`） |
| `0x08` | 4 | `uint32 LE` | `magic`（**固定公式：`length XOR cmdType`**） |
| `0x0C` | 4 | `uint32 LE` | `reserved`（固定 `0`） |
| `0x10` | `length - 16` | `bytes` | UTF-8 JSON 或二进制载荷 |

#### 关键交互包体：
1. **`10930` 预握手**：
   - 请求 `0x70000010`：`{"phoneType":"Android","packageName":"com.sundirohonda.app"}`
   - 响应 `0x70000011`：`{"status": true}`
2. **`10922` 通道握手**：
   - 车机建立两条 `10922` 连接，首包分别发送 `0x00010000` 和 `0x00020000`（载荷为空），手机需分别回复 `0x00010001` 和 `0x00020001`。
3. **`0x00010010` (`ECP_C2P_CLIENT_INFO`) 与 RSA HUID 校验（最关键）**：
   - 车机发来 JSON（实测原文）：
     ```json
     {"sdkVersion":"1.0.13.3","pxcVersion":"1.0.2","uuid":"keMC","supportMic":false,"HUID":"DC0D30363C41","HUName":"","transportType":2,"dpi":...}
     ```
   - 手机必须回复 `0x00010011` 且携带 JSON（**若回复空包，车机立即断开重连**）：
     - 本地生成一对 **1024-bit RSA** 密钥对：
       - `pubkey`：X.509 公钥 DER 字节的 Base64（无换行）
       - `encryptedHUID`：用对应私钥对车机传来的 `HUID`（如 `"DC0D30363C41"`）做 **`RSA/ECB/PKCS1Padding`** 加密后的 Base64（无换行）
     - 完整回复 JSON 示例：
       ```json
       {
         "pxcVersion": "1.0.2",
         "phoneUUID": "ns125la-carwith-001",
         "phoneBrand": "Apple",
         "phoneModel": "iPhone",
         "phoneOsVersion": "17.0",
         "phoneOs": "Android",
         "package": "com.sundirohonda.app",
         "versionCode": 100,
         "token": 0,
         "pubkey": "<Base64 X.509 PublicKey>",
         "encryptedHUID": "<Base64 RSA/ECB/PKCS1Padding(HUID)>",
         "bluetoothName": "",
         "supportH264IFrame": true,
         "supportFunction": 0,
         "supportFunctionEx": 0,
         "appVersionFingerPrint": "1.0.0"
       }
       ```
4. **其他 `10922` 指令**：
   - `0x00010040` (`{"supportFunction":1,"maxNaviIcon":80}`) → 回复 `0x00010041`（空包）
   - `0x000103E0` (`{"sn":"..."}`) → 回复 `0x000103E1`（空包）
   - `0x70000000`（心跳）→ 回复 `0x70000001`（空包）
   - 通用规则：除 `0x00040010`、`0x00030020`、`0x00030030`、`0x00030040`、`0x000102B0` 及高字节 `0x60xxxxxx` 不回包外，其余均回复 `cmdType + 1`。

---

### 2. `10921`（RV 控制）与 `10920`（RV 视频流）：`ReqBase`（8 字节帧头）

| 偏移 | 长度 | 类型 | 说明 |
| :--- | :--- | :--- | :--- |
| `0x00` | 2 | `uint16 LE` | `cmdType` |
| `0x02` | 2 | `uint16 LE` | `cmdLength`（后续载荷字节数，不含本 8 字节头） |
| `0x04` | 4 | `uint32 LE` | `cmdToken`（回包时原样带回） |

#### `10921` 控制流程：
1. **收到 `0x0010` (`REQ_RV_CONFIG_CAPTURE`)**：
   - 载荷前 32 字节（LE）：
     - `+0x00` (`int16`): `realDeviceWidth`（实测 `800`）
     - `+0x02` (`int16`): `realDeviceHeight`（实测 `480`）
     - `+0x04` (`int32`): `wantFps`（实测 `30`）
     - `+0x08` (`int32`): `wantEncoder`（`3` = H.264 硬编码）
     - `+0x0C` (`int32`): `supportCodec`
     - `+0x10` (`uint16`): `minQuality`，`+0x12` (`uint16`): `maxQuality`
     - `+0x14` (`int32`): `bitRate`（实测 `4194304`）
     - `+0x18..+0x1D`: `capScreenMode`, `touchMode`, `orientation`, `displayId`, `videoType`, `supportExtendProtocol`
   - 回复 **`0x0011`**（8 或 9 字节 LE 载荷）：
     - `+0x00` (`int32`): `3`（H.264 硬编码）
     - `+0x04` (`int16`): `800`
     - `+0x06` (`int16`): `480`
     - `+0x08` (`byte`, 仅当请求中的 `supportExtendProtocol != 0` 时附加): `supportExtendProtocol`
2. **收到 `0x0060`（扩展配置，如有）**：回复 `0x0061` + `{"state":0}`。
3. **收到 `0x0070` (`REQ_RV_DATA_START`)**：回复 `0x0071`（空载荷），随后准备推流。

#### `10920` 视频流拉取格式：
- 车机循环发送 `0x0072` (`REQ_RV_DATA_NEXT`) 请求下一帧：
  - **有可用帧**：
    1. `4 字节 uint32 LE`：`h264Data.size + 8`
    2. `h264Data`：**H.264 Annex-B 裸流**（`00 00 00 01` 起始码；首个 IDR 关键帧及后续每个 IDR 帧前建议拼接 SPS/PPS）
    3. `8 字节 uint64 LE`：时间戳（毫秒）
  - **暂无新帧**：发送 `4 字节` `00 00 00 00`（`INT_ZERO`）。

---

## 四、给 CarWithIn（iOS 端）的特别提示

1. **H.264 编码格式（VideoToolbox）**：
   - iOS `VTCompressionSession` 默认输出 **AVCC 格式**（4 字节长度前缀），务必转换为 **Annex-B 格式**（`00 00 00 01` 起始码），并在每个关键帧（IDR）前拼接 `SPS + PPS`，否则车机解码器无法出图或花屏。
   - 建议配置 `kVTProfileLevel_H264_Baseline_AutoLevel`、`kVTCompressionPropertyKey_AllowFrameReordering = false`（关闭 B 帧）、`kVTCompressionPropertyKey_RealTime = true`、GOP = `30` 帧（1 秒一个关键帧）。
2. **关于包名与系统字段**：
   - 车机主要校验 `10930` 的 `"packageName": "com.sundirohonda.app"` 以及 `10922` 的 `"package": "com.sundirohonda.app"` + `pubkey` / `encryptedHUID` RSA 签名；在 `0x00010011` 中实测可直接沿用 `"phoneOs": "Android"`（如改为 `"iOS"` 也可实测验证，保留 `"com.sundirohonda.app"` 最稳妥）。
3. **息屏/后台方案差异**：
   - Android 端通过 `VirtualDisplay + Shizuku` 可实现息屏离屏投高德；iOS 端受沙盒限制，可通过 `ReplayKit` 录屏扩展采集系统画面，或在 CarWithIn App 内集成高德 iOS SDK / CarPlay 式自绘导航界面直接输出像素帧给 `VTCompressionSession`（App 内渲染支持配合后台定位权限保活）。
