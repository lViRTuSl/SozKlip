package com.virtus.sozklip

import com.virtus.sozklip.ai.Limits
import com.virtus.sozklip.ai.Planner
import com.virtus.sozklip.ai.RetryPolicy
import com.virtus.sozklip.data.*
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    // 1) yeniden deneme yalnız bir kez
    @Test fun retryOnlyOnce() {
        assertEquals(listOf(1, 2), RetryPolicy.targets(listOf(1, 2), 1))
        assertTrue(RetryPolicy.targets(listOf(1, 2), 0).isEmpty())
    }

    // 3) dakikalık sınır günü kapatmasın, günlük kota kapatsın
    @Test fun limitsShortVsDay() {
        val groqTpm = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Used 7000. Please try again in 7.5s."
        val groqRpd = "Rate limit reached for model `openai/gpt-oss-120b` on requests per day (RPD): Limit 1000, Used 1000."
        val gemMin = "Quota exceeded for metric: generate_content_free_tier_requests, quotaId: GenerateRequestsPerMinutePerProjectPerModel-FreeTier"
        val gemDay = "Quota exceeded for metric: generate_content_free_tier_requests, quotaId: GenerateRequestsPerDayPerProjectPerModel-FreeTier"
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, groqTpm))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, groqRpd))
        assertEquals(Limits.Hit.SHORT, Limits.classify(429, gemMin))
        assertEquals(Limits.Hit.DAY, Limits.classify(429, gemDay))
        assertEquals(Limits.Hit.DAY, Limits.classify(402, ""))
        assertEquals(Limits.Hit.DAY, Limits.classify(400, "Insufficient balance"))
        assertEquals(Limits.Hit.NONE, Limits.classify(500, "server error"))
        assertEquals(Limits.Hit.NONE, Limits.classify(401, "invalid api key"))
        assertEquals(7500L, Limits.cooldownMs(null, groqTpm))
        assertEquals(30_000L, Limits.cooldownMs("30", ""))
        assertEquals(60_000L, Limits.cooldownMs(null, "slow down"))
    }

    // 4) Whisper ayrı sayaç, aynı anahtar
    @Test fun whisperSeparateCounter() {
        val w = Providers.whisper
        assertNotEquals("groq", w.id)
        assertEquals("groq", w.keyFrom)
        assertEquals(Kind.TEXT, w.kind)
    }

    // 5) kadraj ve "yazı yok" talimatları kesilmez
    @Test fun promptKeepsRules() {
        val sc = Scene(0, 0, 5000, "söz", prompt = "a lonely woman on a cliff at dusk, wind in her hair, ".repeat(30))
        val p = Planner.finalPrompt(sc, "Bible: a woman in her thirties with long dark hair, red coat. ".repeat(40), "cinematic photo", Aspect.LANDSCAPE)
        assertTrue(p.length <= Planner.MAX_PROMPT)
        assertTrue(p.contains(Planner.FRAMING))
        assertTrue(p.endsWith(Planner.NO_TEXT))
        val short = Planner.finalPrompt(sc.copy(prompt = "a man walking"), "short bible", "style", Aspect.LANDSCAPE)
        assertTrue(short.contains("short bible") && short.startsWith("a man walking"))
        assertFalse(Planner.finalPrompt(sc.copy(prompt = "she sings \"kalbim kırıldı\" softly"), "", "s", Aspect.SQUARE).contains("kalbim"))
    }

    // 11) proje kaydı: geri okunur, yarıda kalan sahne yeniden denenebilir
    @Test fun projectRoundTrip() {
        val snap = Snapshot("a.mp3", "Başlık", 180_000, "söz 1\nsöz 2", "ekstra", 2, Aspect.PORTRAIT, false, "bible", "info",
            listOf(LyricLine("söz 1", 1000, 2000, listOf(longArrayOf(1000, 1500), longArrayOf(1500, 2000)))),
            listOf(Scene(0, 0, 6000, "söz 1", "p0", Motion.PAN_LEFT, "/x/0.jpg", null, false, SceneStatus.DONE, "Cloudflare"),
                Scene(1, 6000, 12000, "", "p1", status = SceneStatus.WORKING)))
        val back = ProjectJson.read(ProjectJson.write(snap))
        assertEquals(snap.songTitle, back.songTitle)
        assertEquals(Aspect.PORTRAIT, back.aspect)
        assertFalse(back.karaoke)
        assertEquals(1500L, back.lines[0].words[0][1])
        assertEquals(snap.scenes[0], back.scenes[0])
        assertEquals(SceneStatus.FAILED, back.scenes[1].status)
        assertEquals("yarıda kaldı", back.scenes[1].error)
    }
}
