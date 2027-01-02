package com.mo.taqati

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * قراءة Samsung Health عبر Health Connect لمحرك 7.0.
 *
 * كل نوع بيانات بيتقرأ لوحده: النوع اللي Samsung Health ما بيكتبهوش بيرجع فاضي ويتسجل في missing،
 * وما بنحطش صفر مكان بيانات مش موجودة.
 */
data class RawSession(
    val daysAgo: Int = 0,
    val hoursAgo: Double = 0.0,
    val minutes: Double? = null,
    val avgHr: Double? = null
)

data class HealthSnapshot(
    val sleepHours: Double? = null,
    val sleepEfficiency: Double? = null,
    val wakeMinutes: Int? = null,
    /** ساعات النوم لكل ليلة في آخر 14 ليلة، الأقدم الأول. */
    val sleepNights: List<Double> = emptyList(),
    /** عدد جلسات النوم اللي اتدمجت في ليلة أمس. */
    val sleepSessions: Int = 0,
    /** وقت السرير للليلة المدموجة بالساعات. */
    val sleepInBed: Double? = null,
    val rhr: Double? = null,
    /** قراءة نبض الراحة اليومية لآخر 28 يوم، الأقدم الأول. */
    val rhrHistory: List<Double> = emptyList(),
    val hrv: Double? = null,
    val hrvHistory: List<Double> = emptyList(),
    val steps: Double? = null,
    val distanceKm: Double? = null,
    val exerciseMinutes: Double? = null,
    /** جلسات التمرين في آخر 28 يوم مع متوسط النبض لو النبض متاح. */
    val sessions: List<RawSession> = emptyList(),
    val available: List<String> = emptyList(),
    val missing: List<String> = emptyList()
)

object HealthReader {

    const val BG_PERMISSION = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    /** كل أنواع السجلات اللي التطبيق بيقرأها — شاشة التشخيص بتعرضها واحدة واحدة. */
    val types = listOf(
        SleepSessionRecord::class,
        RestingHeartRateRecord::class,
        HeartRateVariabilityRmssdRecord::class,
        HeartRateRecord::class,
        StepsRecord::class,
        DistanceRecord::class,
        ExerciseSessionRecord::class
    )

    val typeLabels = mapOf(
        "SleepSessionRecord" to "جلسات النوم",
        "RestingHeartRateRecord" to "نبض الراحة",
        "HeartRateVariabilityRmssdRecord" to "HRV (RMSSD)",
        "HeartRateRecord" to "النبض",
        "StepsRecord" to "الخطوات",
        "DistanceRecord" to "المسافة",
        "ExerciseSessionRecord" to "جلسات التمرين"
    )

    fun permissions(): Set<String> = types.map { HealthPermission.getReadPermission(it) }.toSet()

    private fun minuteOf(t: Instant, zone: ZoneId): Int {
        val z = t.atZone(zone)
        return z.hour * 60 + z.minute
    }

    /** يقرأ كل الأنواع المسموح بها. null = Health Connect نفسه غير متاح. */
    suspend fun read(ctx: Context, requireBackground: Boolean): HealthSnapshot? {
        if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) return null
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        if (requireBackground && BG_PERMISSION !in granted) return null

        fun can(k: kotlin.reflect.KClass<out Record>) = HealthPermission.getReadPermission(k) in granted

        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val todayStart = LocalDate.now().atStartOfDay(zone).toInstant()
        val today = TimeRangeFilter.between(todayStart, now)
        val available = ArrayList<String>()
        val missing = ArrayList<String>()

        var sleepHours: Double? = null
        var sleepEfficiency: Double? = null
        var wakeMinutes: Int? = null
        var sleepInBed: Double? = null
        var sleepSessions = 0
        val sleepNights = ArrayList<Double>()
        var rhr: Double? = null
        val rhrHistory = ArrayList<Double>()
        var hrv: Double? = null
        val hrvHistory = ArrayList<Double>()
        var steps: Double? = null
        var distanceKm: Double? = null
        var exerciseMinutes: Double? = null
        val sessions = ArrayList<RawSession>()

        // ------------------------------------------------------------- النوم
        if (can(SleepSessionRecord::class)) {
            try {
                val recs = client.readRecords(
                    ReadRecordsRequest(
                        SleepSessionRecord::class,
                        TimeRangeFilter.between(todayStart.minus(Duration.ofDays(15)), now),
                        ascendingOrder = true
                    )
                ).records
                val awakeStages = setOf(
                    SleepSessionRecord.STAGE_TYPE_AWAKE,
                    SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
                    SleepSessionRecord.STAGE_TYPE_OUT_OF_BED
                )
                // الجلسات بتتحول لفترات، والدمج بياخد اتحاد الفترات عشان المتداخل ما يتعدش مرتين
                val nights = SleepMerge.nights(
                    recs.map { r ->
                        SleepMerge.Session(
                            start = r.startTime.toEpochMilli(),
                            end = r.endTime.toEpochMilli(),
                            awake = r.stages.filter { it.stage in awakeStages }
                                .map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() }
                        )
                    }
                )
                if (nights.isEmpty()) {
                    missing.add("النوم")
                } else {
                    // كل ليلة بتتنسب لليوم اللي صحيت فيه، والقيلولة بتتحسب في نفس اليوم
                    val byDate = LinkedHashMap<LocalDate, Double>()
                    for (n in nights) {
                        val d = Instant.ofEpochMilli(n.end).atZone(zone).toLocalDate()
                        byDate[d] = (byDate[d] ?: 0.0) + n.asleepMinutes
                    }
                    for (e in byDate.entries.sortedBy { it.key }) {
                        if (e.value > 0.0) sleepNights.add(Math.round(e.value / 6.0) / 10.0)
                    }
                    val latest = byDate.keys.maxOrNull()
                    val main = nights.filter { Instant.ofEpochMilli(it.end).atZone(zone).toLocalDate() == latest }
                        .maxByOrNull { it.inBedMinutes }
                    if (main != null && main.asleepMinutes > 0.0) {
                        sleepHours = Math.round(main.asleepMinutes / 6.0) / 10.0
                        sleepInBed = Math.round(main.inBedMinutes / 6.0) / 10.0
                        sleepSessions = main.sessions
                        if (main.inBedMinutes > 60.0) {
                            sleepEfficiency = (main.asleepMinutes / main.inBedMinutes).coerceIn(0.4, 1.0)
                        }
                        val wake = Instant.ofEpochMilli(main.end).atZone(zone)
                        wakeMinutes = wake.hour * 60 + wake.minute
                        available.add("النوم")
                    } else missing.add("النوم")
                }
            } catch (e: Exception) {
                missing.add("النوم")
            }
        } else missing.add("النوم")

        // ------------------------------------------------------- نبض الراحة
        if (can(RestingHeartRateRecord::class)) {
            try {
                val recs = client.readRecords(
                    ReadRecordsRequest(
                        RestingHeartRateRecord::class,
                        TimeRangeFilter.between(todayStart.minus(Duration.ofDays(28)), now),
                        ascendingOrder = true
                    )
                ).records
                val perDay = LinkedHashMap<LocalDate, MutableList<Double>>()
                for (r in recs) {
                    val d = r.time.atZone(zone).toLocalDate()
                    perDay.getOrPut(d) { ArrayList() }.add(r.beatsPerMinute.toDouble())
                }
                for (e in perDay.entries.sortedBy { it.key }) rhrHistory.add(e.value.average())
                rhr = perDay[LocalDate.now(zone)]?.average()
                    ?: rhrHistory.lastOrNull()
                if (rhr != null) available.add("نبض الراحة") else missing.add("نبض الراحة")
            } catch (e: Exception) {
                missing.add("نبض الراحة")
            }
        } else missing.add("نبض الراحة")

        // ---------------------------------------------------------------- HRV
        if (can(HeartRateVariabilityRmssdRecord::class)) {
            try {
                val recs = client.readRecords(
                    ReadRecordsRequest(
                        HeartRateVariabilityRmssdRecord::class,
                        TimeRangeFilter.between(todayStart.minus(Duration.ofDays(28)), now),
                        ascendingOrder = true
                    )
                ).records
                val perDay = LinkedHashMap<LocalDate, MutableList<Double>>()
                for (r in recs) {
                    val d = r.time.atZone(zone).toLocalDate()
                    perDay.getOrPut(d) { ArrayList() }.add(r.heartRateVariabilityMillis)
                }
                for (e in perDay.entries.sortedBy { it.key }) hrvHistory.add(e.value.average())
                hrv = perDay[LocalDate.now(zone)]?.average() ?: hrvHistory.lastOrNull()
                if (hrv != null) available.add("HRV") else missing.add("HRV")
            } catch (e: Exception) {
                missing.add("HRV")
            }
        } else missing.add("HRV")

        // ------------------------------------------------------------ الحركة
        if (can(StepsRecord::class)) {
            try {
                steps = client.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), today))[StepsRecord.COUNT_TOTAL]
                    ?.toDouble()
                if (steps != null) available.add("الخطوات") else missing.add("الخطوات")
            } catch (e: Exception) {
                missing.add("الخطوات")
            }
        } else missing.add("الخطوات")

        if (can(DistanceRecord::class)) {
            try {
                distanceKm = client.aggregate(AggregateRequest(setOf(DistanceRecord.DISTANCE_TOTAL), today))[DistanceRecord.DISTANCE_TOTAL]
                    ?.inKilometers
                if (distanceKm != null) available.add("المسافة") else missing.add("المسافة")
            } catch (e: Exception) {
                missing.add("المسافة")
            }
        } else missing.add("المسافة")

        // ----------------------------------------------------------- التمارين
        if (can(ExerciseSessionRecord::class)) {
            try {
                val recs = client.readRecords(
                    ReadRecordsRequest(
                        ExerciseSessionRecord::class,
                        TimeRangeFilter.between(todayStart.minus(Duration.ofDays(28)), now),
                        ascendingOrder = true
                    )
                ).records
                var todayMinutes = 0.0
                for (s in recs) {
                    val minutes = Duration.between(s.startTime, s.endTime).toMinutes().toDouble()
                    if (minutes <= 0.0) continue
                    if (s.startTime.isAfter(todayStart)) todayMinutes += minutes
                    val daysAgo = Duration.between(s.endTime, now).toDays().toInt().coerceAtLeast(0)
                    val hoursAgo = Duration.between(s.endTime, now).toMinutes() / 60.0
                    var avgHr: Double? = null
                    if (can(HeartRateRecord::class) && minutes >= 5.0) {
                        try {
                            val hr = client.readRecords(
                                ReadRecordsRequest(
                                    HeartRateRecord::class,
                                    TimeRangeFilter.between(s.startTime, s.endTime)
                                )
                            ).records.flatMap { r -> r.samples.map { it.beatsPerMinute.toDouble() } }
                            if (hr.size >= 5) avgHr = hr.average()
                        } catch (e: Exception) {
                        }
                    }
                    sessions.add(RawSession(daysAgo, hoursAgo.coerceAtLeast(0.0), minutes, avgHr))
                }
                exerciseMinutes = todayMinutes
                available.add("جلسات التمرين")
            } catch (e: Exception) {
                missing.add("جلسات التمرين")
            }
        } else missing.add("جلسات التمرين")

        return HealthSnapshot(
            sleepHours = sleepHours,
            sleepEfficiency = sleepEfficiency,
            wakeMinutes = wakeMinutes,
            sleepNights = sleepNights,
            sleepSessions = sleepSessions,
            sleepInBed = sleepInBed,
            rhr = rhr,
            rhrHistory = rhrHistory,
            hrv = hrv,
            hrvHistory = hrvHistory,
            steps = steps,
            distanceKm = distanceKm,
            exerciseMinutes = exerciseMinutes,
            sessions = sessions,
            available = available,
            missing = missing
        )
    }

    /** دقيقة اليوم لوقت معيّن — مستخدمة في العلامات على المنحنى. */
    fun minuteOfDay(t: Instant, zone: ZoneId = ZoneId.systemDefault()): Int = minuteOf(t, zone)
}
