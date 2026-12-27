package com.mo.taqati

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Refreshes the widget: reads Health Connect, combines it with the inputs the page saved,
 * computes the energy score with EnergyCalc and stores the reading for the widget.
 * If a background Health Connect read is not allowed it stores a reading from the last known
 * values instead, so the widget always shows something with its timestamp.
 */
class EnergyRefreshWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = TaqatiStore(ctx)
        val inputs = store.inputs()
        var steps = inputs.steps
        var nap = inputs.nap
        var cardio = inputs.cardio
        var strength = inputs.strength
        var sleepHours = inputs.sleepHours
        var wakeMinutes = inputs.wakeMinutes
        var live = false
        try {
            val h = readHealth(ctx)
            if (h != null) {
                live = true
                h.steps?.let { steps = it }
                h.nap?.let { nap = it }
                h.cardio?.let { cardio = it }
                h.strength?.let { strength = it }
                h.sleepHours?.let { sleepHours = it }
                h.wakeMinutes?.let { wakeMinutes = it }
            }
        } catch (_: Exception) {
        }
        try {
            val now = LocalDateTime.now()
            val score = EnergyCalc.score(sleepHours, wakeMinutes, inputs.quality, steps, nap,
                inputs.work, cardio, strength, inputs.rpe, now)
            val day = if (now.hour * 60 + now.minute < wakeMinutes) now.toLocalDate().minusDays(1) else now.toLocalDate()
            store.recordSnapshot(score, System.currentTimeMillis(), day.toString(), live)
            EnergyWidgetProvider.refresh(ctx)
        } catch (_: Exception) {
        }
        return Result.success()
    }

    private data class Health(
        val steps: Long?,
        val nap: Int?,
        val cardio: Int?,
        val strength: Int?,
        val sleepHours: Double?,
        val wakeMinutes: Int?
    )

    private suspend fun readHealth(ctx: Context): Health? {
        if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) return null
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        if (BG_PERMISSION !in granted) return null
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val midnight = LocalDate.now().atStartOfDay(zone).toInstant()
        var steps: Long? = null
        var nap: Int? = null
        var cardio: Int? = null
        var strength: Int? = null
        var sleepHours: Double? = null
        var wakeMinutes: Int? = null

        if (HealthPermission.getReadPermission(StepsRecord::class) in granted) {
            steps = client.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(midnight, now)))[StepsRecord.COUNT_TOTAL] ?: 0L
        }
        if (HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted) {
            val sessions = client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class,
                TimeRangeFilter.between(midnight, now))).records
            val strengthTypes = setOf(
                ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
                ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
                ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS)
            val light = setOf(
                ExerciseSessionRecord.EXERCISE_TYPE_YOGA,
                ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING)
            fun minutes(list: List<ExerciseSessionRecord>) =
                list.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }.toInt()
            strength = minutes(sessions.filter { it.exerciseType in strengthTypes })
            cardio = minutes(sessions.filter { it.exerciseType !in strengthTypes && it.exerciseType !in light })
        }
        if (HealthPermission.getReadPermission(SleepSessionRecord::class) in granted) {
            val nights = client.readRecords(ReadRecordsRequest(SleepSessionRecord::class,
                TimeRangeFilter.between(midnight.minus(Duration.ofHours(12)), now)))
                .records.filter { it.endTime.isAfter(midnight) }
            val main = nights.maxByOrNull { Duration.between(it.startTime, it.endTime) }
            if (main != null) {
                val awakeStages = setOf(SleepSessionRecord.STAGE_TYPE_AWAKE,
                    SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)
                fun asleep(s: SleepSessionRecord) = Duration.between(s.startTime, s.endTime).toMinutes() -
                    s.stages.filter { it.stage in awakeStages }
                        .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                val naps = nights.filter {
                    it != main && it.startTime.isAfter(main.endTime) &&
                        Duration.between(it.startTime, it.endTime).toMinutes() <= 180
                }
                nap = naps.sumOf { asleep(it) }.toInt()
                sleepHours = Math.round(nights.filter { it !in naps }.sumOf { asleep(it) } / 6.0) / 10.0
                val wake = main.endTime.atZone(zone)
                wakeMinutes = wake.hour * 60 + wake.minute
            }
        }
        return Health(steps, nap, cardio, strength, sleepHours, wakeMinutes)
    }

    companion object {
        const val BG_PERMISSION = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

        fun enqueue(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniqueWork("energy-refresh",
                    ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<EnergyRefreshWorker>().build())
            } catch (_: Exception) {
            }
        }

        fun schedulePeriodic(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("energy-periodic",
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<EnergyRefreshWorker>(30, TimeUnit.MINUTES).build())
            } catch (_: Exception) {
            }
        }
    }
}
