package com.ns125la.carwith.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.transition.TransitionManager
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ns125la.carwith.R
import com.ns125la.carwith.config.AppPrefs
import com.ns125la.carwith.databinding.ActivityMainBinding
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.encoder.H264PreviewDecoder
import com.ns125la.carwith.service.CastingForegroundService
import rikka.shizuku.Shizuku
import kotlin.math.hypot
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private lateinit var displayHelper: VirtualDisplayManager

    private var castService: CastingForegroundService? = null
    private var previewDecoder: H264PreviewDecoder? = null
    private var previewSurface: Surface? = null
    private var decoderWidth = 0
    private var decoderHeight = 0

    private var downX = 0f
    private var downY = 0f

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        castService?.appendExternalLog("权限结果: $results")
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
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
                framePreviewListener = { nal ->
                    previewDecoder?.submitFrame(nal)
                }
                stateListener = { state ->
                    runOnUiThread { renderCastState(state) }
                }
                displaySizeListener = { w, h, portrait ->
                    runOnUiThread {
                        renderOrientation(portrait)
                        updatePreviewAspectRatio(w, h)
                        restartPreviewDecoder(w, h)
                        updatePlaceholderVisibility()
                    }
                }
            }
            val svc = castService ?: return
            renderCastState(svc.castState)
            renderOrientation(svc.isPortraitMode)
            updatePreviewAspectRatio(svc.currentWidth, svc.currentHeight)
            restartPreviewDecoder(svc.currentWidth, svc.currentHeight)
            updatePlaceholderVisibility()
            svc.appendExternalLog("主界面已连接前台投屏服务")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            castService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        displayHelper = VirtualDisplayManager(this)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }

        requestNeededPermissions()

        val svcIntent = Intent(this, CastingForegroundService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)

        setupClicks()
        setupPreviewAndTouch()
    }

    private fun setupClicks() {
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnToggleCast.setOnClickListener {
            val svc = castService ?: return@setOnClickListener
            if (svc.castState == CastingForegroundService.CastState.IDLE) {
                svc.startCasting(prefs.dashboardIp, prefs.ssid, prefs.passphrase)
            } else {
                svc.stopCasting()
            }
        }

        binding.btnLaunchAmap.setOnClickListener {
            val svc = castService ?: return@setOnClickListener
            val ok = svc.launchAmapOnVirtualDisplay()
            updatePlaceholderVisibility()
            if (!ok) {
                Toast.makeText(this, "启动高德失败，请检查 Shizuku 授权", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnToggleOrientation.setOnClickListener {
            val svc = castService ?: return@setOnClickListener
            val isPortrait = svc.toggleOrientation()
            val tip = if (isPortrait) {
                "已切竖屏操作（仪表暂停更新防花屏）"
            } else {
                "已切回横屏并恢复仪表投屏"
            }
            Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewAndTouch() {
        binding.previewStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val w = castService?.currentWidth ?: 800
            val h = castService?.currentHeight ?: 480
            updatePreviewAspectRatio(w, h, animate = false)
        }

        binding.surfacePreview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                previewSurface = holder.surface
                val w = castService?.currentWidth ?: 800
                val h = castService?.currentHeight ?: 480
                restartPreviewDecoder(w, h)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                previewSurface = null
                stopPreviewDecoder()
            }
        })

        binding.surfacePreview.setOnTouchListener { v, event ->
            val svc = castService ?: return@setOnTouchListener false
            if (!svc.isVirtualDisplayActive) return@setOnTouchListener false
            val vw = v.width.toFloat().coerceAtLeast(1f)
            val vh = v.height.toFloat().coerceAtLeast(1f)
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

    private fun restartPreviewDecoder(width: Int, height: Int) {
        val surface = previewSurface ?: return
        if (!surface.isValid) return
        if (previewDecoder != null && decoderWidth == width && decoderHeight == height) {
            return
        }
        stopPreviewDecoder()
        decoderWidth = width
        decoderHeight = height
        previewDecoder = H264PreviewDecoder(width, height, surface).apply { start() }
    }

    private fun stopPreviewDecoder() {
        previewDecoder?.stop()
        previewDecoder = null
        decoderWidth = 0
        decoderHeight = 0
    }

    private fun updatePreviewAspectRatio(videoW: Int, videoH: Int, animate: Boolean = true) {
        val stageW = binding.previewStage.width - binding.previewStage.paddingLeft - binding.previewStage.paddingRight
        val stageH = binding.previewStage.height - binding.previewStage.paddingTop - binding.previewStage.paddingBottom
        if (stageW <= 0 || stageH <= 0 || videoW <= 0 || videoH <= 0) return

        val isPortrait = videoH > videoW
        val density = resources.displayMetrics.density

        // Show animated riding banner + tip in landscape; hide in portrait so map gets full height
        val targetBannerVis = if (isPortrait) View.GONE else View.VISIBLE
        val visibilityChanged = binding.ridingBanner.visibility != targetBannerVis

        if (animate && visibilityChanged) {
            TransitionManager.beginDelayedTransition(binding.previewStage)
        }
        binding.ridingBanner.visibility = targetBannerVis
        binding.tvLandscapeTip.visibility = targetBannerVis

        val videoRatio = videoW.toFloat() / videoH.toFloat()
        val maxCardH = if (isPortrait) {
            stageH
        } else {
            // Reserve space for riding banner + spacing + tip in landscape mode
            val reserved = (112 + 16 + 14 + 24) * density
            (stageH - reserved).roundToInt().coerceAtLeast((160 * density).roundToInt())
        }

        val targetW: Int
        val targetH: Int
        if (stageW.toFloat() / maxCardH.toFloat() > videoRatio) {
            targetH = maxCardH
            targetW = (maxCardH * videoRatio).roundToInt().coerceAtLeast(1)
        } else {
            targetW = stageW
            targetH = (stageW / videoRatio).roundToInt().coerceAtLeast(1)
        }

        val lp = binding.previewCard.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(targetW, targetH)
        if (lp.width != targetW || lp.height != targetH) {
            if (animate) {
                TransitionManager.beginDelayedTransition(binding.previewStage)
            }
            lp.width = targetW
            lp.height = targetH
            binding.previewCard.layoutParams = lp
        }
    }

    private fun renderCastState(state: CastingForegroundService.CastState) {
        val dotColorRes: Int
        val statusTextRes: Int
        val isActive = state != CastingForegroundService.CastState.IDLE

        when (state) {
            CastingForegroundService.CastState.IDLE -> {
                dotColorRes = R.color.text_muted
                statusTextRes = R.string.status_idle
            }
            CastingForegroundService.CastState.CONNECTING -> {
                dotColorRes = R.color.status_amber
                statusTextRes = R.string.status_connecting
            }
            CastingForegroundService.CastState.READY -> {
                dotColorRes = R.color.accent_cyan
                statusTextRes = R.string.status_ready
            }
            CastingForegroundService.CastState.STREAMING -> {
                dotColorRes = R.color.status_green
                statusTextRes = R.string.status_streaming
            }
        }

        val dotColor = ContextCompat.getColor(this, dotColorRes)
        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.tvStatus.setText(statusTextRes)
        binding.tvStatus.setTextColor(
            if (state == CastingForegroundService.CastState.IDLE) {
                ContextCompat.getColor(this, R.color.text_secondary)
            } else {
                dotColor
            }
        )

        if (isActive) {
            binding.btnToggleCast.setText(R.string.action_stop_cast)
            binding.btnToggleCast.setIconResource(R.drawable.ic_cast_stop)
            binding.btnToggleCast.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.brand_red)
            )
            binding.btnToggleCast.setTextColor(ContextCompat.getColor(this, R.color.white))
            binding.btnToggleCast.iconTint = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.white)
            )
        } else {
            binding.btnToggleCast.setText(R.string.action_start_cast)
            binding.btnToggleCast.setIconResource(R.drawable.ic_cast_play)
            binding.btnToggleCast.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent_cyan)
            )
            val white = ContextCompat.getColor(this, R.color.white)
            binding.btnToggleCast.setTextColor(white)
            binding.btnToggleCast.iconTint = ColorStateList.valueOf(white)
        }

        binding.ridingBanner.setRidingActive(isActive)
        updatePlaceholderVisibility()
    }

    private fun renderOrientation(isPortrait: Boolean) {
        binding.tvOrientationLabel.text = if (isPortrait) "切横屏" else "切竖屏"
    }

    private fun updatePlaceholderVisibility() {
        val active = castService?.isVirtualDisplayActive == true
        binding.layoutPreviewPlaceholder.visibility = if (active) View.GONE else View.VISIBLE
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.NEARBY_WIFI_DEVICES
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        permLauncher.launch(perms.toTypedArray())
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
        castService?.apply {
            framePreviewListener = null
            stateListener = null
            displaySizeListener = null
        }
        stopPreviewDecoder()
        runCatching { unbindService(serviceConn) }
        super.onDestroy()
    }
}
