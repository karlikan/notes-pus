package com.radionanny.zametki.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Запись звука микрофона в AAC (M4A) по явной команде. Источник PCM — аудиомодуль WebRTC,
 * поэтому микрофон не захватывается второй раз и запись не мешает передаче.
 */
class Recorder {
    data class Result(val file: File, val durationMs: Long)

    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var muxStarted = false
    private var out: File? = null
    private var ptsUs = 0L
    private var armed = false
    private var failed = false
    private val info = MediaCodec.BufferInfo()

    @Synchronized fun isRecording() = armed

    @Synchronized
    fun start(target: File) {
        out = target
        ptsUs = 0
        track = -1
        muxStarted = false
        failed = false
        armed = true
    }

    /** Вызывается из потока аудиомодуля WebRTC с очередной порцией PCM16. */
    @Synchronized
    fun feed(data: ByteArray, sampleRate: Int, channels: Int) {
        if (!armed || failed) return
        try {
            if (codec == null) init(sampleRate, channels)
            val c = codec ?: return
            var off = 0
            while (off < data.size) {
                val idx = c.dequeueInputBuffer(20_000)
                if (idx < 0) { drain(false); continue }
                val buf = c.getInputBuffer(idx) ?: break
                buf.clear()
                val n = minOf(buf.remaining(), data.size - off)
                buf.put(data, off, n)
                c.queueInputBuffer(idx, 0, n, ptsUs, 0)
                ptsUs += n * 1_000_000L / (sampleRate * 2L * channels)
                off += n
                drain(false)
            }
        } catch (_: Exception) {
            failed = true
        }
    }

    /** Завершает запись. Возвращает null, если звук не поступал или кодек отказал. */
    @Synchronized
    fun stop(): Result? {
        if (!armed) return null
        armed = false
        val c = codec
        val file = out
        var ok = c != null && !failed && file != null
        try {
            if (c != null && ok) {
                val idx = c.dequeueInputBuffer(200_000)
                if (idx >= 0) c.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(true)
            }
        } catch (_: Exception) {
            ok = false
        }
        runCatching { c?.stop() }
        runCatching { c?.release() }
        runCatching { if (muxStarted) muxer?.stop() }
        runCatching { muxer?.release() }
        codec = null; muxer = null; muxStarted = false
        if (!ok || file == null || !file.exists() || file.length() == 0L) {
            file?.delete()
            return null
        }
        return Result(file, ptsUs / 1000)
    }

    private fun init(sampleRate: Int, channels: Int) {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        out?.parentFile?.mkdirs()
        muxer = MediaMuxer(out!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun drain(untilEos: Boolean) {
        val c = codec ?: return
        var spins = 0
        while (true) {
            val i = c.dequeueOutputBuffer(info, if (untilEos) 100_000 else 0)
            when {
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer!!.addTrack(c.outputFormat)
                    muxer!!.start()
                    muxStarted = true
                }
                i >= 0 -> {
                    val buf = c.getOutputBuffer(i)
                    if (buf != null && info.size > 0 && muxStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer!!.writeSampleData(track, buf, info)
                    }
                    c.releaseOutputBuffer(i, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
                else -> { if (!untilEos || ++spins > 20) return }
            }
        }
    }
}
