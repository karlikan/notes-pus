package com.radionanny.zametki.rtc

/** Адаптация битрейта Opus под качество канала: быстро снижаем при потерях, медленно повышаем. */
object AdaptiveBitrate {
    const val MIN_BPS = 16_000

    data class Step(val bitrate: Int, val goodStreak: Int)

    fun next(current: Int, max: Int, lossPercent: Double, rttMs: Int, goodStreak: Int): Step {
        val min = minOf(MIN_BPS, max)
        return when {
            lossPercent > 5.0 || rttMs > 600 -> Step(maxOf(min, (current * 0.75).toInt()), 0)
            lossPercent < 1.0 && rttMs < 300 ->
                if (goodStreak + 1 >= 3) Step(minOf(max, (current * 1.12).toInt() + 1), 0) else Step(current, goodStreak + 1)
            else -> Step(current, 0)
        }
    }
}
