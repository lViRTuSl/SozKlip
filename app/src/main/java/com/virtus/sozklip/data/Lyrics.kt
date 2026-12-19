package com.virtus.sozklip.data

object Lyrics {
    private val tag = Regex("""\[(\d+):(\d+(?:[.:]\d+)?)]""")
    // [Chorus], (Verse 2), [Instrumental] gibi bölüm etiketleri
    private val section = Regex("""^\s*[\[(][^\])]*[\])]\s*$""")

    fun isLrc(t: String) = t.lines().count { tag.containsMatchIn(it) } >= 2

    fun parse(text: String): List<LyricLine> {
        if (isLrc(text)) {
            val raw = mutableListOf<Pair<Long, String>>()
            text.lines().forEach { line ->
                val times = tag.findAll(line).map {
                    it.groupValues[1].toLong() * 60000 + (it.groupValues[2].replace(':', '.').toDouble() * 1000).toLong()
                }.toList()
                val body = line.replace(tag, "").trim()
                if (times.isNotEmpty() && body.isNotEmpty() && !section.matches(body)) times.forEach { raw += it to body }
            }
            raw.sortBy { it.first }
            return raw.mapIndexed { i, (s, t) ->
                val next = raw.getOrNull(i + 1)?.first ?: (s + 5000)
                LyricLine(t, s, minOf(next, s + 7000))
            }
        }
        return text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !section.matches(it) }
            .map { LyricLine(it) }
    }

    /** Zamanı olmayan sözleri şarkıya karakter uzunluğuna göre yayar (yedek yöntem). */
    fun distribute(lines: List<LyricLine>, durationMs: Long): List<LyricLine> {
        if (lines.isEmpty()) return lines
        val start = minOf((durationMs * 0.05).toLong(), 10_000L)
        val end = (durationMs * 0.95).toLong()
        val weights = lines.map { it.text.length.coerceAtLeast(8).toDouble() }
        val total = weights.sum()
        var t = start.toDouble()
        return lines.mapIndexed { i, l ->
            val d = (end - start) * weights[i] / total
            val s = t.toLong(); t += d
            l.copy(startMs = s, endMs = t.toLong())
        }
    }

    fun fmt(ms: Long): String = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
}
