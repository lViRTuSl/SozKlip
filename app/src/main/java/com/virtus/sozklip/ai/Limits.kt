package com.virtus.sozklip.ai

/** Servis hatasının ne kadar süre engel olduğunu ayırt eder (Android'den bağımsız, birim testli). */
object Limits {
    enum class Hit { NONE, SHORT, DAY }

    private val daily = listOf("per day", "perday", "per_day", "daily", "(rpd)", "(tpd)", "requests per day", "tokens per day")
    private val money = listOf("insufficient", "credit", "balance", "billing", "payment required")

    /** SHORT: dakikalık/anlık sınır, kısa beklemeyle geçer. DAY: günlük kota ya da bakiye bitti. */
    fun classify(code: Int, msg: String): Hit {
        val m = msg.lowercase()
        if (code == 402) return Hit.DAY
        if (code in 400..499 && money.any { it in m }) return Hit.DAY
        if (code == 429) return if (daily.any { it in m }) Hit.DAY else Hit.SHORT
        if (code in 400..499 && ("quota" in m || "exceeded" in m)) return if (daily.any { it in m } || "per minute" !in m && "perminute" !in m) Hit.DAY else Hit.SHORT
        return Hit.NONE
    }

    /** Retry-After başlığı ya da "try again in 7.5s" metninden bekleme süresi (5 sn – 5 dk, bilinmiyorsa 60 sn). */
    fun cooldownMs(retryAfter: String?, msg: String): Long {
        retryAfter?.trim()?.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceIn(5_000, 300_000) }
        Regex("(?i)(?:try again|retry) in ([0-9.]+)\\s*(ms|s|m)").find(msg)?.let {
            val v = it.groupValues[1].toDoubleOrNull() ?: return 60_000
            val ms = when (it.groupValues[2].lowercase()) { "ms" -> v; "m" -> v * 60_000; else -> v * 1000 }
            return ms.toLong().coerceIn(5_000, 300_000)
        }
        Regex("(?i)retryDelay\"?\\s*:\\s*\"([0-9.]+)s").find(msg)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceIn(5_000, 300_000) }
        return 60_000
    }
}

/** Başarısız sahneleri yalnız bir kez yeniden dener (sonsuz döngü olmasın). */
object RetryPolicy {
    fun targets(failed: List<Int>, retriesLeft: Int): List<Int> = if (retriesLeft > 0) failed else emptyList()
}
