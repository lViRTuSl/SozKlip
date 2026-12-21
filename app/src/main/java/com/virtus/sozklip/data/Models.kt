package com.virtus.sozklip.data

/** words: sözdeki her kelimenin [başlangıç, bitiş] ms'si (text.split boşluk sırasıyla); boşsa satır boyunca eşit dolar. */
data class LyricLine(val text: String, val startMs: Long = -1, val endMs: Long = -1, val words: List<LongArray> = emptyList())

enum class Motion { ZOOM_IN, ZOOM_OUT, PAN_LEFT, PAN_RIGHT, PAN_UP, PAN_DOWN;
    companion object {
        fun parse(s: String?): Motion = entries.firstOrNull { it.name.equals(s?.trim(), true) } ?: ZOOM_IN
    }
}

enum class SceneStatus { PENDING, WORKING, DONE, FAILED }

data class Scene(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val lyrics: String,
    val prompt: String = "",
    val motion: Motion = Motion.ZOOM_IN,
    val imagePath: String? = null,
    val framesDir: String? = null,
    val userPhoto: Boolean = false,
    val status: SceneStatus = SceneStatus.PENDING,
    val source: String = "",
    val error: String? = null,
)

enum class Aspect(val w: Int, val h: Int, val label: String, val composition: String) {
    PORTRAIT(1080, 1920, "9:16", "vertical 9:16 composition"),
    LANDSCAPE(1920, 1080, "16:9", "wide 16:9 cinematic composition"),
    SQUARE(1080, 1080, "1:1", "square 1:1 composition"),
}

data class VisualStyle(val label: String, val desc: String)

val STYLES = listOf(
    VisualStyle("Sinematik", "cinematic film still, anamorphic lens, dramatic lighting, shallow depth of field, rich color grading"),
    VisualStyle("Gerçekçi", "photorealistic photograph, natural light, 85mm lens, fine detail"),
    VisualStyle("Anime", "anime key visual, studio quality, vibrant colors, detailed painted background"),
    VisualStyle("Neon", "neon noir night, glowing signs, rain reflections, synthwave palette"),
    VisualStyle("Sulu boya", "soft watercolor painting, paper texture, gentle washes of color"),
    VisualStyle("Retro 80'ler", "1980s retro film look, VHS grain, warm faded colors"),
    VisualStyle("3D animasyon", "3D animated feature film style, soft global illumination, expressive characters"),
    VisualStyle("Karakalem", "charcoal pencil drawing, dramatic shading, monochrome"),
)
