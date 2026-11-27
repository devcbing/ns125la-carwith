package com.ns125la.carwith.encoder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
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
    private val onEncodedFrame: (ByteArray, Long) -> Unit
) {
    private var codec: MediaCodec? = null
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var csd0: ByteArray? = null

    var inputSurface: Surface? = null
        private set

    fun start() {
        if (running.getAndSet(true)) return

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
        }

        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = enc.createInputSurface()
        enc.start()
        codec = enc

        workerThread = Thread(::drainLoop, "H264EncoderDrain").apply { start() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        val enc = codec ?: return
        while (running.get()) {
            val outIdx = try {
                enc.dequeueOutputBuffer(info, 20_000)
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
                    if (isConfig) {
                        csd0 = data
                    } else if (isKeyFrame && csd0 != null) {
                        onEncodedFrame(csd0!! + data, System.currentTimeMillis())
                    } else {
                        onEncodedFrame(data, System.currentTimeMillis())
                    }
                }
                enc.releaseOutputBuffer(outIdx, false)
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
}
