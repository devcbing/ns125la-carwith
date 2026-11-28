package com.ns125la.carwith.protocol

import android.net.Network
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Implements the EasyConnection/Carbit server stack:
 *  - Outbound handshake to dashboard:10930
 *  - Local TCP servers on 10922 (PXC), 10921 (RV Ctrl), 10920 (RV Data)
 */
class CarbitServer(
    private val scope: CoroutineScope,
    private val onNegotiatedSize: (width: Int, height: Int, fps: Int, bitRate: Int) -> Unit,
    private val onPeerConnected: () -> Unit = {},
    private val onStreamingChanged: (Boolean) -> Unit = {},
    private val onRequestKeyFrame: () -> Unit = {},
    private val onLog: (String) -> Unit
) {
    private data class EncodedFrame(
        val data: ByteArray,
        val timestampMs: Long,
        val isKeyFrame: Boolean
    )

    private val frameQueue = LinkedBlockingQueue<EncodedFrame>(MAX_QUEUE_FRAMES)
    private val activeDataSockets = mutableSetOf<Socket>()

    private var pxcServer: ServerSocket? = null
    private var rvCtrlServer: ServerSocket? = null
    private var rvDataServer: ServerSocket? = null
    private var jobs = mutableListOf<Job>()

    @Volatile
    var isStreaming = false
        private set

    @Volatile
    private var isMovieMode = false

    @Volatile
    private var awaitingKeyFrame = true

    private val overflowDropCount = AtomicInteger(0)

    @Volatile
    private var lastDropLogMs = 0L

    fun enqueueH264Frame(nalBytes: ByteArray, timestampMs: Long, isKeyFrame: Boolean) {
        if (!isStreaming) return

        if (awaitingKeyFrame) {
            if (!isKeyFrame) return
            awaitingKeyFrame = false
        }

        val frame = EncodedFrame(nalBytes, timestampMs, isKeyFrame)
        if (!frameQueue.offer(frame)) {
            val drops = overflowDropCount.incrementAndGet()
            frameQueue.clear()
            if (isKeyFrame) {
                // New frame is already an IDR keyframe; safe to restart reference chain immediately.
                frameQueue.offer(frame)
            } else {
                // Dropping P-frames breaks H.264 reference chain -> drop until next IDR and request one now.
                awaitingKeyFrame = true
                onRequestKeyFrame()
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastDropLogMs >= 3000L) {
                lastDropLogMs = now
                onLog("帧队列溢出丢帧 (累计=$drops)，已触发 IDR 关键帧恢复防花屏")
            }
        }
    }

    fun prepareForKeyFrame() {
        frameQueue.clear()
        awaitingKeyFrame = true
        onRequestKeyFrame()
    }

    fun clearFrameQueue() {
        frameQueue.clear()
        awaitingKeyFrame = true
    }

    fun start(
        localP2pAddr: InetAddress,
        dashboardIp: String = "192.168.13.1",
        p2pNetwork: Network? = null
    ) {
        stop()

        // 1. Start local listeners on 10922, 10921, 10920
        pxcServer = ServerSocket(RvProtocol.PORT_PXC_CTRL, 4, localP2pAddr)
        rvCtrlServer = ServerSocket(RvProtocol.PORT_RV_CTRL, 4, localP2pAddr)
        rvDataServer = ServerSocket(RvProtocol.PORT_RV_DATA, 4, localP2pAddr)
        onLog("Listening on ${localP2pAddr.hostAddress}: 10922 / 10921 / 10920")

        jobs += scope.launch(Dispatchers.IO) { acceptPxcLoop() }
        jobs += scope.launch(Dispatchers.IO) { acceptRvCtrlLoop() }
        jobs += scope.launch(Dispatchers.IO) { acceptRvDataLoop() }

        // 2. Connect to dashboard:10930 for pre-handshake
        jobs += scope.launch(Dispatchers.IO) {
            perform10930Handshake(dashboardIp, p2pNetwork)
        }
    }

    fun stop() {
        val wasStreaming = isStreaming
        isStreaming = false
        isMovieMode = false
        awaitingKeyFrame = true
        if (wasStreaming) onStreamingChanged(false)
        jobs.forEach { it.cancel() }
        jobs.clear()
        synchronized(activeDataSockets) {
            activeDataSockets.forEach { runCatching { it.close() } }
            activeDataSockets.clear()
        }
        runCatching { pxcServer?.close() }
        runCatching { rvCtrlServer?.close() }
        runCatching { rvDataServer?.close() }
        pxcServer = null
        rvCtrlServer = null
        rvDataServer = null
        frameQueue.clear()
    }

    private fun perform10930Handshake(dashboardIp: String, network: Network?) {
        try {
            val sock = Socket()
            network?.bindSocket(sock)
            sock.connect(InetSocketAddress(dashboardIp, RvProtocol.PORT_MDNS_HANDSHAKE), 3000)
            sock.soTimeout = 5000
            val json = JSONObject().apply {
                put("phoneType", "Android")
                put("packageName", "com.sundirohonda.app")
            }.toString()
            val req = CmdBaseHead(
                CmdBaseHead.CMD_MDNS_HANDSHAKE_REQ,
                json.toByteArray(StandardCharsets.UTF_8)
            )
            req.writeTo(sock.getOutputStream())
            val rly = CmdBaseHead.readFrom(sock.getInputStream())
            val rlyStr = String(rly.payload, StandardCharsets.UTF_8)
            onLog("10930 handshake OK: $rlyStr")
            onPeerConnected()
            sock.close()
        } catch (e: Exception) {
            onLog("10930 handshake error: ${e.message}")
            Log.e(TAG, "10930 handshake error", e)
        }
    }

    private fun CoroutineScope.acceptPxcLoop() {
        while (isActive) {
            val client = runCatching { pxcServer?.accept() }.getOrNull() ?: break
            launch(Dispatchers.IO) { handlePxcClient(client) }
        }
    }

    private fun handlePxcClient(sock: Socket) {
        onLog("PXC client connected: ${sock.inetAddress.hostAddress}")
        onPeerConnected()
        try {
            sock.tcpNoDelay = true
            val input = sock.getInputStream()
            val output = sock.getOutputStream()
            var isFirstPacket = true
            while (true) {
                val cmd = CmdBaseHead.readFrom(input)
                val hexCmd = "0x%08X".format(cmd.cmdType)
                val preview = if (cmd.payload.isNotEmpty() && cmd.payload[0] == '{'.code.toByte()) {
                    String(cmd.payload, StandardCharsets.UTF_8).take(160)
                } else {
                    "len=${cmd.payload.size}"
                }
                onLog("PXC recv $hexCmd ($preview)")

                if (isFirstPacket && cmd.cmdType != CmdBaseHead.CMD_HEARTBEAT && (cmd.cmdType and 0x0000FFFF) == 0) {
                    isFirstPacket = false
                    val ackCmd = cmd.cmdType + 1
                    CmdBaseHead(ackCmd).writeTo(output)
                    onLog("PXC connect ack 0x%08X".format(ackCmd))
                    continue
                }
                isFirstPacket = false

                when (cmd.cmdType) {
                    CmdBaseHead.CMD_HEARTBEAT -> {
                        CmdBaseHead(CmdBaseHead.CMD_HEARTBEAT + 1).writeTo(output)
                    }
                    0x00010010 -> { // ECP_C2P_CLIENT_INFO -> 0x00010011 with phone JSON + RSA HUID
                        val replyBytes = buildClientInfoReply(cmd.payload)
                        CmdBaseHead(0x00010011, replyBytes).writeTo(output)
                        onLog("PXC ack 0x00010011 (len=${replyBytes.size})")
                    }
                    CmdBaseHead.CMD_R2A_MIRROR_START -> {
                        onLog("PXC: MIRROR_START")
                    }
                    CmdBaseHead.CMD_R2A_MIRROR_STOP -> {
                        onLog("PXC: MIRROR_STOP")
                        isStreaming = false
                        onStreamingChanged(false)
                    }
                    CmdBaseHead.CMD_R2A_RVINFO -> {
                        onLog("PXC: RVINFO")
                    }
                    CmdBaseHead.CMD_R2A_SCREEN_TOUCH -> {
                        // No reply per ReceiveCmdProcessor.needReceiveReply
                    }
                    else -> {
                        if (needReceiveReply(cmd.cmdType)) {
                            val ackCmd = cmd.cmdType + 1
                            CmdBaseHead(ackCmd).writeTo(output)
                            onLog("PXC ack 0x%08X".format(ackCmd))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            onLog("PXC client closed: ${e.message}")
        } finally {
            runCatching { sock.close() }
        }
    }

    private fun CoroutineScope.acceptRvCtrlLoop() {
        while (isActive) {
            val client = runCatching { rvCtrlServer?.accept() }.getOrNull() ?: break
            launch(Dispatchers.IO) { handleRvCtrlClient(client) }
        }
    }

    private fun handleRvCtrlClient(sock: Socket) {
        onLog("RV Ctrl connected: ${sock.inetAddress.hostAddress}")
        onPeerConnected()
        try {
            sock.tcpNoDelay = true
            val input = sock.getInputStream()
            val output = sock.getOutputStream()
            var width = 800
            var height = 480
            var fps = 30
            var bitRate = 3_000_000

            while (true) {
                val req = RvProtocol.ReqBase.readFrom(input)
                val payload = if (req.cmdLength > 0) {
                    RvProtocol.readFully(input, req.cmdLength.toInt() and 0xFFFF)
                } else ByteArray(0)

                when (req.cmdType) {
                    RvProtocol.REQ_RV_CONFIG_CAPTURE -> {
                        val cfg = RvProtocol.ReqConfigCapture.parse(payload)
                        width = if (cfg.realDeviceWidth > 0) cfg.realDeviceWidth.toInt() else 800
                        height = if (cfg.realDeviceHeight > 0) cfg.realDeviceHeight.toInt() else 480
                        fps = if (cfg.wantFps in 10..60) cfg.wantFps else 30
                        bitRate = if (cfg.bitRate > 100_000) cfg.bitRate else 3_000_000
                        isMovieMode = false
                        onLog(
                            "RV ConfigCapture: ${width}x${height} @${fps}fps " +
                                "(rawWantFps=${cfg.wantFps}, br=$bitRate, extProto=${cfg.supportExtendProtocol})"
                        )
                        onNegotiatedSize(width, height, fps, bitRate)

                        val rly = RvProtocol.RlyConfigCapture(
                            encoder = RvProtocol.ENCODER_MEDIACODEC,
                            captureWidth = width.toShort(),
                            captureHeight = height.toShort(),
                            supportExtendProtocol = cfg.supportExtendProtocol
                        ).toByteArray()
                        output.write(RvProtocol.buildCtrlPacket(RvProtocol.RLY_RV_CONFIG_CAPTURE, req.cmdToken, rly))
                        output.flush()
                    }
                    RvProtocol.REQ_CONFIG_CAPTURE_EXTEND -> {
                        val reqStr = String(payload, StandardCharsets.UTF_8)
                        val reqJson = runCatching { JSONObject(reqStr) }.getOrNull()
                        val supportFunc = reqJson?.optInt("supportFunction", 0) ?: 0
                        isMovieMode = (supportFunc and 1) == 1
                        val replyObj = JSONObject().apply {
                            put("state", 0)
                            put("supportFunction", supportFunc)
                            if (reqJson?.has("viewAreaConfig") == true) {
                                put("viewAreaConfig", JSONObject().put("state", 0))
                            }
                        }
                        onLog("RV ConfigExtend: supportFunction=$supportFunc, movieMode=$isMovieMode, req=${reqStr.take(160)}")
                        val rlyJson = replyObj.toString().toByteArray(StandardCharsets.UTF_8)
                        output.write(RvProtocol.buildCtrlPacket(RvProtocol.RLY_CONFIG_CAPTURE_EXTEND, req.cmdToken, rlyJson))
                        output.flush()
                    }
                    RvProtocol.REQ_RV_DATA_START -> {
                        onLog("RV DataStart received -> streaming active (movieMode=$isMovieMode)")
                        overflowDropCount.set(0)
                        frameQueue.clear()
                        awaitingKeyFrame = true
                        isStreaming = true
                        onRequestKeyFrame()
                        onStreamingChanged(true)
                        output.write(RvProtocol.buildCtrlPacket(RvProtocol.RLY_RV_DATA_START, req.cmdToken))
                        output.flush()
                    }
                }
            }
        } catch (e: Exception) {
            onLog("RV Ctrl closed: ${e.message}")
        } finally {
            runCatching { sock.close() }
        }
    }

    private fun CoroutineScope.acceptRvDataLoop() {
        while (isActive) {
            val client = runCatching { rvDataServer?.accept() }.getOrNull() ?: break
            Thread({ handleRvDataClient(client) }, "RV-Data").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        }
    }

    private fun handleRvDataClient(sock: Socket) {
        runCatching { Process.setThreadPriority(-2) }
        synchronized(activeDataSockets) { activeDataSockets.add(sock) }
        val movieMode = isMovieMode
        onLog("RV Data connected: ${sock.inetAddress.hostAddress} (movieMode=$movieMode)")
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 9000
            if (movieMode) {
                runRvDataMovieMode(sock)
            } else {
                runRvDataNormalMode(sock)
            }
        } catch (e: Exception) {
            onLog("RV Data closed: ${e.message}")
        } finally {
            synchronized(activeDataSockets) { activeDataSockets.remove(sock) }
            runCatching { sock.close() }
        }
    }

    /**
     * NormalMode (supportFunction bit0 == 0):
     * Dashboard pulls each frame with 0x0072; server replies 4B LE size + pure H.264 (or INT_ZERO).
     */
    private fun runRvDataNormalMode(sock: Socket) {
        val input = sock.getInputStream()
        val output = sock.getOutputStream()
        while (true) {
            val req = RvProtocol.ReqBase.readFrom(input)
            if (req.cmdLength > 0) {
                RvProtocol.readFully(input, req.cmdLength.toInt() and 0xFFFF)
            }
            if (req.cmdType == RvProtocol.REQ_RV_DATA_NEXT) {
                val frame = frameQueue.poll(FRAME_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (frame != null) {
                    output.write(
                        RvProtocol.packH264Frame(
                            h264Bytes = frame.data,
                            timestampMs = frame.timestampMs,
                            includeTimestamp = false
                        )
                    )
                } else {
                    output.write(RvProtocol.INT_ZERO)
                }
                output.flush()
            }
        }
    }

    /**
     * MovieMode (supportFunction bit0 == 1):
     * Matches OEM dual-thread credit-window streaming:
     *  - Reader thread receives 0x0072 with extData(1) = ackFrames credit and wakes sender.
     *  - Sender thread continuously pushes (4B LE (size+8)) + H.264 + (8B LE elapsedRealtime)
     *    while credit > 0, eliminating per-frame RTT latency.
     */
    private fun runRvDataMovieMode(sock: Socket) {
        val input = sock.getInputStream()
        val output = sock.getOutputStream()
        val running = AtomicBoolean(true)
        val ackCredit = AtomicInteger(0)
        val creditLock = Object()

        val senderThread = Thread({
            runCatching { Process.setThreadPriority(-2) }
            try {
                while (running.get() && !sock.isClosed) {
                    if (ackCredit.get() <= 0) {
                        synchronized(creditLock) {
                            if (ackCredit.get() <= 0 && running.get()) {
                                creditLock.wait(150)
                            }
                        }
                        continue
                    }
                    val frame = frameQueue.poll(FRAME_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: continue
                    output.write(
                        RvProtocol.packH264Frame(
                            h264Bytes = frame.data,
                            timestampMs = frame.timestampMs,
                            includeTimestamp = true
                        )
                    )
                    output.flush()
                    ackCredit.decrementAndGet()
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onLog("RV Data movie sender closed: ${e.message}")
                    runCatching { sock.close() }
                }
            }
        }, "RV-Data-Sender").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }

        try {
            while (running.get() && !sock.isClosed) {
                val req = RvProtocol.ReqBase.readFrom(input)
                val extData = if (req.cmdLength > 0) {
                    RvProtocol.readFully(input, req.cmdLength.toInt() and 0xFFFF)
                } else {
                    ByteArray(0)
                }
                if (req.cmdType == RvProtocol.REQ_RV_DATA_NEXT) {
                    val parsedAck = RvProtocol.parseAckFrames(extData)
                    // Fallback to 1 credit if dashboard sends 0x0072 without extData ack count
                    ackCredit.set(if (parsedAck > 0) parsedAck else 1)
                    synchronized(creditLock) { creditLock.notifyAll() }
                }
            }
        } finally {
            running.set(false)
            synchronized(creditLock) { creditLock.notifyAll() }
            runCatching { senderThread.join(300) }
        }
    }

    private fun buildClientInfoReply(reqPayload: ByteArray): ByteArray {
        val reqJson = runCatching {
            JSONObject(String(reqPayload, StandardCharsets.UTF_8))
        }.getOrNull()
        val huid = reqJson?.optString("HUID", "").orEmpty()
        val supportFunc = reqJson?.optInt("supportFunction", 0) ?: 0
        val reply = JSONObject().apply {
            put("pxcVersion", "1.0.2")
            put("phoneUUID", "ns125la-carwith-001")
            put("phoneBrand", Build.BRAND ?: "Xiaomi")
            put("phoneModel", Build.MODEL ?: "2211133C")
            put("phoneOsVersion", Build.VERSION.SDK_INT.toString())
            put("phoneOs", "Android")
            put("package", "com.sundirohonda.app")
            put("versionCode", 100)
            put("token", 0)
            put("pubkey", RsaHuidHelper.publicKeyBase64)
            put("encryptedHUID", RsaHuidHelper.encryptHuid(huid))
            put("bluetoothName", "")
            put("supportH264IFrame", true)
            put("supportFunction", supportFunc)
            put("supportFunctionEx", 0)
            put("appVersionFingerPrint", "1.0.0")
        }
        return reply.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun needReceiveReply(cmdType: Int): Boolean {
        return when (cmdType) {
            0x00040010,
            0x00030020,
            0x00030030,
            0x00030040,
            0x000102B0 -> false
            else -> (cmdType and 0xFF000000.toInt()) != 0x60000000
        }
    }

    companion object {
        private const val TAG = "CarbitServer"
        private const val MAX_QUEUE_FRAMES = 3
        private const val FRAME_POLL_TIMEOUT_MS = 15L
    }
}
