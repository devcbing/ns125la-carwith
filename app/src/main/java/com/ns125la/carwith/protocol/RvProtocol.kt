package com.ns125la.carwith.protocol

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * 8-byte Little-Endian header and payloads used on RV Control (10921) and RV Data (10920).
 */
object RvProtocol {
    const val PORT_MDNS_HANDSHAKE = 10930
    const val PORT_PXC_CTRL = 10922
    const val PORT_RV_CTRL = 10921
    const val PORT_RV_DATA = 10920

    const val REQ_RV_CONFIG_CAPTURE: Short = 0x0010
    const val RLY_RV_CONFIG_CAPTURE: Short = 0x0011
    const val REQ_CONFIG_CAPTURE_EXTEND: Short = 0x0060
    const val RLY_CONFIG_CAPTURE_EXTEND: Short = 0x0061
    const val REQ_RV_DATA_START: Short = 0x0070
    const val RLY_RV_DATA_START: Short = 0x0071
    const val REQ_RV_DATA_NEXT: Short = 0x0072

    const val ENCODER_JPEG = 1
    const val ENCODER_H264 = 2
    const val ENCODER_FFMPEG = 2
    const val ENCODER_MEDIACODEC = 3

    val INT_ZERO = byteArrayOf(0, 0, 0, 0)

    data class ReqBase(
        val cmdType: Short,
        val cmdLength: Short,
        val cmdToken: Int
    ) {
        fun toByteArray(): ByteArray {
            return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(cmdType)
                .putShort(cmdLength)
                .putInt(cmdToken)
                .array()
        }

        companion object {
            fun readFrom(input: InputStream): ReqBase {
                val hdr = readFully(input, 8)
                val buf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                return ReqBase(
                    cmdType = buf.short,
                    cmdLength = buf.short,
                    cmdToken = buf.int
                )
            }
        }
    }

    data class ReqConfigCapture(
        val realDeviceWidth: Short,
        val realDeviceHeight: Short,
        val wantFps: Int,
        val wantEncoder: Int,
        val supportCodec: Int,
        val minQuality: Int,
        val maxQuality: Int,
        val bitRate: Int,
        val capScreenMode: Byte,
        val touchMode: Byte,
        val orientation: Byte,
        val displayId: Byte,
        val videoType: Byte,
        val supportExtendProtocol: Byte,
        val encryptedHuid: String
    ) {
        companion object {
            fun parse(bytes: ByteArray): ReqConfigCapture {
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val w = buf.short
                val h = buf.short
                val fps = buf.int
                val enc = buf.int
                val sup = buf.int
                val minQ = buf.short.toInt() and 0xFFFF
                val maxQ = buf.short.toInt() and 0xFFFF
                val br = buf.int
                var capMode: Byte = 0
                var touchMode: Byte = 0
                var orient: Byte = 0
                var dispId: Byte = 0
                var vType: Byte = 0
                var extProto: Byte = 0
                if (buf.remaining() >= 8) {
                    capMode = buf.get()
                    touchMode = buf.get()
                    orient = buf.get()
                    dispId = buf.get()
                    vType = buf.get()
                    extProto = buf.get()
                    buf.get()
                    buf.get()
                }
                val huid = if (bytes.size > 32) {
                    String(bytes, 32, bytes.size - 32, StandardCharsets.UTF_8)
                } else ""
                return ReqConfigCapture(
                    w, h, fps, enc, sup, minQ, maxQ, br,
                    capMode, touchMode, orient, dispId, vType, extProto, huid
                )
            }
        }
    }

    data class RlyConfigCapture(
        val encoder: Int,
        val captureWidth: Short,
        val captureHeight: Short,
        val supportExtendProtocol: Byte = 0
    ) {
        fun toByteArray(): ByteArray {
            val size = if (supportExtendProtocol.toInt() != 0) 9 else 8
            val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(encoder)
                .putShort(captureWidth)
                .putShort(captureHeight)
            if (size == 9) buf.put(supportExtendProtocol)
            return buf.array()
        }
    }

    /**
     * Parses ackFrames credit count from REQ_RV_DATA_NEXT (0x0072) extData.
     * Matches OEM Protocol$ReqBase.getAckFrames(): returns extData[1] if present, else 0.
     */
    fun parseAckFrames(extData: ByteArray): Int {
        if (extData.size < 2) return 0
        return extData[1].toInt()
    }

    /**
     * Packs an H.264 Annex-B frame for port 10920:
     * - MovieMode (includeTimestamp = true):  [4B LE (size + 8)] + [h264Bytes] + [8B LE elapsedRealtimeMs]
     * - NormalMode (includeTimestamp = false): [4B LE size] + [h264Bytes]
     */
    fun packH264Frame(
        h264Bytes: ByteArray,
        timestampMs: Long,
        includeTimestamp: Boolean = true
    ): ByteArray {
        return if (includeTimestamp) {
            val totalPayload = h264Bytes.size + 8
            val buf = ByteBuffer.allocate(4 + h264Bytes.size + 8).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(totalPayload)
            buf.put(h264Bytes)
            buf.putLong(timestampMs)
            buf.array()
        } else {
            val buf = ByteBuffer.allocate(4 + h264Bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(h264Bytes.size)
            buf.put(h264Bytes)
            buf.array()
        }
    }

    fun buildCtrlPacket(cmdType: Short, token: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val hdr = ReqBase(cmdType, payload.size.toShort(), token).toByteArray()
        return hdr + payload
    }

    fun readFully(input: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val read = input.read(buf, offset, len - offset)
            if (read < 0) throw EOFException("Stream closed while reading $len bytes")
            offset += read
        }
        return buf
    }
}
