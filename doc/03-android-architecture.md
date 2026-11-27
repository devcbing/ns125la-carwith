# NS125LA 安卓独立投屏应用架构设计

## 1. 为什么可以做到“息屏 + 切后台”不受影响
官方 App 使用 `MediaProjection`（录屏），息屏或切换应用会直接被看到。  
本方案改为：
1. **VirtualDisplay**：通过 `DisplayManager.createVirtualDisplay()` 创建一块与仪表分辨率匹配的虚拟副屏（如 `800x480` 或仪表协商的 `deviceWidth x deviceHeight`）。
2. **Shizuku 离屏启动高德**：通过 Shizuku 权限调用 `ActivityOptions.setLaunchDisplayId(virtualDisplayId)` 将高德地图（`com.autonavi.minimap`）直接启动到该虚拟屏上独立渲染。手机主屏可自由息屏或切到微信/音乐。
3. **MediaCodec 零拷贝硬编码**：将 `MediaCodec.createInputSurface()` 作为 `VirtualDisplay` 的输出 `Surface`，直接输出 H.264 Annex-B 码流（Baseline / Low-Latency / 固定 GOP），无需 YUV/RGBA 内存拷贝。
4. **P2P 网卡绑定推流**：通过 `ConnectivityManager` / `WifiP2pManager` 获取 P2P `Network` 对象，对 `10930`、`10922`、`10921`、`10920` 的 Socket 绑定底层网络，确保 4G 联网与 P2P 投屏互不干扰。

---

## 2. 模块划分（Kotlin）

```text
app/src/main/java/com/ns125la/carwith/
├── network/
│   └── P2pConnectionManager.kt      # Wi-Fi Direct 连接与 P2P Network 绑定
├── protocol/
│   ├── CmdBaseHead.kt               # 16 字节 CmdBaseHead 编解码 (10930/10922)
│   ├── RvProtocol.kt                # 8 字节 ReqBase / ConfigCapture / H.264 封包 (10921/10920)
│   └── CarbitServer.kt              # 10930 握手 + 10922/10921/10920 本地服务端
├── encoder/
│   └── H264SurfaceEncoder.kt        # MediaCodec video/avc 硬编码器 (输出 SPS/PPS + 帧队列)
├── display/
│   └── VirtualDisplayManager.kt     # VirtualDisplay 管理 + Shizuku 离屏启动高德
├── service/
│   └── CastingForegroundService.kt  # 前台保活服务
└── ui/
    └── MainActivity.kt              # 控制界面与状态展示
```
