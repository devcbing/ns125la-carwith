package com.ns125la.carwith.ui

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.transition.TransitionManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ns125la.carwith.R
import com.ns125la.carwith.config.AppPrefs
import com.ns125la.carwith.config.WifiQrParser
import com.ns125la.carwith.databinding.ActivityMainBinding
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.service.CastingForegroundService
import rikka.shizuku.Shizuku
import kotlin.math.hypot
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private lateinit var displayHelper: VirtualDisplayManager

    private var castService: CastingForegroundService? = null
    private var previewSurface: Surface? = null
    private var breathingAnimator: AnimatorSet? = null

    private var downX = 0f
    private var downY = 0f
    private var hasCheckedInitialShizuku = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        castService?.appendExternalLog("权限结果: $results")
        renderServiceState(castService)
        castService?.startBleAutoPreConnect()
    }

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchWifiQrScanner()
        } else {
            Toast.makeText(this, "需要相机权限才能扫码连接仪表", Toast.LENGTH_LONG).show()
        }
    }

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val raw = result.data?.getStringExtra(QrScanActivity.EXTRA_QR_RESULT)
            ?: return@registerForActivityResult
        handleScannedWifiAndConnect(raw)
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            val msg = if (grantResult == PackageManager.PERMISSION_GRANTED) {
                "Shizuku 授权成功"
            } else {
                "Shizuku 授权被拒绝"
            }
            castService?.appendExternalLog(msg)
            renderServiceState(castService)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as CastingForegroundService.LocalBinder
            val svc = binder.getService()
            castService = svc
            attachServiceListeners(svc)
            svc.setPreviewSurface(previewSurface)
            renderServiceState(svc)
            updatePreviewAspectRatio(svc.currentWidth, svc.currentHeight, animate = false)
            updatePlaceholderVisibility()
            svc.appendExternalLog("主界面已连接前台投屏服务")

            // Auto-launch Amap in portrait mode on cold entry (same as before)
            if (!svc.isVirtualDisplayActive && svc.isShizukuReady()) {
                svc.setOrientation(true)
                svc.launchAmapOnVirtualDisplay()
                updatePlaceholderVisibility()
            }
            svc.startBleAutoPreConnect()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            castService = null
        }
    }

    private fun attachServiceListeners(svc: CastingForegroundService) {
        svc.stateListener = { _, _ ->
            runOnUiThread { renderServiceState(castService) }
        }
        svc.errorListener = { msg ->
            runOnUiThread {
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
        svc.bindConflictListener = { port, msg ->
            runOnUiThread {
                showPortConflictDialog(port, msg)
            }
        }
        svc.displaySizeListener = { w, h, portrait ->
            runOnUiThread {
                updatePreviewAspectRatio(w, h)
                updateOrientationButton(portrait)
                updatePlaceholderVisibility()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.tvHeaderTitle.visibility = if (resources.getBoolean(R.bool.show_header_title)) {
            View.VISIBLE
        } else {
            View.GONE
        }

        prefs = AppPrefs(this)
        displayHelper = VirtualDisplayManager(this)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }

        requestNeededPermissions()

        val svcIntent = Intent(this, CastingForegroundService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)

        setupClicks()
        setupFloatingShadow()
        setupPreviewAndTouch()
        renderServiceState(null)

        checkInitialShizukuAuthorization()
    }

    private fun checkInitialShizukuAuthorization() {
        if (!prefs.hasSeenGuide) {
            startActivity(Intent(this, GuideActivity::class.java))
            return
        }
        if (hasCheckedInitialShizuku) return
        hasCheckedInitialShizuku = true
        if (!displayHelper.isShizukuReady()) {
            val intent = Intent(this, SettingsActivity::class.java).apply {
                putExtra(SettingsActivity.EXTRA_GUIDE_SHIZUKU, true)
            }
            startActivity(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        val svc = castService
        if (svc != null) {
            attachServiceListeners(svc)
            svc.setPreviewSurface(previewSurface)
            updatePreviewAspectRatio(svc.currentWidth, svc.currentHeight, animate = false)
            updateOrientationButton(svc.isPortraitMode)
            updatePlaceholderVisibility()
        }
        renderServiceState(svc)
        if (prefs.hasSeenGuide && !hasCheckedInitialShizuku) {
            checkInitialShizukuAuthorization()
            return
        }
        // If user just returned from Settings after granting Shizuku, launch Amap in portrait
        if (svc != null &&
            !svc.isVirtualDisplayActive &&
            svc.isShizukuReady()
        ) {
            svc.setOrientation(true)
            svc.launchAmapOnVirtualDisplay()
        }
        svc?.startBleAutoPreConnect()
    }

    private fun setupFloatingShadow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val skyShadow = 0xFF1A6FA8.toInt()
            binding.previewCard.outlineAmbientShadowColor = skyShadow
            binding.previewCard.outlineSpotShadowColor = skyShadow
            binding.layoutActionDock.outlineAmbientShadowColor = skyShadow
            binding.layoutActionDock.outlineSpotShadowColor = skyShadow
        }
    }

    private fun setupClicks() {
        binding.layoutConnectionStatus.setOnClickListener {
            handleConnectionStatusClick()
        }
        binding.btnConnectVehicle.setOnClickListener {
            handleConnectionStatusClick()
        }

        binding.btnScanConnect.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                launchWifiQrScanner()
            } else {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnToggleCast.setOnClickListener {
            val svc = castService ?: return@setOnClickListener
            if (svc.mirrorMode == CastingForegroundService.MirrorMode.CASTING) {
                svc.pauseCasting()
            } else {
                if (!prefs.hasVehicleConfig) {
                    showScanRequiredDialog()
                    return@setOnClickListener
                }
                svc.startCasting(prefs.dashboardIp, prefs.ssid, prefs.passphrase)
                if (!svc.isVirtualDisplayActive && svc.isShizukuReady()) {
                    svc.launchAmapOnVirtualDisplay()
                }
            }
        }

        binding.btnToggleOrientation.setOnClickListener {
            val svc = castService ?: return@setOnClickListener
            svc.toggleOrientation()
            updateOrientationButton(svc.isPortraitMode)
        }
    }

    private fun handleConnectionStatusClick() {
        val svc = castService ?: return
        when (svc.connectionState) {
            CastingForegroundService.ConnectionState.DISCONNECTED,
            CastingForegroundService.ConnectionState.ERROR -> {
                if (!prefs.hasVehicleConfig) {
                    showScanRequiredDialog()
                } else {
                    svc.connectDashboard(
                        dashboardIp = prefs.dashboardIp,
                        ssid = prefs.ssid,
                        passphrase = prefs.passphrase,
                        autoStartCast = false
                    )
                    Toast.makeText(this, "正在连接车机（连上后默认显示屏保）", Toast.LENGTH_SHORT).show()
                }
            }
            CastingForegroundService.ConnectionState.CONNECTING -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(if (svc.isAutoReconnecting) "正在自动重连车机" else "正在连接车机")
                    .setMessage("是否取消当前连接？")
                    .setPositiveButton("取消连接") { _, _ ->
                        svc.disconnectDashboard()
                    }
                    .setNegativeButton("继续等待", null)
                    .show()
            }
            CastingForegroundService.ConnectionState.CONNECTED -> {
                val modeDesc = if (svc.mirrorMode == CastingForegroundService.MirrorMode.CASTING) {
                    "当前正在投屏高德导航"
                } else {
                    "当前车机处于动态屏保待机"
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle("车机已连接")
                    .setMessage("$modeDesc。\n断开后车机将结束本次投屏会话，本地高德预览仍会保留。")
                    .setPositiveButton("断开连接") { _, _ ->
                        svc.disconnectDashboard()
                    }
                    .setNeutralButton("重新连接") { _, _ ->
                        svc.disconnectDashboard()
                        svc.connectDashboard(
                            dashboardIp = prefs.dashboardIp,
                            ssid = prefs.ssid,
                            passphrase = prefs.passphrase,
                            autoStartCast = false
                        )
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewAndTouch() {
        binding.previewStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val w = castService?.currentWidth ?: 960
            val h = castService?.currentHeight ?: 1840
            updatePreviewAspectRatio(w, h, animate = false)
        }

        binding.surfacePreview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                previewSurface = holder.surface
                castService?.setPreviewSurface(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                previewSurface = holder.surface
                castService?.setPreviewSurface(holder.surface)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                previewSurface = null
                castService?.setPreviewSurface(null)
            }
        })

        binding.surfacePreview.setOnTouchListener { v, event ->
            val svc = castService ?: return@setOnTouchListener false
            if (!svc.isVirtualDisplayActive) return@setOnTouchListener false
            val vw = v.width.toFloat().coerceAtLeast(1f)
            val vh = v.height.toFloat().coerceAtLeast(1f)

            // Prefer real-time multi-touch injection (supports pinch-to-zoom & smooth drag)
            if (svc.injectMotionEvent(event, vw, vh)) {
                return@setOnTouchListener true
            }

            // Fallback to shell tap/swipe when direct binder injection is unavailable
            val tx = ((event.x / vw) * svc.currentWidth).coerceIn(0f, svc.currentWidth.toFloat())
            val ty = ((event.y / vh) * svc.currentHeight).coerceIn(0f, svc.currentHeight.toFloat())
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = tx
                    downY = ty
                }
                MotionEvent.ACTION_UP -> {
                    if (hypot(tx - downX, ty - downY) < 20f) {
                        svc.injectTap(tx, ty)
                    } else {
                        svc.injectSwipe(downX, downY, tx, ty)
                    }
                }
            }
            true
        }
    }

    private fun updatePreviewAspectRatio(videoW: Int, videoH: Int, animate: Boolean = true) {
        val stageW = binding.previewStage.width - binding.previewStage.paddingLeft - binding.previewStage.paddingRight
        val stageH = binding.previewStage.height - binding.previewStage.paddingTop - binding.previewStage.paddingBottom
        if (stageW <= 0 || stageH <= 0 || videoW <= 0 || videoH <= 0) return

        val isPortrait = videoH > videoW
        binding.ridingSceneBg.setShowScooterScene(!isPortrait)
        val density = resources.displayMetrics.density
        val videoRatio = videoW.toFloat() / videoH.toFloat()

        // Reserve space for the coupled action dock (56dp) + gap (12dp)
        val dockAndGap = (68 * density).roundToInt()
        val maxCardW = if (isPortrait) stageW else (stageW * 0.96f).roundToInt()
        val maxCardH = if (isPortrait) {
            (stageH - dockAndGap).coerceAtLeast(1)
        } else {
            ((stageH - dockAndGap) * 0.58f).roundToInt().coerceAtLeast(1)
        }

        val targetW: Int
        val targetH: Int
        if (maxCardW.toFloat() / maxCardH.toFloat() > videoRatio) {
            targetH = maxCardH
            targetW = (maxCardH * videoRatio).roundToInt().coerceAtLeast(1)
        } else {
            targetW = maxCardW
            targetH = (maxCardW / videoRatio).roundToInt().coerceAtLeast(1)
        }

        val lp = binding.previewCard.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)

        val shadowInset = (14 * density).roundToInt()
        val shadowW = (targetW - shadowInset * 2).coerceAtLeast(1)
        val shadowH = (targetH - (8 * density).roundToInt()).coerceAtLeast(1)
        val shadowLp = binding.viewFloatingShadow.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(shadowW, shadowH, Gravity.CENTER)

        if (lp.width != targetW || lp.height != targetH) {
            if (animate) {
                TransitionManager.beginDelayedTransition(binding.previewStage)
            }
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            binding.previewCard.layoutParams = lp

            shadowLp.width = shadowW
            shadowLp.height = shadowH
            shadowLp.gravity = Gravity.CENTER
            binding.viewFloatingShadow.layoutParams = shadowLp
        }

        val dur = if (animate) 220L else 0L
        val groupShiftY = if (isPortrait) 0f else -stageH * 0.09f
        binding.previewCardWrapper.animate().translationY(groupShiftY).setDuration(dur).start()
        binding.viewFloatingShadow.translationY = 14 * density
        binding.layoutActionDock.animate().translationY(groupShiftY).setDuration(dur).start()

        // Match bottom action dock width to previewCard width for clean visual alignment
        val dockLp = binding.layoutActionDock.layoutParams
        if (dockLp.width != targetW) {
            dockLp.width = targetW
            binding.layoutActionDock.layoutParams = dockLp
        }
    }

    private fun hasAllRequiredPermissions(): Boolean {
        val locGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val nearbyGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return locGranted && nearbyGranted && displayHelper.isShizukuReady()
    }

    private fun startBreathingLight() {
        if (breathingAnimator?.isRunning == true) return
        val sx = ObjectAnimator.ofFloat(binding.viewStatusHalo, View.SCALE_X, 0.85f, 1.45f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 900L
        }
        val sy = ObjectAnimator.ofFloat(binding.viewStatusHalo, View.SCALE_Y, 0.85f, 1.45f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 900L
        }
        val alpha = ObjectAnimator.ofFloat(binding.viewStatusHalo, View.ALPHA, 0.16f, 0.50f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 900L
        }
        breathingAnimator = AnimatorSet().apply {
            playTogether(sx, sy, alpha)
            start()
        }
    }

    private fun stopBreathingLight() {
        breathingAnimator?.cancel()
        breathingAnimator = null
        binding.viewStatusHalo.scaleX = 1f
        binding.viewStatusHalo.scaleY = 1f
        binding.viewStatusHalo.alpha = 0.24f
    }

    private fun renderServiceState(svc: CastingForegroundService?) {
        val connState = svc?.connectionState ?: CastingForegroundService.ConnectionState.DISCONNECTED
        val mirrorMode = svc?.mirrorMode ?: CastingForegroundService.MirrorMode.STANDBY
        val isAutoReconnecting = svc?.isAutoReconnecting == true
        val isBleScanning = svc?.isBleScanning == true
        val isBlePreConnecting = svc?.isBlePreConnecting == true

        val dotColorRes: Int
        val connLabel: String
        when (connState) {
            CastingForegroundService.ConnectionState.ERROR -> {
                when {
                    isBlePreConnecting -> {
                        dotColorRes = R.color.accent_cyan
                        connLabel = "BLE 预连中"
                        startBreathingLight()
                    }
                    isBleScanning -> {
                        dotColorRes = R.color.accent_cyan
                        connLabel = "BLE 扫描中"
                        startBreathingLight()
                    }
                    else -> {
                        dotColorRes = R.color.brand_red
                        connLabel = "连接失败"
                        stopBreathingLight()
                    }
                }
            }
            CastingForegroundService.ConnectionState.CONNECTING -> {
                dotColorRes = R.color.status_amber
                connLabel = if (isAutoReconnecting) "正在重连" else "正在连接"
                startBreathingLight()
            }
            CastingForegroundService.ConnectionState.CONNECTED -> {
                dotColorRes = R.color.status_green
                connLabel = "车机已连接"
                startBreathingLight()
            }
            CastingForegroundService.ConnectionState.DISCONNECTED -> {
                when {
                    !hasAllRequiredPermissions() -> {
                        dotColorRes = R.color.brand_red
                        connLabel = "待授权"
                        stopBreathingLight()
                    }
                    isBlePreConnecting -> {
                        dotColorRes = R.color.accent_cyan
                        connLabel = "BLE 预连中"
                        startBreathingLight()
                    }
                    isBleScanning -> {
                        dotColorRes = R.color.accent_cyan
                        connLabel = "BLE 扫描中"
                        startBreathingLight()
                    }
                    else -> {
                        dotColorRes = R.color.status_amber
                        connLabel = "车机未连接"
                        stopBreathingLight()
                    }
                }
            }
        }

        binding.tvConnectionStatus.text = connLabel
        val dotColor = ContextCompat.getColor(this, dotColorRes)
        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.viewStatusHalo.backgroundTintList = ColorStateList.valueOf(dotColor)

        when (connState) {
            CastingForegroundService.ConnectionState.DISCONNECTED -> {
                binding.btnConnectVehicle.visibility = View.VISIBLE
                binding.btnConnectVehicle.text = "连接"
                binding.layoutConnectionStatus.setPaddingRelative(
                    (12 * resources.displayMetrics.density).roundToInt(),
                    0,
                    (5 * resources.displayMetrics.density).roundToInt(),
                    0
                )
            }
            CastingForegroundService.ConnectionState.ERROR -> {
                binding.btnConnectVehicle.visibility = View.VISIBLE
                binding.btnConnectVehicle.text = "重连"
                binding.layoutConnectionStatus.setPaddingRelative(
                    (12 * resources.displayMetrics.density).roundToInt(),
                    0,
                    (5 * resources.displayMetrics.density).roundToInt(),
                    0
                )
            }
            CastingForegroundService.ConnectionState.CONNECTING,
            CastingForegroundService.ConnectionState.CONNECTED -> {
                binding.btnConnectVehicle.visibility = View.GONE
                binding.layoutConnectionStatus.setPaddingRelative(
                    (12 * resources.displayMetrics.density).roundToInt(),
                    0,
                    (14 * resources.displayMetrics.density).roundToInt(),
                    0
                )
            }
        }

        val isCastingNav = mirrorMode == CastingForegroundService.MirrorMode.CASTING
        val white = ContextCompat.getColor(this, R.color.white)
        if (isCastingNav) {
            binding.btnToggleCast.text = if (connState == CastingForegroundService.ConnectionState.CONNECTING) {
                "连接并投屏中…"
            } else {
                "暂停投屏"
            }
            binding.btnToggleCast.setIconResource(R.drawable.ic_cast_stop)
            binding.btnToggleCast.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.brand_red)
            )
            binding.btnToggleCast.setTextColor(white)
            binding.btnToggleCast.iconTint = ColorStateList.valueOf(white)
        } else {
            binding.btnToggleCast.setText(R.string.action_start_cast)
            binding.btnToggleCast.setIconResource(R.drawable.ic_cast_play)
            binding.btnToggleCast.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent_cyan)
            )
            binding.btnToggleCast.setTextColor(white)
            binding.btnToggleCast.iconTint = ColorStateList.valueOf(white)
        }

        binding.ridingSceneBg.setRidingActive(
            connState == CastingForegroundService.ConnectionState.CONNECTED && isCastingNav
        )
        updateOrientationButton(svc?.isPortraitMode ?: true)
        updatePlaceholderVisibility()
    }

    private fun updateOrientationButton(isPortrait: Boolean) {
        binding.btnToggleOrientation.text = if (isPortrait) "横屏" else "竖屏"
    }

    private fun showPortConflictDialog(port: Int, message: String) {
        val oemPkg = "com.sundirohonda.app"
        val hasOemApp = runCatching {
            packageManager.getPackageInfo(oemPkg, 0)
            true
        }.getOrDefault(false)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("投屏端口 $port 被占用")
            .setMessage(
                "$message\n\n原因：原厂新大洲本田 App 会在后台常驻占用 10920–10922 端口，仅划掉后台任务可能无法释放，需要点一次「强行停止」。"
            )
            .setNegativeButton("知道了", null)

        if (hasOemApp) {
            builder.setPositiveButton("去强停原厂 App") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$oemPkg")
                        }
                    )
                }.onFailure {
                    Toast.makeText(this, "无法打开原厂 App 详情页，请手动在系统设置中强行停止", Toast.LENGTH_LONG).show()
                }
            }
        }
        builder.show()
    }

    private fun updatePlaceholderVisibility() {
        val active = castService?.isVirtualDisplayActive == true
        binding.layoutPreviewPlaceholder.visibility = if (active) View.GONE else View.VISIBLE
    }

    private fun launchWifiQrScanner() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        qrScanLauncher.launch(
            QrScanActivity.createIntent(
                this,
                "请对准仪表 Wi-Fi 二维码，扫完即自动保存并连接"
            )
        )
    }

    private fun showScanRequiredDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("请先扫码绑定车机")
            .setMessage("当前尚未保存车机 Wi-Fi 信息。\n\n请先打开仪表投屏/连接界面，扫描屏幕上的二维码，扫码后将自动保存并开始投屏。")
            .setPositiveButton("去扫码连接") { _, _ ->
                launchWifiQrScanner()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleScannedWifiAndConnect(raw: String) {
        val parsed = WifiQrParser.parse(raw)
        if (parsed == null) {
            castService?.appendExternalLog("首页扫码未能识别 Wi-Fi 信息，原始内容: $raw")
            MaterialAlertDialogBuilder(this)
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

        // Persist as the new default dashboard Wi-Fi config for future launches
        prefs.ssid = parsed.ssid
        parsed.passphrase?.let { prefs.passphrase = it }
        parsed.dashboardIp?.let { prefs.dashboardIp = it }

        val svc = castService
        val summary = buildString {
            append("SSID=").append(prefs.ssid)
            if (parsed.passphrase != null) append(", 密码已更新")
            if (parsed.dashboardIp != null) append(", IP=").append(prefs.dashboardIp)
        }
        svc?.appendExternalLog("首页扫码已覆盖默认 Wi-Fi 配置并触发连接: $summary")
        Toast.makeText(this, "已保存并连接：${prefs.ssid}", Toast.LENGTH_LONG).show()

        if (svc != null) {
            if (svc.connectionState == CastingForegroundService.ConnectionState.CONNECTING ||
                svc.connectionState == CastingForegroundService.ConnectionState.CONNECTED
            ) {
                svc.disconnectDashboard()
            }
            svc.connectDashboard(prefs.dashboardIp, prefs.ssid, prefs.passphrase, autoStartCast = false)
            if (!svc.isVirtualDisplayActive && svc.isShizukuReady()) {
                svc.launchAmapOnVirtualDisplay()
            }
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION
        )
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

    override fun onDestroy() {
        stopBreathingLight()
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        val svc = castService
        val shouldStopIdleService = isFinishing && (
            svc == null ||
                svc.connectionState == CastingForegroundService.ConnectionState.DISCONNECTED ||
                svc.connectionState == CastingForegroundService.ConnectionState.ERROR
            )
        svc?.apply {
            setPreviewSurface(null)
            stateListener = null
            errorListener = null
            bindConflictListener = null
            displaySizeListener = null
            if (shouldStopIdleService) {
                shutdownAndStopSelf()
            }
        }
        runCatching { unbindService(serviceConn) }
        if (shouldStopIdleService) {
            runCatching { stopService(Intent(this, CastingForegroundService::class.java)) }
        }
        super.onDestroy()
    }
}
