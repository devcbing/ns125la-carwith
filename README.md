# NS125LA-CarWith

面向 **2025 款新大洲本田 NS125LA（ABS 版 5 寸 TFT 彩屏仪表）** 的独立 Android 投屏工具，脱离官方 App 实现**手机息屏/切后台时仍持续将高德地图（完整摩托车导航模式）画面投送至仪表**。

---

## 核心特性

- **彻底脱离官方 App**：通过 `WifiNetworkSpecifier` 直连车机 Wi-Fi Direct 热点（如 `DIRECT-LA-016700`），且移除 `NET_CAPABILITY_INTERNET` 保持手机 4G/5G 联网正常。
- **完整亿连（EasyConnection / CarbitLink）协议实现**：
  - `10930` 预握手（`CmdBaseHead` 16 字节帧头 + `magic = length XOR cmdType`）
  - `10922` PXC 双向通道建连（`0x00010001` / `0x00020001`）、`0x00010011`（1024-bit RSA `pubkey` + `RSA/ECB/PKCS1Padding` 签名 `encryptedHUID`）及心跳保活
  - `10921` RV 分辨率/编码协商（`800x480 @ 30fps` H.264）与推流启停
  - `10920` H.264 Annex-B 实时拉流封包（`[4B LE (size + 8)] + [H.264] + [8B LE timestamp]`）
- **息屏 & 切后台不断流**：基于 `VirtualDisplay` + `MediaCodec` (`Surface` 零拷贝硬编码) + **Shizuku** 离屏启动高德地图并强制横屏渲染。
- **内嵌虚拟屏触控预览窗**：可在 App 内直接预览虚拟屏画面并点击/滑动注入触摸事件控制高德。

---

## 协议文档

所有逆向分析与实车验证后的协议细节保存在 `doc/` 目录：

- [协议总览与连接时序](doc/01-protocol-overview.md)
- [二进制帧格式与 H.264 封包规范](doc/02-wire-format.md)
- [Android 端架构设计](doc/03-android-architecture.md)
- [NS125LA iOS 适配参考（CarWithIn）](doc/04-ns125la-ios-adaptation-guide.md)

---

## 快速开始

### 1. 编译环境要求
- JDK 17
- Android SDK（`compileSdk 34`，`minSdk 26`）
- Gradle 8.7+（工程已内置 `gradlew`）

在项目根目录创建 `local.properties`：
```properties
sdk.dir=你的Android_SDK路径
```

运行单元测试与编译 Debug APK：
```bash
./gradlew testDebugUnitTest assembleDebug
```

### 2. 手机端使用步骤
1. 安装并激活 **Shizuku**（小米/HyperOS 需在开发者选项开启「USB 调试（安全设置）」）。
2. 安装本项目编译的 APK，打开后授予位置、附近 Wi-Fi 设备与通知权限，点击 **「检查 Shizuku」** 授权。
3. 填入车机二维码中的热点 SSID 与密码（默认 `DIRECT-LA-016700` / `12345678`）。
4. 给摩托车通电后，点击 **「启动协议服务」** 确认连接热点，再点击 **「虚拟屏启动高德」** 即可。

---

## 免责声明

本项目仅用于个人学习、设备互操作性研究与车机投屏体验优化，不分发任何第三方专有二进制文件。
