package com.virtus.sozklip.render

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

object AudioTools {

    class Analysis(val durationMs: Long, val beatsMs: LongArray, val bpm: Float, val strength: FloatArray)

    private fun openAudio(path: String): Pair<MediaExtractor, MediaFormat> {
        val ex = MediaExtractor(); ex.setDataSource(path)
        val idx = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(idx)
        return ex to ex.getTrackFormat(idx)
    }

    /** MP3'ü çözüp PCM bloklarını sırayla verir. */
    private fun decode(path: String, maxUs: Long = Long.MAX_VALUE, onFormat: (Int, Int) -> Unit, onPcm: (ByteBuffer, Long) -> Unit) {
        val (ex, fmt) = openAudio(path)
        val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(fmt, null, null, 0); dec.start()
        onFormat(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        val info = MediaCodec.BufferInfo()
        var inDone = false
        while (true) {
            if (!inDone) {
                val i = dec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                    if (n < 0 || ex.sampleTime > maxUs) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                }
            }
            val o = dec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = dec.outputFormat
                onFormat(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            } else if (o >= 0) {
                if (info.size > 0) {
                    val b = dec.getOutputBuffer(o)!!
                    b.position(info.offset); b.limit(info.offset + info.size)
                    onPcm(b.slice().order(ByteOrder.nativeOrder()), info.presentationTimeUs)
                }
                dec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        dec.stop(); dec.release(); ex.release()
    }

    /** Süre + vuruş (beat) tespiti: enerji akışı, otokorelasyonla tempo, faz hizalama. */
    fun analyze(path: String): Analysis {
        val (ex, fmt) = openAudio(path)
        val durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000
        ex.release()
        var sr = 44100; var ch = 2
        val hop = 512
        val energies = ArrayList<Float>(20000)
        var acc = 0.0; var cnt = 0
        decode(path, onFormat = { s, c -> sr = s; ch = c }) { buf, _ ->
            val sb = buf.asShortBuffer()
            while (sb.remaining() >= ch) {
                var v = 0f
                repeat(ch) { v += sb.get() / 32768f }
                v /= ch
                acc += v * v; cnt++
                if (cnt == hop) { energies += sqrt(acc / hop).toFloat(); acc = 0.0; cnt = 0 }
            }
        }
        val hopMs = hop * 1000f / sr
        if (energies.size < 50) return Analysis(durationMs, LongArray(0), 0f, FloatArray(0))
        val logE = FloatArray(energies.size) { ln(1f + 100f * energies[it]) }
        val onset = FloatArray(logE.size) { i -> if (i == 0) 0f else max(0f, logE[i] - logE[i - 1]) }
        // tempo: 70-180 BPM arası otokorelasyon
        val minLag = (60000f / 180f / hopMs).toInt(); val maxLag = (60000f / 70f / hopMs).toInt()
        var bestLag = minLag; var bestVal = -1.0
        for (lag in minLag..maxLag) {
            var s = 0.0
            for (i in lag until onset.size) s += onset[i] * onset[i - lag]
            if (s > bestVal) { bestVal = s; bestLag = lag }
        }
        var bestPhase = 0; var bestSum = -1f
        for (ph in 0 until bestLag) {
            var s = 0f; var i = ph
            while (i < onset.size) { s += onset[i]; i += bestLag }
            if (s > bestSum) { bestSum = s; bestPhase = ph }
        }
        val beats = ArrayList<Long>(); val str = ArrayList<Float>()
        var i = bestPhase
        val maxOn = onset.maxOrNull()?.coerceAtLeast(1e-6f) ?: 1f
        while (i < onset.size) {
            // ±2 hop içinde en güçlü noktaya kaydır
            var k = i; for (j in (i - 2).coerceAtLeast(0)..(i + 2).coerceAtMost(onset.size - 1)) if (onset[j] > onset[k]) k = j
            beats += (k * hopMs).toLong(); str += (onset[k] / maxOn).coerceIn(0f, 1f)
            i += bestLag
        }
        return Analysis(durationMs, beats.toLongArray(), 60000f / (bestLag * hopMs), str.toFloatArray())
    }

    /** MP3 -> AAC (MP4 kabında). */
    fun transcodeToAac(path: String, out: File, maxUs: Long) {
        var enc: MediaCodec? = null
        var sr = 44100; var ch = 2
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1; var started = false
        var pcmBytes = 0L
        val info = MediaCodec.BufferInfo()
        fun ensureEnc(): MediaCodec = enc ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch)
            f.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            it.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start(); enc = it
        }
        fun drain(eos: Boolean) {
            val e = enc ?: return
            while (true) {
                val o = e.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(e.outputFormat); muxer.start(); started = true }
                    o >= 0 -> {
                        val b = e.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && started) { b.position(info.offset); b.limit(info.offset + info.size); muxer.writeSampleData(track, b, info) }
                        e.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                    else -> if (!eos) return
                }
            }
        }
        fun ptsUs() = pcmBytes * 1_000_000L / (sr * ch * 2)
        decode(path, maxUs, onFormat = { s, c -> if (enc == null) { sr = s; ch = c } }) { buf, _ ->
            val e = ensureEnc()
            while (buf.hasRemaining()) {
                val i = e.dequeueInputBuffer(10_000)
                if (i < 0) { drain(false); continue }
                val ib = e.getInputBuffer(i)!!; ib.clear()
                val n = minOf(ib.remaining(), buf.remaining())
                val lim = buf.limit(); buf.limit(buf.position() + n); ib.put(buf); buf.limit(lim)
                e.queueInputBuffer(i, 0, n, ptsUs(), 0)
                pcmBytes += n
                drain(false)
            }
        }
        val e = ensureEnc()
        var i: Int
        do { i = e.dequeueInputBuffer(10_000); if (i < 0) drain(false) } while (i < 0)
        e.queueInputBuffer(i, 0, 0, ptsUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        e.stop(); e.release()
        if (started) muxer.stop()
        muxer.release()
    }

    /** Sessiz video + AAC ses = son MP4. */
    fun mux(video: File, audio: File, out: File) {
        val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vx = MediaExtractor().apply { setDataSource(video.path); selectTrack(0) }
        val ax = MediaExtractor().apply { setDataSource(audio.path); selectTrack(0) }
        val vt = m.addTrack(vx.getTrackFormat(0)); val at = m.addTrack(ax.getTrackFormat(0))
        val vDur = vx.getTrackFormat(0).let { if (it.containsKey(MediaFormat.KEY_DURATION)) it.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE }
        m.start()
        val buf = ByteBuffer.allocate(4 * 1024 * 1024); val info = MediaCodec.BufferInfo()
        for ((ex, t, lim) in listOf(Triple(vx, vt, Long.MAX_VALUE), Triple(ax, at, vDur))) {
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0 || ex.sampleTime > lim) break
                info.set(0, n, ex.sampleTime, ex.sampleFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                m.writeSampleData(t, buf, info); ex.advance()
            }
        }
        m.stop(); m.release(); vx.release(); ax.release()
    }
}
