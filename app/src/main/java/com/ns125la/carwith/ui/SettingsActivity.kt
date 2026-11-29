package com.ns125la.carwith.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.ns125la.carwith.R
import com.ns125la.carwith.config.AppPrefs
import com.ns125la.carwith.config.WifiQrParser
import com.ns125la.carwith.databinding.ActivitySettingsBinding
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.service.CastingForegroundService
import com.ns125la.carwith.service.DashboardNotificationListener
import rikka.shizuku.Shizuku

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: AppPrefs
    private lateinit var displayHelper: VirtualDisplayManager

    private var castService: CastingForegroundService? = null

    private val logListener: (String) -> Unit = { line ->
        runOnUiThread {
            appendLogLine(line)
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        castService?.appendExternalLog("手动申请权限结果: $results")
        Toast.makeText(this, "权限请求完成", Toast.LENGTH_SHORT).show()
    }

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchWifiQrScanner()
        } else {
            Toast.makeText(this, "需要相机权限才能扫描仪表 Wi-Fi 二维码", Toast.LENGTH_LONG).show()
        }
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@registerForActivityResult
        handleScannedWifiQr(raw)
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            updateShizukuUi()
            val msg = if (grantResult == PackageManager.PERMISSION_GRANTED) {
                "Shizuku 授权成功"
            } else {
                "Shizuku 授权被拒绝"
            }
            castService?.appendExternalLog(msg)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as CastingForegroundService.LocalBinder
            castService = binder.getService().apply {
                val logDir = getLogDirectoryPath()
                binding.tvLogPath.text = if (logDir.isNotEmpty()) {
                    "本地持久化目录：$logDir"
                } else {
                    "本地持久化日志已启用"
                }
                binding.tvLog.text = getLogSnapshot().let {
                    if (it.isEmpty()) "暂无日志" else "$it\n"
                }
                scrollLogsToBottom()
                addLogListener(logListener)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            castService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        displayHelper = VirtualDisplayManager(this)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }

        loadSavedConfig()
        updateShizukuUi()
        updateBatteryOptUi()
        updateNotifyAccessUi()
        setupClicks()

        val svcIntent = Intent(this, CastingForegroundService::class.java)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)
    }

    override fun onResume() {
        super.onResume()
        updateShizukuUi()
        updateBatteryOptUi()
        updateNotifyAccessUi()
    }

    private fun loadSavedConfig() {
        binding.etDashboardIp.setText(prefs.dashboardIp)
        binding.etSsid.setText(prefs.ssid)
        binding.etPassphrase.setText(prefs.passphrase)
        binding.swAutoPreConnect.isChecked = prefs.autoPreConnect
        binding.swPreferWifiP2p.isChecked = prefs.preferWifiP2p
        binding.swPushWechat.isChecked = prefs.pushWechatNotify
        binding.swPushCall.isChecked = prefs.pushCallNotify
    }

    private fun setupClicks() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnScanWifiQr.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                launchWifiQrScanner()
            } else {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        binding.btnSaveConfig.setOnClickListener {
            prefs.dashboardIp = binding.etDashboardIp.text?.toString().orEmpty()
            prefs.ssid = binding.etSsid.text?.toString().orEmpty()
            prefs.passphrase = binding.etPassphrase.text?.toString().orEmpty()
            loadSavedConfig()
            castService?.appendExternalLog("已保存车机连接配置: IP=${prefs.dashboardIp}, SSID=${prefs.ssid}")
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnShizuku.setOnClickListener {
            if (displayHelper.isShizukuReady()) {
                castService?.appendExternalLog("Shizuku 已就绪且已授权")
                Toast.makeText(this, "Shizuku 已就绪且已授权", Toast.LENGTH_SHORT).show()
            } else {
                val requested = displayHelper.requestShizukuPermission()
                val msg = if (requested) "已请求 Shizuku 授权" else "未检测到 Shizuku 服务，请先启动 Shizuku"
                castService?.appendExternalLog(msg)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
            updateShizukuUi()
        }

        binding.btnBatteryOpt.setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }

        binding.swAutoPreConnect.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoPreConnect = isChecked
            if (isChecked) {
                castService?.startBleAutoPreConnect()
            } else {
                castService?.stopBleAutoPreConnect()
            }
            castService?.appendExternalLog("BLE 感知自动预连 -> ${if (isChecked) "开启" else "关闭"}")
        }

        binding.swPreferWifiP2p.setOnCheckedChangeListener { _, isChecked ->
            prefs.preferWifiP2p = isChecked
            castService?.appendExternalLog("优先原生 Wi-Fi Direct 直连 -> ${if (isChecked) "开启" else "关闭"}")
        }

        binding.btnRequestPerms.setOnClickListener {
            val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                perms += Manifest.permission.BLUETOOTH_SCAN
                perms += Manifest.permission.BLUETOOTH_CONNECT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms += Manifest.permission.NEARBY_WIFI_DEVICES
                perms += Manifest.permission.POST_NOTIFICATIONS
            }
            permLauncher.launch(perms.toTypedArray())
        }

        binding.btnResetDisplay.setOnClickListener {
            castService?.resetVirtualDisplay()
            castService?.launchAmapOnVirtualDisplay()
            Toast.makeText(this, "已重置虚拟屏并重新启动高德", Toast.LENGTH_SHORT).show()
        }

        binding.btnProbeDashboard.setOnClickListener {
            val ok = castService?.probeDashboardCapabilities() == true
            val msg = if (ok) {
                "已发送探测指令，结果将记录在下方日志与本地文件中"
            } else {
                "请先连接车机后再探测"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        binding.btnNotifyAccess.setOnClickListener {
            val opened = runCatching {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                true
            }.getOrDefault(false)
            if (!opened) {
                Toast.makeText(this, "无法直接打开系统通知使用权页面，请到系统设置中开启", Toast.LENGTH_LONG).show()
            } else {
                castService?.appendExternalLog("已跳转系统「通知使用权」设置页")
            }
        }

        binding.swPushWechat.setOnCheckedChangeListener { _, isChecked ->
            prefs.pushWechatNotify = isChecked
            castService?.appendExternalLog("微信消息推送开关 -> ${if (isChecked) "开启" else "关闭"}")
        }

        binding.swPushCall.setOnCheckedChangeListener { _, isChecked ->
            prefs.pushCallNotify = isChecked
            castService?.appendExternalLog("来电提醒推送开关 -> ${if (isChecked) "开启" else "关闭"}")
        }

        binding.btnTestNotify.setOnClickListener {
            val ok = castService?.sendTestNotification() == true
            val msg = if (ok) "已在投屏画面顶部弹出测试横幅（返回首页预览或看仪表）" else "请先启动导航预览或连接车机后再测试"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        binding.btnCopyLogs.setOnClickListener {
            val text = castService?.getLogSnapshot().orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, "暂无可复制的日志", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("NS125LA CarWith Logs", text))
            Toast.makeText(this, "已复制运行日志", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            castService?.clearLogs()
            binding.tvLog.text = ""
            Toast.makeText(this, "日志已清空", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateShizukuUi() {
        if (displayHelper.isShizukuReady()) {
            binding.tvShizukuState.text = "已授权"
            binding.tvShizukuState.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            binding.tvShizukuState.text = "未授权"
            binding.tvShizukuState.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun updateBatteryOptUi() {
        if (isIgnoringBatteryOptimizations()) {
            binding.btnBatteryOpt.setText(R.string.action_battery_opt_done)
            binding.btnBatteryOpt.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            binding.btnBatteryOpt.setText(R.string.action_battery_opt)
            binding.btnBatteryOpt.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun updateNotifyAccessUi() {
        if (DashboardNotificationListener.isNotificationAccessEnabled(this)) {
            binding.tvNotifyAccessState.text = "已授权"
            binding.tvNotifyAccessState.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            binding.btnNotifyAccess.setText(R.string.action_grant_notify_access_done)
            binding.btnNotifyAccess.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            binding.tvNotifyAccessState.text = "未授权"
            binding.tvNotifyAccessState.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.btnNotifyAccess.setText(R.string.action_grant_notify_access)
            binding.btnNotifyAccess.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            Toast.makeText(this, "已加入电池优化白名单，息屏后台保活已开启", Toast.LENGTH_SHORT).show()
            return
        }
        val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        val launched = runCatching { startActivity(directIntent); true }.getOrDefault(false)
        if (!launched) {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                }
            }
        }
        castService?.appendExternalLog("已请求忽略电池优化（后台保活）")
    }

    private fun launchWifiQrScanner() {
        val options = ScanOptions().apply {
            setCaptureActivity(QrScanActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("请对准仪表上的 Wi-Fi 二维码")
            setBeepEnabled(true)
            setOrientationLocked(true)
            setBarcodeImageEnabled(false)
        }
        qrScanLauncher.launch(options)
    }

    private fun handleScannedWifiQr(raw: String) {
        val parsed = WifiQrParser.parse(raw)
        if (parsed == null) {
            castService?.appendExternalLog("扫码未能识别 Wi-Fi 信息，原始内容: $raw")
            AlertDialog.Builder(this)
                .setTitle("未识别到 Wi-Fi 信息")
                .setMessage("扫描到的内容：\n$raw\n\n未匹配到标准 Wi-Fi / 车机热点格式。")
                .setPositiveButton("复制内容") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Scanned QR", raw))
                    Toast.makeText(this, "已复制扫码内容", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("关闭", null)
                .show()
            return
        }

        prefs.ssid = parsed.ssid
        parsed.passphrase?.let { prefs.passphrase = it }
        parsed.dashboardIp?.let { prefs.dashboardIp = it }
        loadSavedConfig()

        if (prefs.autoPreConnect) {
            castService?.stopBleAutoPreConnect()
            castService?.startBleAutoPreConnect()
        }

        val summary = buildString {
            append("SSID=").append(prefs.ssid)
            if (parsed.passphrase != null) append(", 密码已更新")
            if (parsed.dashboardIp != null) append(", IP=").append(prefs.dashboardIp)
        }
        castService?.appendExternalLog("扫码已覆盖车机 Wi-Fi 配置: $summary")
        Toast.makeText(this, "已扫码覆盖 Wi-Fi：${prefs.ssid}", Toast.LENGTH_LONG).show()
    }

    private fun appendLogLine(line: String) {
        if (binding.tvLog.text == "暂无日志") {
            binding.tvLog.text = ""
        }
        binding.tvLog.append("$line\n")
        scrollLogsToBottom()
    }

    private fun scrollLogsToBottom() {
        binding.scrollLogs.post {
            binding.scrollLogs.fullScroll(View.FOCUS_DOWN)
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        castService?.removeLogListener(logListener)
        runCatching { unbindService(serviceConn) }
        super.onDestroy()
    }
}
