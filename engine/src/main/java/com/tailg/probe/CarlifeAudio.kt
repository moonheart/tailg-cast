package com.tailg.probe

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/**
 * Local phone audio playback for CarLife MEDIA (9240) and TTS/navigation (9241) channels.
 * Supports raw PCM-16 and ADTS AAC (decoded via MediaCodec), with non-blocking queue handoff
 * so AudioTrack backpressure never stalls CarLife socket readers.
 */
class CarlifeAudio(private val navigation: Boolean) {
    private var rate = 0
    private var channels = 0
    private var track: PhoneAudioOutput? = null
    private var codec: MediaCodec? = null
    private var closed = false
    private var reportedFailure = false

    @Synchronized
    fun configure(sampleRate: Int, channelConfig: Int, sampleFormat: Int) {
        if (closed) return
        reset()
        val count = when (channelConfig) {
            1, AudioFormat.CHANNEL_OUT_MONO -> 1
            2, AudioFormat.CHANNEL_OUT_STEREO -> 2
            else -> 0
        }
        if (sampleRate !in RATES || count == 0 || sampleFormat !in listOf(16, AudioFormat.ENCODING_PCM_16BIT)) {
            LogSink.line("CARLIFE", "不支持的音频参数: $sampleRate/$channelConfig/$sampleFormat")
            return
        }
        channels = count
        rate = sampleRate
        reportedFailure = false
        LogSink.line("CARLIFE", "音频已协商(${if (navigation) "TTS" else "MEDIA"}): $rate Hz / $channels 声道")
    }

    @Synchronized
    fun accept(bytes: ByteArray, aac: Boolean) {
        if (closed || rate == 0 || bytes.isEmpty() || bytes.size > 65536) return
        try {
            if (aac) decode(bytes) else play(bytes)
        } catch (failure: Exception) {
            if (!reportedFailure) {
                reportedFailure = true
                LogSink.line("CARLIFE", "音频播放失败: ${failure.message}")
            }
        }
    }

    private fun decode(bytes: ByteArray) {
        val decoder = codec ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { next ->
            try {
                val index = RATES.indexOf(rate)
                val config = byteArrayOf(
                    (16 or (index shr 1)).toByte(),
                    (((index and 1) shl 7) or (channels shl 3)).toByte(),
                )
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(config))
                next.configure(format, null, null, 0)
                next.start()
                codec = next
            } catch (failure: Exception) {
                next.release()
                throw failure
            }
        }
        val input = decoder.dequeueInputBuffer(5000)
        if (input >= 0) {
            val buffer = checkNotNull(decoder.getInputBuffer(input))
            buffer.clear()
            val size = if (bytes.size <= buffer.remaining()) bytes.size else 0
            if (size > 0) buffer.put(bytes)
            decoder.queueInputBuffer(input, 0, size, System.nanoTime() / 1000, 0)
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (outputRate !in RATES || outputChannels !in 1..2) return
                if (rate != outputRate || channels != outputChannels) {
                    track?.close()
                    track = null
                    rate = outputRate
                    channels = outputChannels
                }
                continue
            }
            if (index < 0) return
            try {
                decoder.getOutputBuffer(index)?.let { data ->
                    if (info.size > 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        play(ByteArray(info.size).also { data.get(it) })
                    }
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
    }

    private fun play(pcm: ByteArray) {
        if (channels <= 0 || pcm.size % (channels * 2) != 0) return
        val player = track ?: PhoneAudioOutput(createTrack()).also { track = it }
        player.send(pcm)
    }

    private fun createTrack(): AudioTrack {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "不支持的音频输出格式" }
        val usage = if (navigation) {
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(min, rate * channels * 2 / 10))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    @Synchronized
    fun pause() {
        track?.close()
        track = null
    }

    @Synchronized
    fun reset() {
        pause()
        codec?.release()
        codec = null
        rate = 0
    }

    @Synchronized
    fun close() {
        closed = true
        reset()
    }

    private companion object {
        val RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}

private class PhoneAudioOutput(private val track: AudioTrack) : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(12)
    @Volatile private var closed = false
    private val worker = Thread(::play, "CarLife-AudioOut").apply {
        isDaemon = true
        start()
    }

    fun send(pcm: ByteArray) {
        if (closed) return
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    private fun play() {
        try {
            track.play()
            while (!closed) {
                val frame = queue.take()
                val written = track.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0 && !closed) {
                    LogSink.line("CARLIFE", "AudioTrack 写入失败: $written")
                    break
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: IllegalStateException) {
            if (!closed) LogSink.line("CARLIFE", "音频输出异常: ${failure.message}")
        } finally {
            closed = true
            runCatching { track.release() }
        }
    }

    override fun close() {
        closed = true
        runCatching { track.pause() }
        worker.interrupt()
    }
}
