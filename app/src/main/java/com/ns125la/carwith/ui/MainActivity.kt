package com.ns125la.carwith.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.SurfaceHolder
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ns125la.carwith.databinding.ActivityMainBinding
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.encoder.H264PreviewDecoder
import com.ns125la.carwith.service.CastingForegroundService
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var castService: CastingForegroundService? = null
    private lateinit var displayHelper: VirtualDisplayManager
    private var previewDecoder: H264PreviewDecoder? = null
    private var downX = 0f
    private var downY = 0f

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        appendLog("权限结果: $results")
    }

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as CastingForegroundService.LocalBinder
            castService = binder.getService().apply {
                logListener = { msg -> runOnUiThread { appendLog(msg) } }
                framePreviewListener = { nal -> previewDecoder?.submitFrame(nal) }
            }
            appendLog("前台投屏服务已绑定")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            castService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        displayHelper = VirtualDisplayManager(this)

        requestNeededPermissions()
        val svcIntent = Intent(this, CastingForegroundService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)

        binding.btnShizuku.setOnClickListener {
            if (displayHelper.isShizukuReady()) {
                appendLog("Shizuku 已就绪且已授权")
            } else {
                displayHelper.requestShizukuPermission()
                appendLog("已请求 Shizuku 授权")
            }
        }

        binding.btnStartCast.setOnClickListener {
            val ip = binding.etDashboardIp.text?.toString()?.trim().orEmpty().ifEmpty { "192.168.13.1" }
            val ssid = binding.etSsid.text?.toString()?.trim().orEmpty()
            val pwd = binding.etPassphrase.text?.toString()?.trim().orEmpty()
            castService?.startCasting(ip, ssid, pwd)
        }

        binding.btnLaunchAmap.setOnClickListener {
            castService?.launchAmapOnVirtualDisplay()
        }

        binding.btnStopCast.setOnClickListener {
            castService?.stopCasting()
        }

        setupPreviewAndTouch()
    }

    private fun setupPreviewAndTouch() {
        binding.surfacePreview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val w = castService?.currentWidth ?: 800
                val h = castService?.currentHeight ?: 480
                previewDecoder = H264PreviewDecoder(w, h, holder.surface).apply { start() }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                previewDecoder?.stop()
                previewDecoder = null
            }
        })

        binding.surfacePreview.setOnTouchListener { v, event ->
            val svc = castService ?: return@setOnTouchListener false
            val vw = v.width.toFloat().coerceAtLeast(1f)
            val vh = v.height.toFloat().coerceAtLeast(1f)
            val tx = (event.x / vw) * svc.currentWidth
            val ty = (event.y / vh) * svc.currentHeight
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

    private fun appendLog(line: String) {
        binding.tvLog.append("$line\n")
    }

    override fun onDestroy() {
        runCatching { unbindService(serviceConn) }
        super.onDestroy()
    }
}
