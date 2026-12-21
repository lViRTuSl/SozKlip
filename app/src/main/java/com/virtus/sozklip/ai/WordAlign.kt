package com.virtus.sozklip.ai

import com.virtus.sozklip.data.LyricLine
import java.text.Normalizer

/** Sözleri, şarkıdan çıkarılan kelime zamanlarına (Whisper) dizilim hizalamasıyla oturtur. */
object WordAlign {
    data class W(val text: String, val s: Long, val e: Long)

    fun norm(w: String): String {
        val t = w.lowercase().replace('ı', 'i').replace('ş', 's').replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o').replace('ç', 'c')
        return Normalizer.normalize(t, Normalizer.Form.NFD).replace(Regex("[^a-z0-9]"), "")
    }

    private fun sim(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length)
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        return 1.0 - d[a.length][b.length].toDouble() / maxOf(a.length, b.length)
    }

    /** Hizalanabilen kelime oranı düşükse null döner (çağıran başka yönteme geçer). */
    fun align(lines: List<LyricLine>, heard: List<W>, durationMs: Long): List<LyricLine>? {
        val toks = lines.flatMapIndexed { li, l -> l.text.split(Regex("\\s+")).filter { it.isNotBlank() }.map { li to norm(it) } }
        val hw = heard.map { norm(it.text) }
        val n = toks.size; val m = hw.size
        if (n == 0 || m == 0) return null
        // Needleman–Wunsch: eşleşme ödülü benzerliğe göre, boşluk cezası sabit
        val gap = -0.4
        val sc = Array(n + 1) { DoubleArray(m + 1) }
        val bt = Array(n + 1) { ByteArray(m + 1) }
        for (i in 1..n) { sc[i][0] = sc[i - 1][0] + gap; bt[i][0] = 1 }
        for (j in 1..m) { sc[0][j] = sc[0][j - 1] + gap; bt[0][j] = 2 }
        for (i in 1..n) for (j in 1..m) {
            val s = sim(toks[i - 1].second, hw[j - 1])
            val diag = sc[i - 1][j - 1] + if (s >= 0.55) 1.0 + s else -0.6
            val up = sc[i - 1][j] + gap; val left = sc[i][j - 1] + gap
            if (diag >= up && diag >= left) { sc[i][j] = diag; bt[i][j] = 0 } else if (up >= left) { sc[i][j] = up; bt[i][j] = 1 } else { sc[i][j] = left; bt[i][j] = 2 }
        }
        val match = arrayOfNulls<W>(n)
        var i = n; var j = m
        while (i > 0 && j > 0) when (bt[i][j].toInt()) {
            0 -> { if (sim(toks[i - 1].second, hw[j - 1]) >= 0.55) match[i - 1] = heard[j - 1]; i--; j-- }
            1 -> i--
            else -> j--
        }
        val matched = match.count { it != null }
        if (matched < n * 0.35) return null
        // eşleşmeyenleri komşu eşleşmelerin arasına yay
        val st = LongArray(n); val en = LongArray(n)
        var k = 0
        while (k < n) {
            if (match[k] != null) { st[k] = match[k]!!.s; en[k] = match[k]!!.e; k++; continue }
            var r = k; while (r < n && match[r] == null) r++
            val from = if (k > 0) en[k - 1] else (match.getOrNull(r)?.s?.minus(1500L * (r - k)) ?: 0L).coerceAtLeast(0)
            val to = if (r < n) match[r]!!.s else minOf(durationMs, from + 600L * (r - k))
            val step = (to - from).coerceAtLeast(0) / (r - k + 1)
            for (q in k until r) { st[q] = from + step * (q - k + 1) - step / 2; en[q] = st[q] + step }
            k = r
        }
        for (q in 1 until n) if (st[q] < st[q - 1]) st[q] = st[q - 1]
        var p = 0
        return lines.mapIndexed { li, l ->
            val cnt = toks.count { it.first == li }
            if (cnt == 0) return@mapIndexed l
            val ws = (p until p + cnt).map { longArrayOf(st[it], maxOf(en[it], st[it] + 120)) }
            p += cnt
            l.copy(startMs = ws.first()[0], endMs = ws.last()[1] + 200, words = ws)
        }
    }
}
