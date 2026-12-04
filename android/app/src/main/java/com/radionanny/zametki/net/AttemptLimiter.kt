package com.radionanny.zametki.net

/** Ограничение числа неудачных попыток авторизации с одного адреса (защита от подбора). */
class AttemptLimiter(
    private val maxFails: Int = 5,
    private val windowMs: Long = 60_000,
    private val banMs: Long = 300_000,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val fails = HashMap<String, ArrayDeque<Long>>()
    private val bans = HashMap<String, Long>()

    @Synchronized
    fun isBlocked(key: String): Boolean {
        val until = bans[key] ?: return false
        if (now() >= until) { bans.remove(key); fails.remove(key); return false }
        return true
    }

    @Synchronized
    fun registerFailure(key: String) {
        val t = now()
        val q = fails.getOrPut(key) { ArrayDeque() }
        q.addLast(t)
        while (q.isNotEmpty() && t - q.first() > windowMs) q.removeFirst()
        if (q.size >= maxFails) bans[key] = t + banMs
    }

    @Synchronized
    fun registerSuccess(key: String) {
        fails.remove(key)
        bans.remove(key)
    }
}
