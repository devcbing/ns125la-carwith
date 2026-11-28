# NS125LA 车机 BLE 感知、预连与原生 Wi-Fi Direct 架构设计

> 本文档整理了基于新大洲本田原厂 App（`com.sundirohonda.app`，内嵌亿连 Carman SDK）反汇编与实车抓包得出的 BLE / Wi-Fi Direct 协议细节，以及 `NS125LA CarWith` 的工程落地架构，方便后续查阅与迭代。

---

## 1. 为什么原厂 App 连车更快？

实车日志 + 原厂 APK 反汇编定位出 3 个核心差距：

| 阶段 | 之前我们的实现 | 原厂 App (`com.sundirohonda.app`) | 耗时差距 |
| :--- | :--- | :--- | :--- |
| **1. `CHECK_SN` 握手** | 仅回 `0x000103E1` 基础 ACK，未回 `0x000201C0` 结果包，车机死等 10.3s 超时才发 `DataStart` | 收到 `0x000103E0` 后毫秒级发送 `0x000201C0` (`{"isOk":true,...}`) | **~10.3 秒**（已修复） |
| **2. Wi-Fi 建链方式** | 仅用 `WifiNetworkSpecifier` 连车机 SoftAP，Android 10+ 往往需弹系统确认框并走完整 STA 关联 | 优先用原生 **`WifiP2pManager.connect()`**（Wi-Fi Direct PBC），走 `p2p` 虚拟网卡静默直连，不切主 Wi-Fi | **2–6 秒 + 免弹窗** |
| **3. 预连时机** | 点击「开始投屏」后才开始扫描热点、建链、握手 | 后台常驻监听 + BLE 感知车机上电后提前完成链路和 `10930/10922` 握手，点投屏即刻推流 | **进入投屏 1 秒内出图** |

---

## 2. 原厂 BLE 与 Wi-Fi Direct 逆向结果

### 2.1 亿连仪表 BLE 通道（`net.easyconn.carman.bluetooth.ble.hud.HudConstants`）

- **主服务 UUID（`HUD_UUID_SERVICE`）**：
  - 主：`0000b360-d6d8-c7ec-bdf0-eab1bfc6bcbc`
  - 兼容备选：`0000fff0-0000-1000-8000-00805f9b34fb`、`00006967-0000-1000-8000-00805f9b34fb`
- **特征值 UUID**：
  - V1 写/通知：`0000b362-d6d8-c7ec-bdf0-eab1bfc6bcbc`
  - V2 写：`0000b363-d6d8-c7ec-bdf0-eab1bfc6bcbc`
  - V2 通知：`0000b364-d6d8-c7ec-bdf0-eab1bfc6bcbc`
- **设备信息服务**：`0000180a-...`（软件版本特征 `00002a28-...`）
- **其他非仪表 BLE（仅作区分，不混淆）**：
  - 无线方控 WRC：`WrcConstants`（`474d/474e/4b59/ffe0/ffe1/fff0/fff1`）
  - 胎压监测 TPMS：`TPMSConstants`（`ffe0/ffe4/ffe5/ffe9`）

### 2.2 BLE 广播识别规则（`BleConnectHelper.parseBleDevice`）

1. 检查广播中的 **Manufacturer Data**：
   - 若前 2 字节匹配亿连厂商魔数，后续 ASCII 字节以 `Carbit-` 开头 → 识别为亿连车机设备；
   - 若为 6 字节，解析为车机 MAC 地址（`XX:XX:XX:XX:XX:XX`）。
2. 检查广播 **Service UUID** 是否包含 `0000b360-...`（主 HUD 服务）。
3. 检查广播 **设备名称** 是否包含 `Carbit`、`DIRECT-LA`、`NS125`、`LA-`、`C34M`、`HONDA` 等车机特征。

### 2.3 BLE → P2P 联动（`BleNetHelper.handlerReceiveCarECInfo`）

原厂在 BLE 连上后调用 `BleProtocolManager.sendBuildNetRequest()`，车机返回 `BuildNetStatusInfo$CarNetDeviceInfo`：
- 当 `mode == 8`（**Wi-Fi Direct P2P 模式**，即 NS125LA）时：
  - 保存车机 P2P MAC（`WifiDirectService.saveMacAddress(mac)`）
  - 启动 `WifiDirectScanner.startScanner(false)`
  - 通过 `WifiDirectService.connect()` 调用 `WifiP2pManager.connect()`（`WpsInfo.PBC`，`groupOwnerIntent = -1/0`）建立 P2P 连接。

### 2.4 端口冲突根因（实车复现）

`com.sundirohonda.app` 在手机后台常驻监听 **`*:10920`、`*:10921`、`*:10922`**。  
若用户此前打开过原厂 App 且未强行停止，我们的 `CarbitServer.start()` 绑定这三个固定端口时会抛出 `java.net.BindException: EADDRINUSE`。

---

## 3. NS125LA CarWith 落地架构

### 3.1 整体连接状态机

```text
App 打开 / 进入前台（且开启「自动预连」）
  │
  ├── [BLE 感知层] DashboardBleManager（低功耗扫描）
  │     ├── 发现车机 BLE（0000b360 / Carbit- / LA-）
  │     ├── 记录广播详情（名称 / MAC / RSSI / Service UUIDs / ManufacturerData）到持久化日志
  │     └── 触发后台静默预连（preConnect）
  │
  ├── [Wi-Fi 建链层] P2pConnectionManager（双引擎：P2P 优先 + SoftAP 兜底）
  │     ├── 阶段 1：检查是否已存在 p2p 网卡 IP（192.168.13.x）→ 秒过
  │     ├── 阶段 2（优先）：原生 WifiP2pManager 扫描并 PBC 连接 DIRECT-LA-*
  │     │     └── 静默走 p2p-wlan0-0，不切主 Wi-Fi、不弹系统确认框
  │     └── 阶段 3（兜底，P2P 超时或失败时自动切换）：
  │           └── WifiNetworkSpecifier 直连用户配置的 SSID + 密码
  │
  └── [协议预连层] CarbitServer（防 EADDRINUSE）
        ├── 监听 10922 / 10921 / 10920（reuseAddress = true）
        │     └── 若抛出 BindException → 不崩溃，触发端口占用回调并引导一键强停原厂 App
        ├── 10930 预握手（3 次自动重试）
        ├── 10922 PXC 握手 + 收到 0x000103E0 秒回 0x000201C0（消除 10.3s 延迟）
        └── 预连模式保持用户竖屏选路线，点「开始投屏」瞬间切横屏推流（1 秒内出图）
```

### 3.2 模块职责划分

| 文件 | 职责 |
| :--- | :--- |
| `network/DashboardBleManager.kt` | 新增。低功耗 BLE 扫描器，匹配亿连 `0000b360` 服务 / `Carbit-` / `DIRECT-LA` / `LA-` 设备，上报附近车机信号并触发自动预连；同时将扫描到的车机广播特征与 GATT 服务写入持久化日志便于后续扩展 BLE 指令。 |
| `network/P2pConnectionManager.kt` | 升级为双引擎：新增原生 `WifiP2pManager` 扫描 + `WpsInfo.PBC` 静默直连 `DIRECT-LA-*`（`connectViaWifiP2p`），超时/失败自动无缝回退到 `WifiNetworkSpecifier`（`connectToDirectAp`）。 |
| `protocol/CarbitServer.kt` | 所有 `ServerSocket` 改为 `ServerSocket().apply { reuseAddress = true; bind(...) }`；捕获 `BindException` 并返回明确错误类型，绝不导致 App 闪退。 |
| `service/CastingForegroundService.kt` | 新增 `startBleAutoPreConnect()` / `stopBleAutoPreConnect()` 与 `preConnectDashboard()`；预连时不强制打断用户当前竖屏选路，连上后进入 `READY` 状态；点击「开始投屏」若已 `READY` 则直接切横屏推流，实现秒出画面。 |
| `config/AppPrefs.kt` & `ui/SettingsActivity.kt` & `ui/MainActivity.kt` | 新增「BLE 感知自动预连」与「优先原生 P2P 静默直连」开关；`MainActivity` 收到 `BindException` 端口冲突时弹出友好提示框并提供「去强停原厂 App」一键跳转按钮（`ACTION_APPLICATION_DETAILS_SETTINGS` → `com.sundirohonda.app`）。 |

### 3.3 Android 权限说明

- Android 12+（API 31+）：`BLUETOOTH_SCAN`（带 `neverForLocation`）、`BLUETOOTH_CONNECT`
- Android 11 及以下：`BLUETOOTH`、`BLUETOOTH_ADMIN` + `ACCESS_FINE_LOCATION`
- Android 13+（API 33+）：`NEARBY_WIFI_DEVICES`（已有，供 `WifiP2pManager` 使用）
- 蓝牙权限均为**增强能力**：用户即使拒绝蓝牙权限，手动点击投屏与 Wi-Fi Direct / SoftAP 连接仍 100% 正常工作。
