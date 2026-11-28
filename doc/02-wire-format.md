# 亿连 PXC / RV 二进制封包格式详解

> 所有多字节整数字段均采用 **小端序（Little-Endian）**。

---

## 1. 10930 / 10922 通道：`CmdBaseHead`（16 字节帧头）

对应类：`net.easyconn.carman.sdk_communication.CmdBaseHead`

| 偏移 | 长度 | 类型 | 字段 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `0x00` | 4 | `uint32 LE` | `cmdType` | 指令 ID |
| `0x04` | 4 | `uint32 LE` | `length` | **总包长**（`16 + payload.size`） |
| `0x08` | 4 | `uint32 LE` | `magic` | **校验魔数：`length XOR cmdType`** |
| `0x0C` | 4 | `uint32 LE` | `reserved` | 保留字段，固定 `0x00000000` |
| `0x10` | `length - 16` | `bytes` | `payload` | UTF-8 JSON 或二进制载荷 |

### 实测抓包校验（`capture.pcap`）
- **请求**（76 字节）：
  - Hex: `10 00 00 70  4C 00 00 00  5C 00 00 70  00 00 00 00`
  - `cmdType = 0x70000010`，`length = 0x0000004C (76)`，`magic = 0x70000010 ^ 0x4C = 0x7000005C`
  - Payload: `{"phoneType":"Android","packageName":"com.sundirohonda.app"}`
- **响应**（35 字节）：
  - Hex: `11 00 00 70  23 00 00 00  32 00 00 70  00 00 00 00`
  - `cmdType = 0x70000011`，`length = 0x00000023 (35)`，`magic = 0x70000011 ^ 0x23 = 0x70000032`
  - Payload: `{\n\t"status":\ttrue\n}`

### 10922 常用指令 ID
- `0x70000000`: `ECP_RECEIVE_HEART_BEAT`（心跳）
- `0x00030020`: `ECP_R2A_MIRROR_START`（启动镜像，16 字节载荷）
- `0x00030030`: `ECP_R2A_MIRROR_STOP`（停止镜像）
- `0x00030040`: `ECP_R2A_SCREEN_TOUCH`（屏幕触摸回传，10 字节载荷）
- `0x60030050`: `ECP_R2A_RVINFO`（RV 信息，8 字节载荷）

---

## 2. 10921 / 10920 通道：`Protocol$ReqBase`（8 字节帧头）

对应类：`net.easyconn.carman.utils.Protocol$ReqBase`

| 偏移 | 长度 | 类型 | 字段 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `0x00` | 2 | `uint16 LE` | `cmdType` | 指令 ID |
| `0x02` | 2 | `uint16 LE` | `cmdLength` | 载荷长度（不含 8 字节头，或按指令定长） |
| `0x04` | 4 | `uint32 LE` | `cmdToken` | Token / DisplayId |

### 10921 控制指令
- `0x0010` (`REQ_RV_CONFIG_CAPTURE`) → 回复 `0x0011` (`RLY_RV_CONFIG_CAPTURE`)
- `0x0060` (`REQ_CONFIGCAPTUREREXTEND`) → 回复 `0x0061`
- `0x0070` (`REQ_RV_DATA_START`) → 回复 `0x0071`
- `0x0110` (`REQ_EXECUTE_SHELL`) → 回复 `0x0111`
- 错误回复：`0x7F01`（初始化失败/非法配置）、`0x7F02`（不支持）、`0x7F03`（鉴权失败）

---

## 3. `ReqConfigCapture` 与 `RlyConfigCapture`

### `ReqConfigCapture`（32 字节 + 可选 `encryptedHUID`）
| 偏移 | 长度 | 类型 | 字段 |
| :--- | :--- | :--- | :--- |
| `0x00` | 2 | `int16 LE` | `realDeviceWidth` |
| `0x02` | 2 | `int16 LE` | `realDeviceHeight` |
| `0x04` | 4 | `int32 LE` | `wantFps` |
| `0x08` | 4 | `int32 LE` | `wantEncoder`（`1`=JPEG, `2`=FFmpeg, `3`=MediaCodec H.264） |
| `0x0C` | 4 | `int32 LE` | `supportCodec` |
| `0x10` | 2 | `uint16 LE` | `minQuality` |
| `0x12` | 2 | `uint16 LE` | `maxQuality` |
| `0x14` | 4 | `int32 LE` | `bitRate` |
| `0x18` | 1 | `byte` | `capScreenMode` |
| `0x19` | 1 | `byte` | `touchMode` |
| `0x1A` | 1 | `byte` | `orientation` |
| `0x1B` | 1 | `byte` | `displayId` |
| `0x1C` | 1 | `byte` | `videoType` |
| `0x1D` | 1 | `byte` | `supportExtendProtocol` |
| `0x1E` | 2 | `bytes` | `reserved` |
| `0x20` | 变长 | `UTF-8` | `encryptedHUID`（可选） |

### `RlyConfigCapture`（8 或 9 字节）
| 偏移 | 长度 | 类型 | 字段 |
| :--- | :--- | :--- | :--- |
| `0x00` | 4 | `int32 LE` | `mEncoder`（`3` = MediaCodec H.264） |
| `0x04` | 2 | `int16 LE` | `captureWidth` |
| `0x06` | 2 | `int16 LE` | `captureHeight` |
| `0x08` | 1 | `byte` | `supportExtendProtocol`（仅当其非 0 时附加） |

---

## 4. 10920 视频流帧格式（`replyMediaCodecStreamData`）

通过 `10921` 端口的 `0x0060 (REQ_CONFIG_CAPTURE_EXTEND)` 协商 `supportFunction`，令 `isMovieMode = (supportFunction & 1) == 1`：

- **MovieMode（`isMovieMode == true`，信用窗口双线程推流）**：
  - 仪表发送 `0x0072` (`REQ_RV_DATA_NEXT`)，扩展载荷 `extData[1]` 为 `ackFrames`（信用帧数）。
  - 手机侧连续推送最多 `ackFrames` 帧，每帧格式为：
    1. `4 字节 uint32 LE`：`frameData.size + 8`
    2. `frameData.size 字节`：H.264 Annex-B 数据（首个 IDR 关键帧前拼接 SPS/PPS）
    3. `8 字节 uint64 LE`：`SystemClock.elapsedRealtime()`（开机单调毫秒时间戳）
- **NormalMode（`isMovieMode == false`，单帧拉流/纯帧格式）**：
  - 仪表发送 `0x0072` 请求下一帧：
    - **有可用 H.264 帧**：
      1. `4 字节 uint32 LE`：`frameData.size`（**不含 `+8`**）
      2. `frameData.size 字节`：纯 H.264 Annex-B 数据（**无尾部 8 字节时间戳**）
    - **暂无新帧**：
      - 发送 `4 字节`：`00 00 00 00`（`Protocol.INT_ZERO`）
