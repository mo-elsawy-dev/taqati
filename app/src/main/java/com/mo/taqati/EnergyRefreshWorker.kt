package com.mo.taqati

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * Refreshes the widget: reads Health Connect, combines it with the inputs the page saved,
 * computes the energy score with EnergyCalc and stores the reading for the widget.
 * If a background Health Connect read is not allowed it stores a reading from the last known
 * values instead, so the widget always shows something with its timestamp.
 *
 * Runs on demand (app open, page change, manual sync) and every 15 minutes in the background.
 */
class EnergyRefreshWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        try {
            val store = TaqatiStore(ctx)
            val inputs = store.inputs()
            var steps = inputs.steps
            var nap = inputs.nap
            var cardio = inputs.cardio
            var strength = inputs.strength
            var sleepHours = inputs.sleepHours
            var wakeMinutes = inputs.wakeMinutes
            var live = false
            val snap = try {
                HealthReader.read(ctx, requireBackground = true)
            } catch (_: Exception) {
                null
            }
            if (snap != null) {
                live = true
                snap.steps?.let { steps = it }
                snap.nap?.let { nap = it }
                snap.cardio?.let { cardio = it }
                snap.strength?.let { strength = it }
                snap.sleepHours?.let { sleepHours = it }
                snap.wakeMinutes?.let { wakeMinutes = it }
            }
            val now = LocalDateTime.now()
            val score = EnergyCalc.score(sleepHours, wakeMinutes, inputs.quality, steps, nap,
                inputs.work, cardio, strength, inputs.rpe, now)
            val day = if (now.hour * 60 + now.minute < wakeMinutes) now.toLocalDate().minusDays(1) else now.toLocalDate()
            store.recordSnapshot(score, System.currentTimeMillis(), day.toString(), live)
            if (live) store.setLastSync(System.currentTimeMillis(), true)
            EnergyWidgetProvider.refresh(ctx)
        } catch (_: Exception) {
        }
        return Result.success()
    }

    companion object {
        const val BG_PERMISSION = HealthReader.BG_PERMISSION

        fun enqueue(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniqueWork("energy-refresh",
                    ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<EnergyRefreshWorker>().build())
            } catch (_: Exception) {
            }
        }

        /** 15 minutes is Android's minimum for periodic work; the widget's 30-minute update stays as a backstop. */
        fun schedulePeriodic(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("energy-periodic",
                    ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<EnergyRefreshWorker>(15, TimeUnit.MINUTES).build())
            } catch (_: Exception) {
            }
        }
    }
}
