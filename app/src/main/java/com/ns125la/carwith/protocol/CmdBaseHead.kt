package com.ns125la.carwith.protocol

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 16-byte Little-Endian framing header used on ports 10930 (mDNS handshake) and 10922 (PXC).
 *
 * Layout:
 *  - 0x00..0x03: cmdType  (uint32 LE)
 *  - 0x04..0x07: length   (uint32 LE, total packet length = 16 + payload.size)
 *  - 0x08..0x0B: magic    (uint32 LE, length XOR cmdType)
 *  - 0x0C..0x0F: reserved (uint32 LE, 0)
 */
data class CmdBaseHead(
    val cmdType: Int,
    val payload: ByteArray = ByteArray(0)
) {
    val totalLength: Int get() = HEADER_SIZE + payload.size
    val magic: Int get() = totalLength xor cmdType

    fun toByteArray(): ByteArray {
        val buf = ByteBuffer.allocate(totalLength).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(cmdType)
        buf.putInt(totalLength)
        buf.putInt(magic)
        buf.putInt(0)
        if (payload.isNotEmpty()) {
            buf.put(payload)
        }
        return buf.array()
    }

    fun writeTo(out: OutputStream) {
        out.write(toByteArray())
        out.flush()
    }

    companion object {
        const val HEADER_SIZE = 16

        const val CMD_HEARTBEAT = 0x70000000
        const val CMD_MDNS_HANDSHAKE_REQ = 0x70000010
        const val CMD_MDNS_HANDSHAKE_RLY = 0x70000011

        const val CMD_R2A_MIRROR_START = 0x00030020
        const val CMD_R2A_MIRROR_STOP = 0x00030030
        const val CMD_R2A_SCREEN_TOUCH = 0x00030040
        const val CMD_R2A_RVINFO = 0x60030050

        fun readFrom(input: InputStream): CmdBaseHead {
            val headBytes = readFully(input, HEADER_SIZE)
            val buf = ByteBuffer.wrap(headBytes).order(ByteOrder.LITTLE_ENDIAN)
            val cmdType = buf.int
            val length = buf.int
            val magic = buf.int
            buf.int // reserved
            require(length >= HEADER_SIZE) { "Invalid CmdBaseHead length: $length" }
            require(magic == (length xor cmdType)) {
                "Invalid CmdBaseHead magic: got 0x${magic.toString(16)}, expected 0x${(length xor cmdType).toString(16)}"
            }
            val payloadLen = length - HEADER_SIZE
            val payload = if (payloadLen > 0) readFully(input, payloadLen) else ByteArray(0)
            return CmdBaseHead(cmdType, payload)
        }

        private fun readFully(input: InputStream, len: Int): ByteArray {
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

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CmdBaseHead) return false
        return cmdType == other.cmdType && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * cmdType + payload.contentHashCode()
}
