package com.virtus.sozklip.ai

import android.graphics.BitmapFactory
import com.virtus.sozklip.data.Kind
import com.virtus.sozklip.data.Prefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

class ProviderDown(msg: String) : Exception(msg)

/** Etkin görsel sağlayıcılarını Ayarlar'daki sırayla dener; kota/anahtar sorunu olanı o tur için atlar. */
class ImageGen(private val ai: CloudAi, private val prefs: Prefs, private val notify: (String) -> Unit) {
    private val off = HashSet<String>()
    private val gate = Mutex()
    private var lastCall = 0L

    fun reset() = off.clear()

    suspend fun generate(prompt: String, w: Int, h: Int, seed: Int, out: File): String = gate.withLock {
        var list = prefs.active(Kind.IMAGE).filter { it.id !in off }
        // hepsi dakikalık sınırdaysa en yakın açılışı bekle (en fazla ~5 dk)
        var waited = 0L
        while (list.isEmpty() && waited < 300_000) {
            val next = prefs.coolingDown(Kind.IMAGE).filter { it.id !in off }.minOfOrNull { prefs.exhaustedUntil(it) } ?: break
            val ms = (next - System.currentTimeMillis()).coerceIn(1_000, 300_000)
            notify("Görsel servisleri kısa süreli sınırda; ${ms / 1000} sn bekleniyor")
            delay(ms + 500); waited += ms
            list = prefs.active(Kind.IMAGE).filter { it.id !in off }
        }
        if (list.isEmpty()) throw ProviderDown("Ayarlar'da çalışan görsel servisi kalmadı")
        val errors = mutableListOf<String>()
        var failed: String? = null
        for (pr in list) {
            failed?.let { notify("$it; ${pr.name} kullanılıyor"); failed = null }
            for (attempt in 0 until 3) {
                // Pollinations anahtarsız kullanımda istekler arası ~15 sn ister
                val gap = if (pr.id == "pollinations" && prefs.key(pr).isBlank()) 16000 else 2000
                val wait = lastCall + gap - System.currentTimeMillis(); if (wait > 0) delay(wait)
                lastCall = System.currentTimeMillis()
                try {
                    val b = ai.image(pr, prompt, w, h, seed)
                    if (isImage(b)) { out.writeBytes(b); return@withLock pr.name }
                    errors += "${pr.name}: geçersiz görsel"; break
                } catch (e: HttpError) {
                    errors += "${pr.name}: ${e.message}"
                    if (Limits.classify(e.code, e.raw) == Limits.Hit.SHORT) break // kısa sınır: sıradakine geç, süre dolunca geri gelir
                    if (e.code in 400..499 && e.code != 408) { off += pr.id; break } // anahtar/kota/istek sorunu
                    if (attempt == 2) off += pr.id else delay(4000L shl attempt)
                } catch (e: GeminiException) {
                    errors += "${pr.name}: ${e.message}"
                    if (Limits.classify(e.code, e.raw) == Limits.Hit.SHORT) break
                    if (e.code in 400..499 || attempt == 2) { off += pr.id; break }
                    delay(4000L shl attempt)
                } catch (e: IOException) {
                    errors += "${pr.name}: bağlantı (${e.javaClass.simpleName})"
                    if (attempt == 2) off += pr.id else delay(3000)
                } catch (e: Exception) {
                    errors += "${pr.name}: ${e.message}"; off += pr.id; break
                }
            }
            failed = "${pr.name} çalışmadı (${errors.lastOrNull()?.substringAfter(": ")?.take(70) ?: "hata"})"
        }
        if (prefs.active(Kind.IMAGE).none { it.id !in off } && prefs.coolingDown(Kind.IMAGE).none { it.id !in off })
            throw ProviderDown("Görsel servisleri çalışmadı: ${errors.distinct().takeLast(4).joinToString("; ")}")
        throw Exception(errors.lastOrNull() ?: "görsel üretilemedi")
    }

    private fun isImage(b: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outWidth > 0
    }
}
