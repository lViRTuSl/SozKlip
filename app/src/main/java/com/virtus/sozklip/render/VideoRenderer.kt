package com.virtus.sozklip.render

import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.virtus.sozklip.data.Aspect
import com.virtus.sozklip.data.LyricLine
import com.virtus.sozklip.data.Motion
import com.virtus.sozklip.data.Scene
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Kendi video motorumuz: Canvas -> H.264 kodlayıcı yüzeyi.
 * Ken Burns hareketi, çapraz geçiş (dissolve), ritme göre nabız, karaoke altyazı, açılış başlığı.
 */
class VideoRenderer(
    private val aspect: Aspect,
    private val scenes: List<Scene>,
    private val lines: List<LyricLine>,
    private val analysis: AudioTools.Analysis,
    private val title: String,
    private val karaoke: Boolean,
) {
    private val W = aspect.w; private val H = aspect.h
    private val fps = 30
    private val xfadeMs = 450L
    private val cache = object : LruCache<Int, Bitmap>(4) {}
    private val frameCache = object : LruCache<String, Bitmap>(6) {}
    private val frameLists = HashMap<Int, List<File>>()

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val vignette = Paint().apply {
        shader = RadialGradient(W / 2f, H / 2f, max(W, H) * 0.75f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(170, 0, 0, 0)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }
    private val bottomShade = Paint().apply {
        shader = LinearGradient(0f, H * 0.55f, 0f, H.toFloat(), Color.TRANSPARENT, Color.argb(190, 0, 0, 0), Shader.TileMode.CLAMP)
    }
    private val textSize = if (H > W) W * 0.064f else H * 0.068f
    private val typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
    private val dimPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = this@VideoRenderer.typeface; textSize = this@VideoRenderer.textSize
        color = Color.argb(150, 255, 255, 255); setShadowLayer(10f, 0f, 3f, Color.argb(200, 0, 0, 0))
    }
    private val litPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = this@VideoRenderer.typeface; textSize = this@VideoRenderer.textSize
        color = Color.WHITE; setShadowLayer(22f, 0f, 0f, Color.rgb(255, 61, 139))
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = this@VideoRenderer.typeface; textSize = this@VideoRenderer.textSize * 1.5f
        color = Color.WHITE; setShadowLayer(28f, 0f, 0f, Color.rgb(177, 76, 255))
    }
    private val nextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = this@VideoRenderer.typeface; textSize = this@VideoRenderer.textSize * 0.72f
        color = Color.argb(120, 255, 255, 255); setShadowLayer(8f, 0f, 2f, Color.argb(200, 0, 0, 0))
    }
    private val layouts = HashMap<Int, StaticLayout>()
    private val nextLayouts = HashMap<Int, StaticLayout>()
    /** Oranı uymayan görsellerin bulanık arka planı: her karede yeniden üretilmesin diye saklanır. */
    private val bgCache = object : LruCache<Bitmap, Bitmap>(6) {}

    fun render(out: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (max(W, H) >= 1920) 14_000_000 else 10_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val frameUs = 1_000_000L / fps
        var drainError: Throwable? = null
        val encoded = java.util.concurrent.atomic.AtomicLong(0)
        val drainer = Thread {
            try {
                val info = MediaCodec.BufferInfo(); var track = -1; var n = 0L
                while (true) {
                    val o = enc.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(enc.outputFormat); muxer.start() }
                    else if (o >= 0) {
                        val b = enc.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                            info.presentationTimeUs = n++ * frameUs // kare sayısına göre kesin zaman damgası
                            encoded.set(n)
                            b.position(info.offset); b.limit(info.offset + info.size)
                            muxer.writeSampleData(track, b, info)
                        }
                        enc.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } catch (t: Throwable) { drainError = t }
        }.apply { start() }

        val total = (analysis.durationMs * fps / 1000).toInt()
        try {
            for (f in 0 until total) {
                if (cancelled() || drainError != null) break
                val t = f * 1000L / fps
                val c = surface.lockHardwareCanvas()
                try { drawFrame(c, t) } finally { surface.unlockCanvasAndPost(c) }
                // kodlayıcı yetişemezse yüzey kareleri düşürüyordu (video kısa çıkıyordu): bekle
                var w = 0
                while (f + 1 - encoded.get() > 3 && drainError == null && w++ < 2000) Thread.sleep(2)
                if (f % 15 == 0) progress(f / total.toFloat())
            }
        } finally {
            enc.signalEndOfInputStream()
            drainer.join(20_000)
            runCatching { enc.stop() }; enc.release(); surface.release()
            runCatching { muxer.stop() }; muxer.release()
            cache.evictAll(); frameCache.evictAll(); bgCache.evictAll()
        }
        drainError?.let { throw it }
        if (cancelled()) throw InterruptedException("iptal")
        progress(1f)
    }

    private fun bitmapFor(i: Int): Bitmap? {
        cache.get(i)?.let { return it }
        val path = scenes[i].imagePath ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= W && o.outHeight / (s * 2) >= H) s *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        cache.put(i, b); return b
    }

    /** AI video klibi varsa: 16 fps kareleri ileri-geri oynatarak sahne süresini doldurur. */
    private fun videoFrame(i: Int, t: Long): Bitmap? {
        val dir = scenes[i].framesDir ?: return null
        val list = frameLists.getOrPut(i) { File(dir).listFiles()?.filter { it.extension == "png" || it.extension == "jpg" }?.sortedBy { it.name } ?: emptyList() }
        if (list.size < 2) return null
        val local = (t - scenes[i].startMs + xfadeMs / 2).coerceAtLeast(0)
        val n = list.size; val period = 2 * (n - 1)
        val k = ((local * 16 / 1000) % period).toInt().let { if (it < n) it else period - it }
        val f = list[k]
        frameCache.get(f.path)?.let { return it }
        return BitmapFactory.decodeFile(f.path)?.also { frameCache.put(f.path, it) }
    }

    private fun sceneIndexAt(t: Long): Int {
        var i = scenes.indexOfLast { it.startMs <= t }
        if (i < 0) i = 0
        return i
    }

    private fun drawFrame(c: Canvas, t: Long) {
        c.drawColor(Color.BLACK)
        val i = sceneIndexAt(t)
        val sc = scenes[i]
        val pulse = beatPulse(t)
        // çapraz geçiş: sahne başında önceki sahneyi alttan göster
        val intoScene = t - sc.startMs
        if (i > 0 && intoScene < xfadeMs / 2) {
            drawScene(c, i - 1, t, 255, pulse)
            val a = ((intoScene + xfadeMs / 2f) / xfadeMs).coerceIn(0f, 1f)
            drawScene(c, i, t, (a * 255).toInt(), pulse)
        } else if (i < scenes.lastIndex && sc.endMs - t < xfadeMs / 2) {
            drawScene(c, i, t, 255, pulse)
            val a = ((xfadeMs / 2f - (sc.endMs - t)) / xfadeMs).coerceIn(0f, 1f)
            drawScene(c, i + 1, t, (a * 255).toInt(), pulse)
        } else drawScene(c, i, t, 255, pulse)

        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), vignette)
        // son 1.2 sn kararma
        val tail = analysis.durationMs - t
        if (tail < 1200) c.drawColor(Color.argb(((1 - tail / 1200f) * 255).toInt().coerceIn(0, 255), 0, 0, 0))

        if (karaoke) drawLyrics(c, t)
    }

    private fun drawScene(c: Canvas, i: Int, t: Long, alpha: Int, pulse: Float) {
        val sc = scenes[i]
        val bmp = videoFrame(i, t) ?: bitmapFor(i)
        if (bmp == null) { c.drawColor(Color.argb(alpha, 23, 17, 31)); return }
        val span = (sc.endMs - sc.startMs + xfadeMs).toFloat()
        val p = ((t - sc.startMs + xfadeMs / 2f) / span).coerceIn(0f, 1f)
        val e = p * p * (3 - 2 * p) // yumuşak hareket
        val cover = max(W / bmp.width.toFloat(), H / bmp.height.toFloat())
        val ratio = (bmp.width.toFloat() / bmp.height) / (W.toFloat() / H)
        if (ratio < 0.87f || ratio > 1.15f) { drawFitted(c, bmp, e, pulse, alpha); return } // oran uymuyor: kırpma yok
        val zoom = when (sc.motion) {
            Motion.ZOOM_IN -> 1.02f + 0.08f * e
            Motion.ZOOM_OUT -> 1.10f - 0.08f * e
            else -> 1.08f
        } * (1f + 0.012f * pulse)
        val s = cover * zoom
        val sw = bmp.width * s; val sh = bmp.height * s
        val slackX = (sw - W) / 2f; val slackY = (sh - H) / 2f
        val (dx, dy) = when (sc.motion) {
            Motion.PAN_LEFT -> slackX * (1 - 2 * e) to 0f
            Motion.PAN_RIGHT -> -slackX * (1 - 2 * e) to 0f
            Motion.PAN_UP -> 0f to slackY * (1 - 2 * e)
            Motion.PAN_DOWN -> 0f to -slackY * (1 - 2 * e)
            else -> 0f to 0f
        }
        val m = Matrix().apply { setScale(s, s); postTranslate((W - sw) / 2f + dx, (H - sh) / 2f + dy) }
        bmpPaint.alpha = alpha
        c.drawBitmap(bmp, m, bmpPaint)
    }

    /** Görsel videonun oranında değilse (ör. kare görsel, 16:9 video) hiçbir yeri kesilmeden sığdırılır; boşluk aynı görselin bulanık hâliyle dolar. */
    private fun drawFitted(c: Canvas, bmp: Bitmap, e: Float, pulse: Float, alpha: Int) {
        val small = bgCache.get(bmp) ?: Bitmap.createScaledBitmap(bmp, max(4, bmp.width / 28), max(4, bmp.height / 28), true).also { bgCache.put(bmp, it) }
        val cover = max(W / small.width.toFloat(), H / small.height.toFloat()) * 1.05f
        bmpPaint.alpha = alpha
        c.drawBitmap(small, Matrix().apply { setScale(cover, cover); postTranslate((W - small.width * cover) / 2f, (H - small.height * cover) / 2f) }, bmpPaint)
        c.drawColor(Color.argb(alpha * 90 / 255, 0, 0, 0))
        val s = min(W / bmp.width.toFloat(), H / bmp.height.toFloat()) * (0.95f + 0.04f * e) * (1f + 0.01f * pulse)
        val sw = bmp.width * s; val sh = bmp.height * s
        c.drawBitmap(bmp, Matrix().apply { setScale(s, s); postTranslate((W - sw) / 2f, (H - sh) / 2f) }, bmpPaint)
    }

    private fun beatPulse(t: Long): Float {
        val b = analysis.beatsMs
        if (b.isEmpty()) return 0f
        var lo = 0; var hi = b.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (b[mid] <= t) lo = mid else hi = mid - 1 }
        if (b[lo] > t) return 0f
        val str = analysis.strength.getOrElse(lo) { 0.5f }
        return if (str < 0.35f) 0f else str * exp(-(t - b[lo]) / 140f)
    }

    private fun layoutFor(idx: Int, text: String, paint: TextPaint): StaticLayout =
        layouts.getOrPut(idx * 2 + if (paint === litPaint) 1 else 0) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, (W * 0.86f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.05f).build()
        }

    /** Karaoke: söylenen satır kelime kelime parlar; bir sonraki satır altta soluk görünür; satır başlamadan ~1 sn önce belirir. */
    private fun drawLyrics(c: Canvas, t: Long) {
        var idx = lines.indexOfLast { t >= it.startMs - 150 && t < it.endMs + 250 }
        val upcoming = idx < 0
        if (upcoming) idx = lines.indexOfFirst { t >= it.startMs - 1200 && t < it.startMs - 150 }
        if (idx < 0) return
        val l = lines[idx]
        c.drawRect(0f, H * 0.55f, W.toFloat(), H.toFloat(), bottomShade)
        val dim = layoutFor(idx, l.text, dimPaint)
        val lit = layoutFor(idx, l.text, litPaint)
        val appear = if (upcoming) ((t - (l.startMs - 1200)) / 300f).coerceIn(0f, 1f) else 1f
        val vanish = ((l.endMs + 250 - t) / 220f).coerceIn(0f, 1f)
        val a = min(appear, vanish)
        val next = lines.getOrNull(idx + 1)?.takeIf { !upcoming && it.startMs - l.endMs < 3000 && it.text.isNotBlank() }
        val nextLay = next?.let { n -> nextLayouts.getOrPut(idx + 1) {
            StaticLayout.Builder.obtain(n.text, 0, n.text.length, nextPaint, (W * 0.86f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.0f).build() } }
        val gap = textSize * 0.35f
        val block = dim.height + (nextLay?.let { gap + it.height } ?: 0f)
        val anchor = if (H > W) H * 0.74f else H * 0.80f
        val baseY = (anchor - block / 2f).coerceAtMost(H * 0.96f - block) + (1 - appear) * 30f
        c.save(); c.translate((W - W * 0.86f) / 2f, baseY)
        dimPaint.alpha = (150 * a).toInt(); dim.draw(c)
        // karaoke: söylenen kısım parlak
        val chars = if (upcoming) 0 else litChars(l, t)
        litPaint.alpha = (255 * a).toInt()
        for (ln in 0 until lit.lineCount) {
            val ls = lit.getLineStart(ln); val le = lit.getLineEnd(ln)
            if (chars <= ls) break
            val x = if (chars >= le) lit.getLineRight(ln) else lit.getPrimaryHorizontal(chars)
            c.save()
            c.clipRect(lit.getLineLeft(ln) - 30f, lit.getLineTop(ln).toFloat() - 30f, x, lit.getLineBottom(ln).toFloat() + 30f)
            lit.draw(c); c.restore()
        }
        nextLay?.let { c.translate(0f, dim.height + gap); nextPaint.alpha = (120 * a).toInt(); it.draw(c) }
        c.restore()
    }

    /** Parlayacak karakter sayısı: kelime zamanları varsa kelime kelime (hece hızında dolarak), yoksa satır boyunca eşit. */
    private fun litChars(l: LyricLine, t: Long): Int {
        if (l.words.isEmpty()) {
            val q = ((t - l.startMs).toFloat() / max(1L, l.endMs - l.startMs)).coerceIn(0f, 1f)
            return (q * l.text.length).toInt()
        }
        val spans = Regex("\\S+").findAll(l.text).toList()
        var chars = 0
        for ((k, m) in spans.withIndex()) {
            val w = l.words.getOrNull(k) ?: break
            if (t >= w[1]) { chars = m.range.last + 1; continue }
            if (t > w[0]) chars = m.range.first + ((t - w[0]).toFloat() / max(1L, w[1] - w[0]) * m.value.length).toInt()
            break
        }
        return chars
    }

}
