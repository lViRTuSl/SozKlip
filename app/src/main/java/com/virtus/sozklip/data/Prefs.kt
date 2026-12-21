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

    fun active(kind: Kind): List<Provider> = Providers.all.filter { it.kind == kind && usable(it) }
}
