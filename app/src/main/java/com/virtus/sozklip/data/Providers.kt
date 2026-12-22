package com.virtus.sozklip.data

enum class Kind(val title: String) { TEXT("Metin (sahne yazımı)"), IMAGE("Görsel"), VIDEO("Video (sahneler hareketli AI video olur)") }

/** Uygulamanın kullanabildiği bulut yapay zekaları. Sıra = deneme sırası (yedek zinciri). */
data class Provider(
    val id: String, val kind: Kind, val name: String, val price: String,
    val url: String, val steps: String, val defModel: String = "",
    val needsKey: Boolean = true, val keyFrom: String? = null, val extraLabel: String? = null, val defOn: Boolean = false,
)

object Providers {
    val all = listOf(
        // ---- metin ----
        Provider("gemini", Kind.TEXT, "Google Gemini", "Ücretsiz katman", "https://aistudio.google.com/apikey",
            "1. Google hesabınla aç.\n2. \"Create API key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.\nSözleri şarkıya zamanlamak için de kullanılır.",
            "gemini-flash-latest", defOn = true),
        Provider("groq", Kind.TEXT, "Groq", "Ücretsiz katman", "https://console.groq.com/keys",
            "1. Ücretsiz hesap aç ya da giriş yap.\n2. \"Create API Key\"e bas.\n3. Anahtar bir kez gösterilir; kopyalayıp yapıştır.",
            "openai/gpt-oss-120b", defOn = true),
        Provider("openrouter", Kind.TEXT, "OpenRouter", "Ücretsiz modeller + ücretli", "https://openrouter.ai/keys",
            "1. Hesap aç ya da giriş yap.\n2. Keys sayfasında \"Create Key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.\nÜcretsiz kullanmak için model adının sonuna :free eklenmiş bir model yaz.",
            "openrouter/auto"),
        Provider("mistral", Kind.TEXT, "Mistral", "Ücretsiz deneme planı", "https://console.mistral.ai/api-keys",
            "1. Hesap aç, bir plan seç (ücretsiz deneme planı var).\n2. API Keys sayfasında \"Create new key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "mistral-small-latest"),
        Provider("openai", Kind.TEXT, "OpenAI (ChatGPT)", "Ücretli", "https://platform.openai.com/api-keys",
            "1. platform.openai.com'da giriş yap ve faturalandırmaya kredi ekle.\n2. API keys sayfasında \"Create new secret key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "gpt-5-mini"),
        Provider("anthropic", Kind.TEXT, "Anthropic Claude", "Ücretli", "https://console.anthropic.com/settings/keys",
            "1. Claude Console'da giriş yap ve kredi ekle.\n2. API Keys sayfasında \"Create Key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "claude-haiku-5-5"),
        Provider("deepseek", Kind.TEXT, "DeepSeek", "Ücretli (ucuz)", "https://platform.deepseek.com/api_keys",
            "1. Hesap aç ve bakiye yükle.\n2. API Keys sayfasında \"Create new API key\"e bas.\n3. Anahtarı kopyalayıp yapıştır.",
            "deepseek-chat"),
        // ---- görsel ----
        Provider("cloudflare", Kind.IMAGE, "Cloudflare Workers AI (FLUX)", "Ücretsiz: günde ~170 görsel", "https://dash.cloudflare.com/sign-up/workers-and-pages",
            "1. Ücretsiz Cloudflare hesabı aç ya da giriş yap.\n2. Sol menüde AI > Workers AI'yi aç.\n3. \"Use REST API\"ye bas.\n4. \"Account ID\"yi kopyalayıp Account ID alanına yapıştır.\n5. \"Create a Workers AI API Token\" > \"Create API Token\" > \"Copy API Token\"; bunu anahtar alanına yapıştır.",
            "@cf/black-forest-labs/flux-1-schnell", extraLabel = "Account ID", defOn = true),
        Provider("pollinations", Kind.IMAGE, "Pollinations (FLUX)", "Ücretsiz, anahtarsız", "https://enter.pollinations.ai",
            "Anahtarsız da çalışır (15 sn'de bir görsel). İstersen sayfada giriş yapıp anahtar oluştur ve yapıştır; daha hızlı olur.",
            "flux", needsKey = false, defOn = true),
        Provider("together", Kind.IMAGE, "Together AI (FLUX)", "Ücretli (ucuz)", "https://api.together.ai/settings/api-keys",
            "1. Hesap aç ya da giriş yap.\n2. Settings > API Keys'te anahtarını kopyala.\n3. Buraya yapıştır.",
            "black-forest-labs/FLUX.1-schnell"),
        Provider("fal", Kind.IMAGE, "fal.ai", "Ücretli", "https://fal.ai/dashboard/keys",
            "1. Hesap aç ve kredi ekle.\n2. Dashboard > Keys'te \"Add key\"e bas.\n3. Anahtarı kopyalayıp yapıştır. Aynı anahtar fal video için de kullanılır.",
            "fal-ai/flux/schnell"),
        Provider("replicate", Kind.IMAGE, "Replicate", "Ücretli", "https://replicate.com/account/api-tokens",
            "1. Hesap aç ve faturalandırmayı ayarla.\n2. API tokens sayfasında token oluştur.\n3. Kopyalayıp yapıştır.",
            "black-forest-labs/flux-schnell"),
        Provider("openai_img", Kind.IMAGE, "OpenAI görsel", "Ücretli", "https://platform.openai.com/api-keys",
            "Metin bölümündeki OpenAI anahtarı kullanılır (aynı anahtar).", "gpt-image-1", keyFrom = "openai"),
        Provider("stability", Kind.IMAGE, "Stability AI", "Ücretli (başlangıç kredisi var)", "https://platform.stability.ai/account/keys",
            "1. Hesap aç ya da giriş yap.\n2. Account > API Keys'te anahtarını kopyala.\n3. Buraya yapıştır.", "core"),
        Provider("gemini_img", Kind.IMAGE, "Google Nano Banana", "Ücretli", "https://aistudio.google.com/apikey",
            "Metin bölümündeki Gemini anahtarı kullanılır. Görsel üretimi için Google hesabında faturalandırma açık olmalı.",
            "gemini-2.5-flash-image", keyFrom = "gemini"),
        // ---- video ----
        Provider("fal_video", Kind.VIDEO, "fal.ai video (Wan, LTX, Kling, Veo…)", "Ücretli: sahne başı ~0,15 $", "https://fal.ai/models?categories=image-to-video",
            "fal anahtarı kullanılır (Görsel > fal.ai). Model alanına fal sayfasındaki görselden videoya modelin adını yaz, ör. fal-ai/wan/v2.2-5b/image-to-video. Her sahnenin görseli kısa bir videoya dönüştürülür.",
            "fal-ai/wan/v2.2-5b/image-to-video", keyFrom = "fal"),
    )
    fun byId(id: String) = all.first { it.id == id }
    /** Karaoke zamanlaması (Groq Whisper): Groq anahtarını kullanır ama sayacı/kota işareti ayrıdır, metin yazımını engellemez. */
    val whisper: Provider get() = byId("groq").copy(id = "groq_whisper", name = "Groq Whisper", keyFrom = "groq")
}
