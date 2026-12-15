package com.tailg.probe

import java.io.ByteArrayOutputStream

/**
 * Normalizes H.264 video frames to Annex-B byte-stream framing (00 00 00 01 start codes).
 * Some CarLife hosts emit 4-byte length-prefixed AVCC frames instead of Annex-B.
 */
object AvcFraming {

    @JvmStatic
    fun toAnnexB(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty() || startLength(bytes, 0) > 0) return bytes
        val out = ByteArrayOutputStream(bytes.size + 16)
        var at = 0
        while (at < bytes.size) {
            if (bytes.size - at < 4) {
                throw IllegalArgumentException("Incomplete H.264 AVCC length prefix")
            }
            val size = ((bytes[at].toLong() and 0xFFL) shl 24) or
                ((bytes[at + 1].toLong() and 0xFFL) shl 16) or
                ((bytes[at + 2].toLong() and 0xFFL) shl 8) or
                (bytes[at + 3].toLong() and 0xFFL)
            at += 4
            if (size <= 0L || size > (bytes.size - at).toLong()) {
                throw IllegalArgumentException("Invalid H.264 AVCC NAL length: $size")
            }
            out.write(0)
            out.write(0)
            out.write(0)
            out.write(1)
            out.write(bytes, at, size.toInt())
            at += size.toInt()
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun hasNal(bytes: ByteArray, type: Int): Boolean {
        var i = 0
        while (i < bytes.size - 3) {
            val prefix = startLength(bytes, i)
            if (prefix > 0 && i + prefix < bytes.size && (bytes[i + prefix].toInt() and 0x1F) == type) {
                return true
            }
            i++
        }
        return false
    }

    @JvmStatic
    fun parameterSet(bytes: ByteArray, type: Int): ByteArray? {
        var i = 0
        while (i < bytes.size - 3) {
            val prefix = startLength(bytes, i)
            if (prefix == 0 || i + prefix >= bytes.size || (bytes[i + prefix].toInt() and 0x1F) != type) {
                i++
                continue
            }
            var end = i + prefix + 1
            while (end < bytes.size && startLength(bytes, end) == 0) {
                end++
            }
            return bytes.copyOfRange(i, end)
        }
        return null
    }

    private fun startLength(bytes: ByteArray, offset: Int): Int {
        if (offset + 2 < bytes.size && bytes[offset] == 0.toByte() && bytes[offset + 1] == 0.toByte()) {
            if (bytes[offset + 2] == 1.toByte()) return 3
            if (offset + 3 < bytes.size && bytes[offset + 2] == 0.toByte() && bytes[offset + 3] == 1.toByte()) return 4
        }
        return 0
    }
}
