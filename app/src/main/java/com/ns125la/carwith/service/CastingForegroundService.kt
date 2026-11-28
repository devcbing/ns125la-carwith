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
import com.ns125la.carwith.encoder.GlSurfaceScaler
import com.ns125la.carwith.encoder.H264SurfaceEncoder
import com.ns125la.carwith.network.P2pConnectionManager
import com.ns125la.carwith.protocol.CarbitServer
import com.ns125la.carwith.ui.MainActivity
import android.view.Surface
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
        STREAMING,
        ERROR
    }

    inner class LocalBinder : Binder() {
        fun getService(): CastingForegroundService = this@CastingForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var p2pManager: P2pConnectionManager
    private lateinit var displayManager: VirtualDisplayManager
    private var surfaceScaler: GlSurfaceScaler? = null
    private var previewSurface: Surface? = null
    private var encoder: H264SurfaceEncoder? = null
    private var server: CarbitServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var persistentLogger: PersistentLogger? = null

    private val logListeners = mutableSetOf<(String) -> Unit>()
    var stateListener: ((CastState) -> Unit)? = null
    var errorListener: ((String) -> Unit)? = null
    var displaySizeListener: ((width: Int, height: Int, isPortrait: Boolean) -> Unit)? = null

    var castState: CastState = CastState.IDLE
        private set

    // Base landscape size negotiated with dashboard (defaults to 800x480)
    private var baseLandscapeWidth: Int = 800
    private var baseLandscapeHeight: Int = 480
    private var currentFps: Int = 30
    private var currentBitRate: Int = 3_000_000

    var isPortraitMode: Boolean = true
        private set

    var currentWidth: Int = PORTRAIT_WIDTH
        private set

    var currentHeight: Int = PORTRAIT_HEIGHT
        private set

    val isVirtualDisplayActive: Boolean
        get() = displayManager.displayId > 0

    override fun onCreate() {
        super.onCreate()
        persistentLogger = PersistentLogger(this).also { logger ->
            val recent = logger.readRecentLines(MAX_LOG_LINES)
            synchronized(logLock) {
                logBuffer.clear()
                recent.forEach { logBuffer.addLast(it) }
            }
        }
        p2pManager = P2pConnectionManager(this, ::emitLog)
        displayManager = VirtualDisplayManager(this)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("待命中 · 准备连接 NS125LA"))
        emitLog("--- 服务启动 (日志目录: ${getLogDirectoryPath()}) ---")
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
        persistentLogger?.clearTodayLog()
    }

    fun getLogDirectoryPath(): String {
        return persistentLogger?.logDirectoryPath ?: ""
    }

    fun appendExternalLog(msg: String) {
        emitLog(msg)
    }

    fun setPreviewSurface(surface: Surface?) {
        previewSurface = surface
        surfaceScaler?.setPreviewSurface(surface)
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
                        if (castState == CastState.CONNECTING || castState == CastState.READY) {
                            startServerAndEncoder(localAddr, targetIp, network)
                        }
                    }
                },
                onFailed = { err ->
                    emitLog(err)
                    serviceScope.launch {
                        if (castState != CastState.IDLE) {
                            failCastingWithNotice("未连接到车机热点，可手动重试")
                        }
                    }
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

    private fun failCastingWithNotice(message: String) {
        server?.stop()
        server = null
        p2pManager.disconnectDirectAp()
        releaseWakeLock()
        updateState(CastState.ERROR)
        errorListener?.invoke(message)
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
            onPeerConnected = {
                serviceScope.launch {
                    emitLog("已发现并连接车辆设备")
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
            onRequestKeyFrame = {
                requestImmediateKeyFrame()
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
        if (portrait) {
            // Native phone-grade HD portrait (960x1840 @ 400dpi -> 384x736dp)
            return PORTRAIT_WIDTH to PORTRAIT_HEIGHT
        }
        // Render landscape at 2x dashboard resolution (1600x960 @ 400dpi -> 640x384dp)
        // so DPI stays identical across portrait/landscape, then GPU-downsample 2x SSAA to 800x480.
        val longSide = maxOf(baseW, baseH) * LANDSCAPE_RENDER_SCALE
        val shortSide = minOf(baseW, baseH) * LANDSCAPE_RENDER_SCALE
        return longSide to shortSide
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
        val effectiveDpi = UNIFIED_DPI

        val scaler = surfaceScaler ?: GlSurfaceScaler(width, height).also {
            surfaceScaler = it
            it.setPreviewSurface(previewSurface)
        }
        scaler.updateInputSize(width, height)
        scaler.setTargetEncoderFps(fps)
        val scalerInputSurface = scaler.inputSurface ?: return

        val oldEncoder = encoder
        if (!isPortraitMode) {
            val encW = maxOf(baseLandscapeWidth, baseLandscapeHeight)
            val encH = minOf(baseLandscapeWidth, baseLandscapeHeight)
            val enc = H264SurfaceEncoder(encW, encH, fps, bitRate) { nal, ts, isKeyFrame ->
                if (!isPortraitMode) {
                    server?.enqueueH264Frame(nal, ts, isKeyFrame)
                }
            }
            enc.start()
            val encSurface = enc.inputSurface
            if (encSurface != null) {
                scaler.setEncoderSurface(encSurface)
                encoder = enc
                server?.prepareForKeyFrame()
            } else {
                enc.stop()
                scaler.setEncoderSurface(null)
                encoder = null
            }
        } else {
            scaler.setEncoderSurface(null)
            encoder = null
        }

        val dispId = if (keepDisplay && displayManager.displayId > 0) {
            displayManager.resizeOrCreateDisplay(width, height, effectiveDpi, scalerInputSurface)
        } else {
            displayManager.createDisplay(width, height, effectiveDpi, scalerInputSurface)
        }
        // Stop old encoder only after GlSurfaceScaler has detached its EGLSurface
        oldEncoder?.stop()

        emitLog("VirtualDisplay 就绪 (id=$dispId, ${width}x${height}@${fps}fps, dpi=$effectiveDpi)")
        displaySizeListener?.invoke(currentWidth, currentHeight, isPortraitMode)
    }

    fun injectMotionEvent(event: android.view.MotionEvent, viewWidth: Float, viewHeight: Float): Boolean {
        return displayManager.injectMotionEvent(event, viewWidth, viewHeight, currentWidth, currentHeight)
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

    fun isShizukuReady(): Boolean = displayManager.isShizukuReady()

    /**
     * Stops dashboard connection and video streaming while keeping the local VirtualDisplay
     * and Amap preview alive so the user can manually cancel/retry without losing routes.
     */
    fun stopCasting(releaseDisplay: Boolean = false, blocking: Boolean = false) {
        server?.stop()
        server = null
        surfaceScaler?.setEncoderSurface(null)
        encoder?.stop()
        encoder = null
        p2pManager.disconnectDirectAp()
        releaseWakeLock()
        if (releaseDisplay) {
            displayManager.release(blocking = blocking)
            surfaceScaler?.release()
            surfaceScaler = null
        }
        updateState(CastState.IDLE)
        emitLog(if (releaseDisplay) "投屏服务与虚拟屏已停止" else "已手动停止投屏连接")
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
            CastState.CONNECTING -> "正在搜索并连接车机…"
            CastState.READY -> "协议服务运行中 · 等待仪表拉流"
            CastState.STREAMING -> "正在向 NS125LA 仪表投屏导航"
            CastState.ERROR -> "未找到车辆设备 · 请启动车辆后重试"
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(notifText))
        }
        serviceScope.launch {
            stateListener?.invoke(newState)
        }
    }

    private fun requestImmediateKeyFrame() {
        encoder?.requestSyncFrame()
        surfaceScaler?.requestRedrawToEncoder()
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
        persistentLogger?.appendLine(entry)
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        // If user swipes the app away while not actively casting, clean up the
        // pre-created VirtualDisplay synchronously so Amap does not jump to main screen.
        if (castState == CastState.IDLE || castState == CastState.ERROR) {
            stopCasting(releaseDisplay = true, blocking = true)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopCasting(releaseDisplay = true, blocking = true)
        persistentLogger?.close()
        persistentLogger = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "ns125la_cast"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_LOG_LINES = 500
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L

        private const val PORTRAIT_WIDTH = 960
        private const val PORTRAIT_HEIGHT = 1840
        private const val LANDSCAPE_RENDER_SCALE = 2
        // Must stay identical across portrait/landscape so VirtualDisplay.resize()
        // never triggers CONFIG_DENSITY (which recreates Amap's Activity and aborts navigation).
        private const val UNIFIED_DPI = 400
    }
}
