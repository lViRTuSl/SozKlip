package com.virtus.sozklip.ai

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation

/** Telefona gömülü Gemini Nano (ML Kit GenAI Prompt API). Desteklenmeyen cihazda sessizce devre dışı kalır. */
object NanoEngine {
    private val model by lazy { Generation.getClient() }
    @Volatile var ready: Boolean? = null
        private set

    suspend fun prepare(onStatus: (String) -> Unit = {}): Boolean {
        ready?.let { if (it) return true }
        val ok = try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> true
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    onStatus("Gemini Nano modeli indiriliyor…")
                    var done = false
                    model.download().collect { s ->
                        if (s is DownloadStatus.DownloadCompleted) done = true
                    }
                    done
                }
                else -> false
            }
        } catch (t: Throwable) { false }
        ready = ok
        return ok
    }

    suspend fun ask(prompt: String): String? = try {
        model.generateContent(prompt).candidates.firstOrNull()?.text?.trim()?.ifEmpty { null }
    } catch (t: Throwable) { null }
}
