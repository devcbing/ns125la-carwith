package com.ns125la.carwith.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.ns125la.carwith.R
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.encoder.H264SurfaceEncoder
import com.ns125la.carwith.network.P2pConnectionManager
import com.ns125la.carwith.protocol.CarbitServer
import com.ns125la.carwith.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CastingForegroundService : Service() {

    enum class CastState {
        IDLE,
        CONNECTING,
        READY,
        STREAMING
    }

    inner class LocalBinder : Binder() {
        fun getService(): CastingForegroundService = this@CastingForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var p2pManager: P2pConnectionManager
    private lateinit var displayManager: VirtualDisplayManager
    private var encoder: H264SurfaceEncoder? = null
    private var server: CarbitServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val logListeners = mutableSetOf<(String) -> Unit>()
    var framePreviewListener: ((ByteArray) -> Unit)? = null
    var stateListener: ((CastState) -> Unit)? = null
    var displaySizeListener: ((width: Int, height: Int, isPortrait: Boolean) -> Unit)? = null

    var castState: CastState = CastState.IDLE
        private set

    // Base landscape size negotiated with dashboard (defaults to 800x480)
    private var baseLandscapeWidth: Int = 800
    private var baseLandscapeHeight: Int = 480
    private var currentFps: Int = 30
    private var currentBitRate: Int = 3_000_000

    var isPortraitMode: Boolean = false
        private set

    var currentWidth: Int = 800
        private set

    var currentHeight: Int = 480
        private set

    val isVirtualDisplayActive: Boolean
        get() = displayManager.displayId > 0

    override fun onCreate() {
        super.onCreate()
        p2pManager = P2pConnectionManager(this, ::emitLog)
        displayManager = VirtualDisplayManager(this)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("待命中 · 准备连接 NS125LA"))
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun addLogListener(listener: (String) -> Unit) {
        synchronized(logLock) {
            logListeners.add(listener)
        }
    }

    fun removeLogListener(listener: (String) -> Unit) {
        synchronized(logLock) {
            logListeners.remove(listener)
        }
    }

    fun getLogSnapshot(): String {
        synchronized(logLock) {
            return logBuffer.joinToString("\n")
        }
    }

    fun clearLogs() {
        synchronized(logLock) {
            logBuffer.clear()
        }
    }

    fun appendExternalLog(msg: String) {
        emitLog(msg)
    }

    fun startCasting(
        dashboardIp: String = "192.168.13.1",
        ssid: String = "",
        passphrase: String = ""
    ) {
        if (isPortraitMode) {
            setOrientation(false)
        }
        acquireWakeLock()
        updateState(CastState.CONNECTING)

        val existingAddr = p2pManager.findLocalP2pAddress()
        if (existingAddr != null) {
            val p2pNet = p2pManager.findWifiOrP2pNetwork()
            startServerAndEncoder(existingAddr, dashboardIp, p2pNet)
            return
        }

        if (ssid.isNotBlank() && passphrase.isNotBlank()) {
            p2pManager.connectToDirectAp(
                ssid = ssid,
                passphrase = passphrase,
                onConnected = { network, localAddr, gwIp ->
                    val targetIp = dashboardIp.ifBlank { gwIp }
                    serviceScope.launch {
                        startServerAndEncoder(localAddr, targetIp, network)
                    }
                },
                onFailed = { err ->
                    emitLog(err)
                    releaseWakeLock()
                    updateState(CastState.IDLE)
                }
            )
            return
        }

        emitLog("未检测到 p2p 网卡 IP 且未填写热点 SSID，回退监听 0.0.0.0")
        startServerAndEncoder(
            InetAddress.getByName("0.0.0.0"),
            dashboardIp,
            p2pManager.findWifiOrP2pNetwork()
        )
    }

    private fun startServerAndEncoder(
        localAddr: InetAddress,
        dashboardIp: String,
        p2pNet: android.net.Network?
    ) {
        val (targetW, targetH) = computeTargetSize(baseLandscapeWidth, baseLandscapeHeight, isPortraitMode)
        if (displayManager.displayId <= 0) {
            reconfigureEncoderAndDisplay(targetW, targetH, currentFps, currentBitRate, keepDisplay = false)
        }

        server?.stop()
        server = CarbitServer(
            scope = serviceScope,
            onNegotiatedSize = { width, height, fps, bitRate ->
                serviceScope.launch {
                    baseLandscapeWidth = maxOf(width, height)
                    baseLandscapeHeight = minOf(width, height)
                    currentFps = fps
                    currentBitRate = bitRate
                    val (w, h) = computeTargetSize(baseLandscapeWidth, baseLandscapeHeight, isPortraitMode)
                    reconfigureEncoderAndDisplay(w, h, fps, bitRate, keepDisplay = true)
                }
            },
            onStreamingChanged = { streaming ->
                serviceScope.launch {
                    if (streaming) {
                        updateState(CastState.STREAMING)
                    } else if (server != null) {
                        updateState(CastState.READY)
                    }
                }
            },
            onLog = ::emitLog
        ).apply {
            start(localAddr, dashboardIp, p2pNet)
        }
        updateState(CastState.READY)
    }

    /**
     * Toggles the virtual display between landscape (e.g. 800x480 for dashboard)
     * and portrait (e.g. 480x800 for easy phone touch operation of Amap) without killing Amap.
     */
    fun toggleOrientation(): Boolean {
        setOrientation(!isPortraitMode)
        return isPortraitMode
    }

    fun setOrientation(portrait: Boolean) {
        if (isPortraitMode == portrait && displayManager.displayId > 0) return
        isPortraitMode = portrait
        val (targetW, targetH) = computeTargetSize(baseLandscapeWidth, baseLandscapeHeight, isPortraitMode)
        currentWidth = targetW
        currentHeight = targetH

        val label = if (isPortraitMode) "竖屏" else "横屏"
        if (isPortraitMode) {
            // Pause pushing portrait frames to dashboard to prevent decoder glitch;
            // CarbitServer replies INT_ZERO to keep the connection alive on the last landscape frame.
            server?.clearFrameQueue()
        }
        if (displayManager.displayId > 0) {
            reconfigureEncoderAndDisplay(targetW, targetH, currentFps, currentBitRate, keepDisplay = true)
            val suffix = if (isPortraitMode) "（仪表暂停推流防花屏）" else "（已恢复仪表推流）"
            emitLog("已切换虚拟屏方向 -> $label (${targetW}x${targetH})$suffix")
        } else {
            emitLog("已预设虚拟屏方向 -> $label (${targetW}x${targetH})")
            displaySizeListener?.invoke(currentWidth, currentHeight, isPortraitMode)
        }
    }

    fun resetVirtualDisplay() {
        val (targetW, targetH) = computeTargetSize(baseLandscapeWidth, baseLandscapeHeight, isPortraitMode)
        reconfigureEncoderAndDisplay(targetW, targetH, currentFps, currentBitRate, keepDisplay = false)
        emitLog("已强制重建虚拟屏 (${targetW}x${targetH})")
    }

    private fun computeTargetSize(baseW: Int, baseH: Int, portrait: Boolean): Pair<Int, Int> {
        val longSide = maxOf(baseW, baseH)
        val shortSide = minOf(baseW, baseH)
        return if (portrait) shortSide to longSide else longSide to shortSide
    }

    private fun reconfigureEncoderAndDisplay(
        width: Int,
        height: Int,
        fps: Int,
        bitRate: Int,
        keepDisplay: Boolean
    ) {
        currentWidth = width
        currentHeight = height
        val oldEncoder = encoder
        val enc = H264SurfaceEncoder(width, height, fps, bitRate) { nal, ts ->
            if (!isPortraitMode) {
                server?.enqueueH264Frame(nal, ts)
            }
            framePreviewListener?.invoke(nal)
        }
        enc.start()
        val surface = enc.inputSurface
        if (surface == null) {
            enc.stop()
            return
        }

        val dispId = if (keepDisplay && displayManager.displayId > 0) {
            displayManager.resizeOrCreateDisplay(width, height, 160, surface)
        } else {
            displayManager.createDisplay(width, height, 160, surface)
        }
        encoder = enc
        // Stop old encoder after swapping VirtualDisplay surface so there is no dead surface glitch
        oldEncoder?.stop()

        emitLog("VirtualDisplay 就绪 (id=$dispId, ${width}x${height}@${fps}fps)")
        displaySizeListener?.invoke(currentWidth, currentHeight, isPortraitMode)
    }

    fun injectTap(x: Float, y: Float) {
        Thread { displayManager.injectTap(x, y) }.start()
    }

    fun injectSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        Thread { displayManager.injectSwipe(x1, y1, x2, y2) }.start()
    }

    fun injectBackKey() {
        Thread { displayManager.injectBackKey() }.start()
    }

    fun launchAmapOnVirtualDisplay(): Boolean {
        if (displayManager.displayId <= 0) {
            val (targetW, targetH) = computeTargetSize(baseLandscapeWidth, baseLandscapeHeight, isPortraitMode)
            reconfigureEncoderAndDisplay(targetW, targetH, currentFps, currentBitRate, keepDisplay = false)
        }
        val ok = displayManager.launchAppOnVirtualDisplay("com.autonavi.minimap")
        emitLog(if (ok) "已在虚拟屏启动高德地图" else "启动高德失败（请确认已安装高德并授权 Shizuku）")
        return ok
    }

    fun stopCasting() {
        server?.stop()
        server = null
        encoder?.stop()
        encoder = null
        displayManager.release()
        p2pManager.disconnectDirectAp()
        releaseWakeLock()
        updateState(CastState.IDLE)
        emitLog("投屏服务已停止")
    }

    private fun acquireWakeLock() {
        runCatching {
            val existing = wakeLock
            if (existing != null && existing.isHeld) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NS125LA:CastWakeLock").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
            emitLog("已开启后台 CPU 防休眠锁 (WakeLock)")
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
            wakeLock = null
        }
    }

    private fun updateState(newState: CastState) {
        castState = newState
        val notifText = when (newState) {
            CastState.IDLE -> "待命中 · 准备连接 NS125LA"
            CastState.CONNECTING -> "正在直连车机热点…"
            CastState.READY -> "协议服务运行中 · 等待仪表拉流"
            CastState.STREAMING -> "正在向 NS125LA 仪表投屏导航"
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(notifText))
        }
        serviceScope.launch {
            stateListener?.invoke(newState)
        }
    }

    private fun emitLog(msg: String) {
        val entry = "[${timeFormat.format(Date())}] $msg"
        val snapshotListeners: List<(String) -> Unit>
        synchronized(logLock) {
            if (logBuffer.size >= MAX_LOG_LINES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(entry)
            snapshotListeners = logListeners.toList()
        }
        snapshotListeners.forEach { it.invoke(entry) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "NS125LA 投屏服务",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NS125LA CarWith")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_cast)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopCasting()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "ns125la_cast"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_LOG_LINES = 500
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L
    }
}
