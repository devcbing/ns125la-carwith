package com.ns125la.carwith.encoder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-copy MediaCodec H.264 encoder fed directly from a VirtualDisplay Surface.
 * Prepends cached SPS/PPS before IDR keyframes so the dashboard decoder can lock on anytime.
 */
class H264SurfaceEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int = 30,
    private val bitRate: Int = 3_000_000,
    private val onLog: (String) -> Unit = {},
    private val onEncodedFrame: (data: ByteArray, timestampMs: Long, isKeyFrame: Boolean) -> Unit
) {
    private var codec: MediaCodec? = null
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var csd0: ByteArray? = null

    var inputSurface: Surface? = null
        private set

    fun start() {
        if (running.getAndSet(true)) return

        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val codecName = runCatching { enc.name }.getOrDefault("unknown")
        val tiers = listOf(
            "full_cbr_ll_lat1" to buildFormat(profile = true, cbr = true, lowLatency = true, latencyFrames = 1, vendorQti = true),
            "full_cbr_ll" to buildFormat(profile = true, cbr = true, lowLatency = true, latencyFrames = 0, vendorQti = true),
            "baseline_ll" to buildFormat(profile = true, cbr = false, lowLatency = true, latencyFrames = 0, vendorQti = false),
            "baseline_only" to buildFormat(profile = true, cbr = false, lowLatency = false, latencyFrames = 0, vendorQti = false),
            "basic" to buildFormat(profile = false, cbr = false, lowLatency = false, latencyFrames = 0, vendorQti = false)
        )
        var configuredTier = "none"
        var lastError: Throwable? = null
        for ((tierName, fmt) in tiers) {
            try {
                enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                configuredTier = tierName
                lastError = null
                break
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "MediaCodec tier=$tierName rejected on $codecName: ${t.message}")
                runCatching { enc.reset() }
            }
        }
        if (lastError != null) {
            running.set(false)
            runCatching { enc.release() }
            throw lastError
        }

        inputSurface = enc.createInputSurface()
        enc.start()
        codec = enc
        onLog(
            "H264编码器就绪: codec=$codecName tier=$configuredTier " +
                "${width}x${height}@${fps}fps br=${bitRate / 1000}kbps iFrame=1s repeatFrame=off"
        )

        workerThread = Thread(::drainLoop, "H264EncoderDrain").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun buildFormat(
        profile: Boolean,
        cbr: Boolean,
        lowLatency: Boolean,
        latencyFrames: Int,
        vendorQti: Boolean
    ): MediaFormat {
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (profile) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }
            if (lowLatency) {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }
            if (latencyFrames > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_LATENCY, latencyFrames)
            }
            if (cbr) {
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                )
            }
            if (vendorQti) {
                setInteger("vendor.qti-ext-enc-low-latency.enable", 1)
            }
        }
    }

    /**
     * Forces the hardware encoder to emit an IDR sync frame on the next input frame.
     */
    fun requestSyncFrame() {
        val enc = codec ?: return
        if (!running.get()) return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            enc.setParameters(params)
        }
    }

    private fun drainLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        val info = MediaCodec.BufferInfo()
        val enc = codec ?: return
        while (running.get()) {
            val outIdx = try {
                enc.dequeueOutputBuffer(info, 15_000)
            } catch (_: Throwable) {
                break
            }
            if (outIdx >= 0) {
                val buf = enc.getOutputBuffer(outIdx)
                if (buf != null && info.size > 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buf.get(data)

                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isKeyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    val tsMs = SystemClock.elapsedRealtime()
                    if (isConfig) {
                        csd0 = data
                        onLog("H264编码器输出 CSD (SPS/PPS): ${data.size}B")
                    } else if (isKeyFrame && csd0 != null) {
                        onEncodedFrame(csd0!! + data, tsMs, true)
                    } else {
                        onEncodedFrame(data, tsMs, isKeyFrame)
                    }
                }
                enc.releaseOutputBuffer(outIdx, false)
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                runCatching { onLog("H264输出格式: ${enc.outputFormat}") }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { workerThread?.join(500) }
        workerThread = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }

    companion object {
        private const val TAG = "H264SurfaceEncoder"
    }
}
