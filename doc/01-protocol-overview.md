# 2025 新大洲本田 NS125LA 仪表投屏协议总览

> 基于 `新大洲本田.apk`（`com.sundirohonda.app`）逆向与 `PCAPdroid` 抓包实测还原。  
> 底层投屏方案：**亿连（EasyConnection / CarbitLink）EPSDK / Carman 协议栈**（`libEPSDK.so` + `net.easyconn.carman.*`）。

---

## 1. 网络拓扑与连接时序

1. **Wi-Fi Direct (P2P) 静默通道**：
   - 手机通过 `WifiP2pManager`（`WifiDirectConnectHelper` / `WifiDirectHandler`）与仪表建立 P2P 连接，不依赖蓝牙、不占用常规 WLAN 图标、不影响 4G/5G 移动网络。
   - 仪表端固定 IP 通常为 `192.168.13.1`，手机 P2P 网卡分配 IP 如 `192.168.13.20`。
   - **关键**：所有 Socket 必须通过 `Network.bindSocket(socket)` 或 `Socket.bind(localP2pAddr)` 绑定到 P2P 网卡（接口名含 `p2p`），否则系统默认路由会走蜂窝网络并被 VPN（如 PCAPdroid）拦截或直接不通。

2. **mDNS 服务发现**：
   - 手机使用 `JmDNS` 在 `wlan` / `p2p` 接口上监听 `_EasyConn._tcp.local.`（或 `_easyconn._tcp.local.`），解析出仪表 IP 与端口（实测为 `192.168.13.1:10930`）。

3. **10930 预握手（手机 → 仪表）**：
   - 手机主动 TCP 连接 `192.168.13.1:10930`。
   - 发送 `CmdBaseHead`（`cmdType = 0x70000010`）+ JSON：
     ```json
     {"phoneType":"Android","packageName":"com.sundirohonda.app"}
     ```
   - 仪表返回 `CmdBaseHead`（`cmdType = 0x70000011`）+ JSON：
     ```json
     {"status": true}
     ```

4. **仪表反向连接手机本地监听端口（仪表 → 手机）**：
   - 10930 握手完成后，仪表主动向手机 P2P IP 发起三条 TCP 连接：
     - **`10922` (`0x2AAA`)**：PXC 主控通道（心跳、设备信息、投屏启停通知、触摸/按键事件）
     - **`10921` (`0x2AA9`)**：RV 控制通道（分辨率/编码参数协商 `REQ_RV_CONFIG_CAPTURE`、推流启停 `REQ_RV_DATA_START`）
     - **`10920` (`0x2AA8`)**：RV 视频流通道（按帧拉取 `REQ_RV_DATA_NEXT`、传输 H.264 裸流）

---

## 2. 时序图

```text
手机 (192.168.13.20)                          仪表 (192.168.13.1)
  |                                              |
  |--- Wi-Fi Direct (WifiP2pManager) ----------->| (建立 P2P 链路)
  |<-- mDNS: _EasyConn._tcp.local. (10930) ------|
  |                                              |
  |--- TCP Connect 192.168.13.1:10930 ---------->|
  |--- 0x70000010 {"phoneType":"Android",...} -->|
  |<-- 0x70000011 {"status": true} --------------|
  |                                              |
  |<== TCP Connect Phone:10922 (PXC 主控) =======|
  |<== TCP Connect Phone:10921 (RV 控制) ========|
  |<== TCP Connect Phone:10920 (RV 视频流) ======|
  |                                              |
  |<-- 10921: 0x0010 REQ_RV_CONFIG_CAPTURE ------|
  |--- 10921: 0x0011 RLY_RV_CONFIG_CAPTURE ----->|
  |<-- 10921: 0x0070 REQ_RV_DATA_START ----------|
  |--- 10921: 0x0071 RLY_RV_DATA_START --------->|
  |                                              |
  |<-- 10920: 0x0072 REQ_RV_DATA_NEXT -----------|
  |--- 10920: [4B len+8][H.264][8B ts] --------->| (循环推流)
  |<-- 10922: 0x70000000 Heartbeat / Touch ------|
```
