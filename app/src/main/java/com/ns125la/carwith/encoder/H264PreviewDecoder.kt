package com.ns125la.carwith.encoder

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local H.264 decoder rendering the VirtualDisplay stream onto a SurfaceView
 * inside MainActivity so the user can see and touch-control Amap on the virtual screen.
 */
class H264PreviewDecoder(
    private val width: Int,
    private val height: Int,
    private val outputSurface: Surface
) {
    private var codec: MediaCodec? = null
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private val queue = LinkedBlockingQueue<ByteArray>(8)

    fun start() {
        if (running.getAndSet(true)) return
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        dec.configure(format, outputSurface, null, 0)
        dec.start()
        codec = dec
        worker = Thread(::decodeLoop, "H264PreviewDecoder").apply { start() }
    }

    fun submitFrame(nalBytes: ByteArray) {
        if (!running.get()) return
        if (!queue.offer(nalBytes)) {
            queue.poll()
            queue.offer(nalBytes)
        }
    }

    private fun decodeLoop() {
        val dec = codec ?: return
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            val frame = queue.poll(20, TimeUnit.MILLISECONDS)
            if (frame != null) {
                val inIdx = try {
                    dec.dequeueInputBuffer(10_000)
                } catch (_: Throwable) {
                    break
                }
                if (inIdx >= 0) {
                    val buf = dec.getInputBuffer(inIdx)
                    if (buf != null) {
                        buf.clear()
                        buf.put(frame)
                        dec.queueInputBuffer(inIdx, 0, frame.size, System.nanoTime() / 1000L, 0)
                    }
                }
            }
            while (running.get()) {
                val outIdx = try {
                    dec.dequeueOutputBuffer(info, 0)
                } catch (_: Throwable) {
                    break
                }
                if (outIdx >= 0) {
                    dec.releaseOutputBuffer(outIdx, true)
                } else {
                    break
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { worker?.join(300) }
        worker = null
        queue.clear()
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }
}
