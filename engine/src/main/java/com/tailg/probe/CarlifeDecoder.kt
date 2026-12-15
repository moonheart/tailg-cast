package com.tailg.probe

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Decodes incoming CarLife H.264 frames onto a GlScaler Surface so CastEngine's
 * hardware H.264 encoder can re-encode them into a Tailg-compatible CBR stream.
 */
class CarlifeDecoder(
    private val surface: Surface,
    private val onOutputSize: (Int, Int) -> Unit = { _, _ -> },
) {
    private var codec: MediaCodec? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var configuredW = 0
    private var configuredH = 0
    private var lastPtsUs = 0L
    private var closed = false

    @Synchronized
    fun feed(rawData: ByteArray, widthHint: Int, heightHint: Int): Boolean {
        if (closed || !surface.isValid || rawData.isEmpty()) return true
        val bytes = try {
            AvcFraming.toAnnexB(rawData)
        } catch (e: IllegalArgumentException) {
            LogSink.line("CARLIFE", "跳过异常 H.264 帧: ${e.message}")
            return true
        }
        if (bytes.isEmpty()) return true

        val newSps = AvcFraming.parameterSet(bytes, 7)
        val newPps = AvcFraming.parameterSet(bytes, 8)
        val isKey = AvcFraming.hasNal(bytes, 5)

        if (newSps != null || newPps != null) {
            val spsChanged = newSps != null && sps != null && !newSps.contentEquals(sps)
            val ppsChanged = newPps != null && pps != null && !newPps.contentEquals(pps)
            if (codec != null && isKey && (spsChanged || ppsChanged)) {
                closeCodec()
            }
            if (newSps != null) sps = newSps
            if (newPps != null) pps = newPps
        }

        if (codec != null && widthHint > 0 && heightHint > 0 &&
            (widthHint != configuredW || heightHint != configuredH)
        ) {
            closeCodec()
        }

        try {
            if (codec == null) {
                val curSps = sps
                val curPps = pps
                if (!isKey || curSps == null || curPps == null) {
                    return false
                }
                val w = if (widthHint > 0) widthHint else 1024
                val h = if (heightHint > 0) heightHint else 600
                val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                try {
                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(curSps))
                    format.setByteBuffer("csd-1", ByteBuffer.wrap(curPps))
                    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                    decoder.configure(format, surface, null, 0)
                    decoder.start()
                    codec = decoder
                    configuredW = w
                    configuredH = h
                    LogSink.line("CARLIFE", "H.264 解码器已启动: ${w}x${h}")
                } catch (failure: Exception) {
                    runCatching { decoder.release() }
                    throw failure
                }
            }

            val decoder = codec ?: return false
            drain(decoder)
            val inputIdx = decoder.dequeueInputBuffer(10_000)
            if (inputIdx < 0) {
                closeCodec()
                return false
            }
            val buffer = decoder.getInputBuffer(inputIdx)
            if (buffer == null || buffer.remaining() < bytes.size) {
                closeCodec()
                return false
            }
            buffer.clear()
            buffer.put(bytes)
            lastPtsUs = maxOf(lastPtsUs + 1L, System.nanoTime() / 1000L)
            decoder.queueInputBuffer(inputIdx, 0, bytes.size, lastPtsUs, 0)
            drain(decoder)
            return true
        } catch (e: Exception) {
            LogSink.line("CARLIFE", "H.264 解码异常，重置解码器: ${e.message}")
            closeCodec()
            return false
        }
    }

    private fun drain(decoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val w = size(format, MediaFormat.KEY_WIDTH, "crop-left", "crop-right")
                val h = size(format, MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom")
                if (w > 0 && h > 0) {
                    onOutputSize(w, h)
                }
                continue
            }
            if (index < 0) return
            decoder.releaseOutputBuffer(index, info.size > 0)
        }
    }

    private fun size(format: MediaFormat, dimension: String, start: String, end: String): Int {
        if (!format.containsKey(end)) return format.getInteger(dimension)
        val left = if (format.containsKey(start)) format.getInteger(start) else 0
        return format.getInteger(end) + 1 - left
    }

    private fun closeCodec() {
        val decoder = codec ?: return
        codec = null
        configuredW = 0
        configuredH = 0
        runCatching { decoder.stop() }
        runCatching { decoder.release() }
    }

    @Synchronized
    fun reset() {
        closeCodec()
        sps = null
        pps = null
    }

    @Synchronized
    fun close() {
        closed = true
        reset()
    }
}
