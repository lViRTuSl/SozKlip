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
    var preferNano: Boolean
        get() = p.getBoolean("preferNano", true)
        set(v) = p.edit().putBoolean("preferNano", v).apply()
}
