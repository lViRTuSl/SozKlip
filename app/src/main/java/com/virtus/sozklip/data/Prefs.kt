package com.virtus.sozklip.data

import android.content.Context

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("sozklip", Context.MODE_PRIVATE)

    init { // eski sürümlerdeki anahtarları yeni sağlayıcı alanlarına taşı (bir kez)
        if (!p.getBoolean("migrated6", false)) {
            val e = p.edit()
            fun mv(old: String, new: String) { p.getString(old, null)?.takeIf { it.isNotBlank() }?.let { e.putString(new, it) } }
            mv("apiKey", "k_gemini"); mv("groqKey", "k_groq"); mv("cfToken", "k_cloudflare"); mv("cfAccount", "x_cloudflare"); mv("pollKey", "k_pollinations")
            listOf("usePc", "pcHost", "pcVideo", "llmModel", "jobSeen", "localImages", "preferNano", "cloudDefault1", "apiKey", "groqKey",
                "cfToken", "cfAccount", "pollKey", "textModel", "imageModel").forEach { e.remove(it) }
            e.putBoolean("migrated6", true).apply()
        }
    }

    fun key(pr: Provider): String = p.getString("k_" + (pr.keyFrom ?: pr.id), "") ?: ""
    fun setKey(pr: Provider, v: String) = p.edit().putString("k_" + (pr.keyFrom ?: pr.id), v.trim()).apply()
    fun extra(pr: Provider): String = p.getString("x_" + pr.id, "") ?: ""
    fun setExtra(pr: Provider, v: String) = p.edit().putString("x_" + pr.id, v.trim()).apply()
    fun model(pr: Provider): String = (p.getString("m_" + pr.id, "") ?: "").ifBlank { pr.defModel }
    fun setModel(pr: Provider, v: String) = p.edit().putString("m_" + pr.id, v.trim()).apply()
    fun on(pr: Provider): Boolean = p.getBoolean("on_" + pr.id, pr.defOn)
    fun setOn(pr: Provider, v: Boolean) = p.edit().putBoolean("on_" + pr.id, v).apply()

    /** Etkin ve gerekli anahtarları girilmiş mi? */
    fun usable(pr: Provider): Boolean =
        on(pr) && (!pr.needsKey || key(pr).isNotBlank()) && (pr.extraLabel == null || extra(pr).isNotBlank())

    /** Etkin, anahtarı tam ve kotası bitmemiş olanlar (sırayla). */
    fun active(kind: Kind): List<Provider> = Providers.all.filter { it.kind == kind && usable(it) && !exhausted(it) }
        .sortedBy { if (recentFail(it)) 1 else 0 } // son 15 dakikada hata vereni sona al (en uygun olan önce)
    /** Etkin ama kısa süreli (≤5 dk) sınırda bekleyenler. */
    fun coolingDown(kind: Kind): List<Provider> = Providers.all.filter {
        it.kind == kind && usable(it) && exhausted(it) && exhaustedUntil(it) - System.currentTimeMillis() <= 300_000
    }
    fun recentFail(pr: Provider): Boolean = lastError(pr).isNotBlank() && System.currentTimeMillis() - p.getLong("ut_" + pr.id, 0) < 15 * 60_000

    // ---------- kullanım sayacı (uygulamanın kendi kaydı) ----------
    private fun today() = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()
    fun usedToday(pr: Provider): Int = if (p.getString("ud_" + pr.id, "") == today()) p.getInt("uc_" + pr.id, 0) else 0
    fun countUse(pr: Provider) = p.edit().putString("ud_" + pr.id, today()).putInt("uc_" + pr.id, usedToday(pr) + 1).putString("ue_" + pr.id, "").apply()
    fun lastError(pr: Provider): String = p.getString("ue_" + pr.id, "") ?: ""
    fun setError(pr: Provider, msg: String) = p.edit().putString("ue_" + pr.id, msg.take(160)).putLong("ut_" + pr.id, System.currentTimeMillis()).apply()
    fun exhausted(pr: Provider): Boolean = p.getLong("ux_" + pr.id, 0) > System.currentTimeMillis()
    fun exhaustedUntil(pr: Provider): Long = p.getLong("ux_" + pr.id, 0)
    /** Kota bitti: sağlayıcının günlük sıfırlanmasına kadar atlanır (Gemini: Pasifik gece yarısı ≈ 08:00 UTC, diğerleri 00:00 UTC). */
    fun markExhausted(pr: Provider) {
        val now = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
        var reset = now.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).plusHours(if (pr.id.startsWith("gemini")) 8 else 0)
        while (!reset.isAfter(now)) reset = reset.plusDays(1)
        p.edit().putLong("ux_" + pr.id, reset.toInstant().toEpochMilli()).apply()
    }
    /** Dakikalık sınır: yalnız kısa süre atlanır. */
    fun markCooldown(pr: Provider, ms: Long) = p.edit().putLong("ux_" + pr.id, System.currentTimeMillis() + ms).apply()
    fun clearExhausted(pr: Provider) = p.edit().remove("ux_" + pr.id).apply()
    fun remote(pr: Provider): String = p.getString("ur_" + pr.id, "") ?: ""
    fun setRemote(pr: Provider, v: String) = p.edit().putString("ur_" + pr.id, v).apply()
}
