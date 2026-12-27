package com.mo.taqati

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One place that reads Samsung Health (Health Connect) for both the page and the widget.
 * Values it cannot read are null, so callers fall back to what the user entered by hand.
 */
data class HealthSnapshot(
    val steps: Long?,
    val nap: Int?,
    val cardio: Int?,
    val strength: Int?,
    val sleepHours: Double?,
    val wakeMinutes: Int?,
    val info: List<String>
)

object HealthReader {

    const val BG_PERMISSION = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    private val readPermissions = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class)
    )

    fun permissions(): Set<String> = readPermissions

    /** Reads today's numbers. Returns null when Health Connect is missing or (for background) not allowed. */
    suspend fun read(ctx: Context, requireBackground: Boolean): HealthSnapshot? {
        if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) return null
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        if (requireBackground && BG_PERMISSION !in granted) return null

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

        val info = mutableListOf<String>()
        fun can(type: kotlin.reflect.KClass<out Record>) = HealthPermission.getReadPermission(type) in granted
        val today = TimeRangeFilter.between(midnight, now)
        if (can(DistanceRecord::class)) client.aggregate(AggregateRequest(
            setOf(DistanceRecord.DISTANCE_TOTAL), today))[DistanceRecord.DISTANCE_TOTAL]
            ?.let { info += "المسافة: %.1f كم".format(it.inKilometers) }
        if (can(TotalCaloriesBurnedRecord::class)) client.aggregate(AggregateRequest(
            setOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL), today))[TotalCaloriesBurnedRecord.ENERGY_TOTAL]
            ?.let { info += "السعرات المحروقة: ${it.inKilocalories.toInt()}" }
        if (can(HeartRateRecord::class)) {
            val hr = client.aggregate(AggregateRequest(
                setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX), today))
            hr[HeartRateRecord.BPM_AVG]?.let {
                info += "متوسط النبض: $it، الأعلى: ${hr[HeartRateRecord.BPM_MAX]}"
            }
        }
        val month = TimeRangeFilter.between(now.minus(Duration.ofDays(30)), now)
        if (can(OxygenSaturationRecord::class)) client.readRecords(
            ReadRecordsRequest(OxygenSaturationRecord::class, month, ascendingOrder = false, pageSize = 1))
            .records.firstOrNull()?.let { info += "آخر أكسجين: ${it.percentage.value.toInt()}%" }
        if (can(WeightRecord::class)) client.readRecords(
            ReadRecordsRequest(WeightRecord::class, month, ascendingOrder = false, pageSize = 1))
            .records.firstOrNull()?.let { info += "الوزن: %.1f كجم".format(it.weight.inKilograms) }
        if (can(BodyFatRecord::class)) client.readRecords(
            ReadRecordsRequest(BodyFatRecord::class, month, ascendingOrder = false, pageSize = 1))
            .records.firstOrNull()?.let { info += "نسبة الدهون: ${it.percentage.value}%" }

        return HealthSnapshot(steps, nap, cardio, strength, sleepHours, wakeMinutes, info)
    }
}
