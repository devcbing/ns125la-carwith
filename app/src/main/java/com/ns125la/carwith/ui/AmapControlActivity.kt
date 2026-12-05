package com.ns125la.carwith.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.ns125la.carwith.databinding.ActivityAmapControlBinding
import com.ns125la.carwith.service.CastingForegroundService
import kotlin.math.hypot

/**
 * Full-screen portrait interaction sub-page for operating Amap (searching, route selection,
 * typing) at native phone aspect ratio.
 *
 * While open, any active dashboard cast automatically switches to the animated standby screen;
 * closing this page switches VirtualDisplay back to landscape and resumes casting.
 */
class AmapControlActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAmapControlBinding
    private var castService: CastingForegroundService? = null
    private var previewSurface: Surface? = null
    private var enteredPortrait = false
    private var exitedPortrait = false
    private var downX = 0f
    private var downY = 0f

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as CastingForegroundService.LocalBinder
            val svc = binder.getService()
            castService = svc
            svc.stateListener = { connState, mirrorMode ->
                runOnUiThread { renderStatus(connState, mirrorMode) }
            }
            enterPortraitIfReady()
            svc.setPreviewSurface(previewSurface)
            if (!svc.isVirtualDisplayActive && svc.isShizukuReady()) {
                svc.launchAmapOnVirtualDisplay()
            }
            renderStatus(svc.connectionState, svc.mirrorMode)
            updatePlaceholder()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            castService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAmapControlBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClicks()
        setupSurfaceAndTouch()

        val svcIntent = Intent(this, CastingForegroundService::class.java)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)
    }

    private fun setupClicks() {
        binding.btnBackToMain.setOnClickListener {
            finish()
        }
        binding.btnAmapBack.setOnClickListener {
            castService?.injectBackKey()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSurfaceAndTouch() {
        binding.surfaceAmapPortrait.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            enterPortraitIfReady()
        }

        binding.surfaceAmapPortrait.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                previewSurface = holder.surface
                castService?.setPreviewSurface(holder.surface)
                enterPortraitIfReady()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                previewSurface = holder.surface
                castService?.setPreviewSurface(holder.surface)
                enterPortraitIfReady()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                previewSurface = null
                castService?.setPreviewSurface(null)
            }
        })

        binding.surfaceAmapPortrait.setOnTouchListener { v, event ->
            val svc = castService ?: return@setOnTouchListener false
            if (!svc.isVirtualDisplayActive) return@setOnTouchListener false
            val vw = v.width.toFloat().coerceAtLeast(1f)
            val vh = v.height.toFloat().coerceAtLeast(1f)

            if (svc.injectMotionEvent(event, vw, vh)) {
                return@setOnTouchListener true
            }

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

    private fun enterPortraitIfReady() {
        val svc = castService ?: return
        val w = binding.surfaceAmapPortrait.width
        val h = binding.surfaceAmapPortrait.height
        if (w <= 0 || h <= 0) return
        if (!enteredPortrait) {
            enteredPortrait = true
            svc.enterPortraitControl(w, h)
            updatePlaceholder()
        }
    }

    private fun renderStatus(
        connState: CastingForegroundService.ConnectionState,
        mirrorMode: CastingForegroundService.MirrorMode
    ) {
        val willAutoResume = connState == CastingForegroundService.ConnectionState.CONNECTED &&
            mirrorMode == CastingForegroundService.MirrorMode.CASTING
        binding.btnBackToMain.text = if (willAutoResume) "完成并恢复投屏" else "返回主页"
        binding.tvPortraitStatus.text = when {
            willAutoResume -> "车机屏保中 · 退出自动切回横屏投屏"
            connState == CastingForegroundService.ConnectionState.CONNECTED -> "车机已连接（屏保待机）· 竖屏选点中"
            connState == CastingForegroundService.ConnectionState.CONNECTING -> "车机连接中 · 竖屏选点中"
            else -> "竖屏操作高德 · 退出切回横屏预览"
        }
    }

    private fun updatePlaceholder() {
        val active = castService?.isVirtualDisplayActive == true
        binding.layoutPortraitPlaceholder.visibility = if (active) View.GONE else View.VISIBLE
    }

    private fun ensureExitPortrait() {
        if (exitedPortrait) return
        exitedPortrait = true
        castService?.let { svc ->
            svc.setPreviewSurface(null)
            svc.exitPortraitControl()
        }
    }

    override fun finish() {
        ensureExitPortrait()
        super.finish()
    }

    override fun onDestroy() {
        ensureExitPortrait()
        runCatching { unbindService(serviceConn) }
        super.onDestroy()
    }
}
