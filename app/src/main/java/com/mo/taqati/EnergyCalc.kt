package com.mo.taqati

import java.time.LocalDateTime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kotlin port of the energy score that app/src/main/assets/index.html computes in update().
 * Keep the two in sync: index.html builds the same value from sleep, wake time, sleep quality,
 * steps, nap, work minutes, cardio minutes, strength minutes and RPE.
 */
object EnergyCalc {

    fun score(
        sleepHours: Double,
        wakeMinutes: Int,
        quality: Int,
        steps: Long,
        napMinutes: Int,
        workMinutes: Int,
        cardioMinutes: Int,
        strengthMinutes: Int,
        rpe: Int,
        now: LocalDateTime
    ): Int {
        val wakeH = wakeMinutes / 60.0
        val awake = ((now.hour + now.minute / 60.0) - wakeH + 24.0) % 24.0
        val start = min(sleepHours / 8.0, 1.0) * 85.0 + quality
        val nap = min(napMinutes.toDouble().coerceIn(0.0, 600.0), 90.0) / 9.0
        val effort = (workMinutes.coerceIn(0, 900) + cardioMinutes.coerceIn(0, 900) +
            strengthMinutes.coerceIn(0, 900)) / 60.0 * rpe.coerceIn(1, 10) * 1.3
        val raw = start - awake * 1.8 - steps.coerceIn(0L, 60000L) / 1000.0 * 1.5 + nap - effort
        return max(0.0, min(100.0, raw)).roundToInt()
    }
}
