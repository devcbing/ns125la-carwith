## NS125LA CarWith v0.2.2

### 重点修复与优化
- **深度对齐原厂投屏协议与低延迟推流（降低 2~3 秒延迟）**：
  - 完整解析并回传 `0x0060 (REQ_CONFIG_CAPTURE_EXTEND)` 中的 `supportFunction` 字段，正确协商 `MovieMode` / `NormalMode`。
  - **MovieMode** 采用与原厂一致的双线程信用窗口机制（解析 `0x0072` 的 `ackFrames` 连续推送 `[size+8] + H.264 + [8B SystemClock.elapsedRealtime()]`），消除每帧等待 RTT 的延迟；**NormalMode** 按原厂格式发送 `[size] + 纯 H.264`。
  - 收到 `0x0070 (REQ_RV_DATA_START)` 或从竖屏切回横屏时，立即强制触发编码器输出 IDR 关键帧并重绘当前画面，消除首次连接等待 2~3 秒才出画面的问题。
  - 将 `10920` 数据收发线程与编码输出线程提升至高优先级（`Thread.MAX_PRIORITY` + `Process.setThreadPriority(-2)`），并将空帧轮询超时从 35ms 降至 15ms。
- **彻底解决长距离导航偶发 2~3 秒花屏问题**：
  - 帧队列容量从 8 缩减至 3，显著降低排队延迟；一旦发生队列溢出，不再丢弃旧帧继续推送残缺 P 帧，而是立即清空队列、拦截后续非关键帧并请求新的 IDR 关键帧无缝恢复。
  - H.264 编码器补齐 `AVCProfileBaseline + AVCLevel31`（对齐原厂解码器上限）、`BITRATE_MODE_CBR`、`KEY_PRIORITY = 0`、`KEY_REPEAT_PREVIOUS_FRAME_AFTER = 100ms` 及高通低延迟参数（带安全回退）。
  - GPU 缩放器（`GlSurfaceScaler`）对编码输出按协商帧率限流，防止 60Hz+ 刷新喂爆 30fps 编码器，同时手机预览仍保持全帧率丝滑。
- **新增手机本地持久化日志（重启不丢失）**：
  - 运行日志实时落盘至 `/Android/data/com.ns125la.carwith/files/logs/carwith-YYYY-MM-DD.log`（自动按大小轮转与旧文件清理），重启 App 后设置页自动回显当天历史日志并展示本地目录，方便路测复盘。
