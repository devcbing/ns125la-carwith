package com.ns125la.carwith.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ns125la.carwith.display.VirtualDisplayManager
import com.ns125la.carwith.encoder.H264SurfaceEncoder
import com.ns125la.carwith.network.P2pConnectionManager
import com.ns125la.carwith.protocol.CarbitServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.InetAddress

class CastingForegroundService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): CastingForegroundService = this@CastingForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var p2pManager: P2pConnectionManager
    private lateinit var displayManager: VirtualDisplayManager
    private var encoder: H264SurfaceEncoder? = null
    private var server: CarbitServer? = null

    var logListener: ((String) -> Unit)? = null
    var framePreviewListener: ((ByteArray) -> Unit)? = null
    var currentWidth: Int = 800
        private set
    var currentHeight: Int = 480
        private set

    override fun onCreate() {
        super.onCreate()
        p2pManager = P2pConnectionManager(this, ::emitLog)
        displayManager = VirtualDisplayManager(this)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("NS125LA CarWith 待命中"))
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun startCasting(
        dashboardIp: String = "192.168.13.1",
        ssid: String = "",
        passphrase: String = ""
    ) {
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
                    startServerAndEncoder(localAddr, targetIp, network)
                },
                onFailed = { err ->
                    emitLog(err)
                }
            )
            return
        }

        emitLog("未检测到 p2p 网卡 IP 且未填写热点 SSID，回退监听 0.0.0.0")
        startServerAndEncoder(InetAddress.getByName("0.0.0.0"), dashboardIp, p2pManager.findWifiOrP2pNetwork())
    }

    private fun startServerAndEncoder(
        localAddr: InetAddress,
        dashboardIp: String,
        p2pNet: android.net.Network?
    ) {
        // Pre-create default 800x480 VirtualDisplay + Encoder so Amap can be launched immediately
        if (displayManager.displayId <= 0) {
            serviceScope.launchMainEncoder(800, 480, 30, 3_000_000)
        }

        server?.stop()
        server = CarbitServer(
            scope = serviceScope,
            onNegotiatedSize = { width, height, fps, bitRate ->
                serviceScope.launchMainEncoder(width, height, fps, bitRate)
            },
            onLog = ::emitLog
        ).apply {
            start(localAddr, dashboardIp, p2pNet)
        }
    }

    private fun CoroutineScope.launchMainEncoder(
        width: Int,
        height: Int,
        fps: Int,
        bitRate: Int
    ) {
        currentWidth = width
        currentHeight = height
        encoder?.stop()
        val enc = H264SurfaceEncoder(width, height, fps, bitRate) { nal, ts ->
            server?.enqueueH264Frame(nal, ts)
            framePreviewListener?.invoke(nal)
        }
        enc.start()
        val surface = enc.inputSurface ?: return
        val dispId = displayManager.createDisplay(width, height, 160, surface)
        encoder = enc
        emitLog("VirtualDisplay 已创建 (id=$dispId, ${width}x${height}@${fps}fps)")
    }

    fun injectTap(x: Float, y: Float) {
        Thread { displayManager.injectTap(x, y) }.start()
    }

    fun injectSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        Thread { displayManager.injectSwipe(x1, y1, x2, y2) }.start()
    }

    fun launchAmapOnVirtualDisplay(): Boolean {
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
        emitLog("投屏服务已停止")
    }

    private fun emitLog(msg: String) {
        logListener?.invoke(msg)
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NS125LA CarWith")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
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
    }
}
