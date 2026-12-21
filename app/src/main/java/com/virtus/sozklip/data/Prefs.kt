package com.virtus.sozklip.data

import android.content.Context

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("sozklip", Context.MODE_PRIVATE)
    var apiKey: String
        get() = p.getString("apiKey", "") ?: ""
        set(v) = p.edit().putString("apiKey", v.trim()).apply()
    var textModel: String
        get() = p.getString("textModel", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        set(v) = p.edit().putString("textModel", v.trim()).apply()
    var imageModel: String
        get() = p.getString("imageModel", "gemini-2.5-flash-image") ?: "gemini-2.5-flash-image"
        set(v) = p.edit().putString("imageModel", v.trim()).apply()
    var cfAccount: String
        get() = p.getString("cfAccount", "") ?: ""
        set(v) = p.edit().putString("cfAccount", v.trim()).apply()
    var cfToken: String
        get() = p.getString("cfToken", "") ?: ""
        set(v) = p.edit().putString("cfToken", v.trim()).apply()
    var pollKey: String
        get() = p.getString("pollKey", "") ?: ""
        set(v) = p.edit().putString("pollKey", v.trim()).apply()
    var localImages: Boolean
        get() = p.getBoolean("localImages", false)
        set(v) = p.edit().putBoolean("localImages", v).apply()
    var pcHost: String
        get() = p.getString("pcHost", "") ?: ""
        set(v) = p.edit().putString("pcHost", v.trim()).apply()
    var groqKey: String
        get() = p.getString("groqKey", "") ?: ""
        set(v) = p.edit().putString("groqKey", v.trim()).apply()
    // 2026-12-21: varsayılan bulut akışı; bilgisayar isteğe bağlı (bir kez kapatılır)
    var usePc: Boolean
        get() = if (!p.getBoolean("cloudDefault1", false)) { p.edit().putBoolean("cloudDefault1", true).putBoolean("usePc", false).apply(); false }
                else p.getBoolean("usePc", false)
        set(v) = p.edit().putBoolean("usePc", v).apply()
    var llmModel: String
        get() = p.getString("llmModel", "") ?: ""
        set(v) = p.edit().putString("llmModel", v).apply()
    var pcVideo: Boolean
        get() = p.getBoolean("pcVideo", false)
        set(v) = p.edit().putBoolean("pcVideo", v).apply()
    var jobSeen: String
        get() = p.getString("jobSeen", "{}") ?: "{}"
        set(v) = p.edit().putString("jobSeen", v).apply()
    var preferNano: Boolean
        get() = p.getBoolean("preferNano", true)
        set(v) = p.edit().putBoolean("preferNano", v).apply()
}
