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
 * قراءة Samsung Health عبر Health Connect لمحرك الطاقة.
 *
 * كل نوع بيانات يُقرأ على حدة: النوع اللي الجهاز أو Samsung Health ما بيكتبهوش بيرجع null
 * ويُسجَّل في missing — ما بنحطش صفر مكان بيانات مش موجودة.
 */
data class HealthSnapshot(
    val sleepHours: Double? = null,
    val sleepEfficiency: Double? = null,
    val wakeMinutes: Int? = null,
    val hrv: Double? = null,
    val rhr: Double? = null,
    val steps: Double? = null,
    val distanceKm: Double? = null,
    val activeKcal: Double? = null,
    val totalKcalOut: Double? = null,
    val exerciseMinutes: Double? = null,
    val vigorousMinutes: Double? = null,
    val moderateMinutes: Double? = null,
    val kcalIn: Double? = null,
    val carbsG: Double? = null,
    val proteinG: Double? = null,
    val fatG: Double? = null,
    val lastMealMinutes: Double? = null,
    val waterL: Double? = null,
    val mindfulnessMinutes: Double? = null,
    val weightKg: Double? = null,
    val heartRateAvg: Double? = null,
    /** دقائق اليوم لبدايات الأحداث: علامات على منحنى النهارده. */
    val sessionStarts: List<Int> = emptyList(),
    val mealStarts: List<Int> = emptyList(),
    val walkStarts: List<Int> = emptyList(),
    val available: List<String> = emptyList(),
    val missing: List<String> = emptyList()
)

@OptIn(androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi::class)
object HealthReader {

    const val BG_PERMISSION = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    private val types = listOf(
        SleepSessionRecord::class,
        HeartRateRecord::class,
        RestingHeartRateRecord::class,
        HeartRateVariabilityRmssdRecord::class,
        StepsRecord::class,
        DistanceRecord::class,
        ActiveCaloriesBurnedRecord::class,
        TotalCaloriesBurnedRecord::class,
        ExerciseSessionRecord::class,
        NutritionRecord::class,
        HydrationRecord::class,
        MindfulnessSessionRecord::class,
        WeightRecord::class
    )

    fun permissions(): Set<String> = types.map { HealthPermission.getReadPermission(it) }.toSet()

    /** يقرأ كل الأنواع المسموح بها. null = Health Connect نفسه غير متاح. */
    suspend fun read(ctx: Context, requireBackground: Boolean): HealthSnapshot? {
        if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) return null
        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        if (requireBackground && BG_PERMISSION !in granted) return null

        fun can(k: kotlin.reflect.KClass<out Record>) = HealthPermission.getReadPermission(k) in granted

        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val midnight = LocalDate.now().atStartOfDay(zone).toInstant()
        val today = TimeRangeFilter.between(midnight, now)
        val available = ArrayList<String>()
        val missing = ArrayList<String>()
        val sessionStarts = ArrayList<Int>()
        val mealStarts = ArrayList<Int>()
        val walkStarts = ArrayList<Int>()
        fun minuteOf(t: Instant): Int {
            val z = t.atZone(zone)
            return z.hour * 60 + z.minute
        }
        /** علامات متزاحمة على نفس الجزء من المنحنى مش مفيدة، فبنبعد بينهم 20 دقيقة. */
        fun addMarker(list: ArrayList<Int>, minute: Int, minGap: Int, cap: Int) {
            if (list.size >= cap) return
            if (list.any { kotlin.math.abs(it - minute) < minGap }) return
            list.add(minute)
        }

        var sleepHours: Double? = null
        var sleepEfficiency: Double? = null
        var wakeMinutes: Int? = null
        var hrv: Double? = null
        var rhr: Double? = null
        var steps: Double? = null
        var distanceKm: Double? = null
        var activeKcal: Double? = null
        var totalKcalOut: Double? = null
        var exerciseMinutes: Double? = null
        var vigorousMinutes: Double? = null
        var moderateMinutes: Double? = null
        var kcalIn: Double? = null
        var carbsG: Double? = null
        var proteinG: Double? = null
        var fatG: Double? = null
        var lastMealMinutes: Double? = null
        var waterL: Double? = null
        var mindfulnessMinutes: Double? = null
        var weightKg: Double? = null
        var heartRateAvg: Double? = null

        // ---------- النوم ----------
        if (can(SleepSessionRecord::class)) {
            try {
                val nights = client.readRecords(
                    ReadRecordsRequest(
                        SleepSessionRecord::class,
                        TimeRangeFilter.between(midnight.minus(Duration.ofHours(14)), now)
                    )
                ).records.filter { it.endTime.isAfter(midnight) }
                val main = nights.maxByOrNull { Duration.between(it.startTime, it.endTime) }
                if (main != null) {
                    val awakeStages = setOf(
                        SleepSessionRecord.STAGE_TYPE_AWAKE,
                        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
                        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED
                    )
                    val inBed = Duration.between(main.startTime, main.endTime).toMinutes().toDouble()
                    val awakeMin = main.stages.filter { it.stage in awakeStages }
                        .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }.toDouble()
                    val asleep = (inBed - awakeMin).coerceAtLeast(0.0)
                    if (asleep > 0.0) {
                        // القيلولة بتحسب نوم، بس وقت الصحيان جواها مش نوم، وكفاءة النوم تفضل على الجلسة الأساسية
                        val naps = nights.filter { it !== main && (it.startTime >= main.endTime || it.endTime <= main.startTime) }
                            .sumOf { s ->
                                val bed = Duration.between(s.startTime, s.endTime).toMinutes()
                                val awakeNap = s.stages.filter { it.stage in awakeStages }
                                    .sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                                (bed - awakeNap).coerceAtLeast(0)
                            }
                        sleepHours = Math.round((asleep + naps) / 6.0) / 10.0
                        if (inBed > 60.0) sleepEfficiency = (asleep / inBed).coerceIn(0.4, 1.0)
                        val wake = main.endTime.atZone(zone)
                        wakeMinutes = wake.hour * 60 + wake.minute
                        available.add("النوم")
                    } else {
                        missing.add("النوم")
                    }
                } else {
                    missing.add("النوم")
                }
            } catch (e: Exception) {
                missing.add("النوم")
            }
        } else {
            missing.add("النوم")
        }

        // ---------- نبض الراحة ----------
        if (can(RestingHeartRateRecord::class)) {
            try {
                val r = client.readRecords(
                    ReadRecordsRequest(
                        RestingHeartRateRecord::class, today,
                        ascendingOrder = false, pageSize = 1
                    )
                ).records.firstOrNull()
                if (r != null) {
                    rhr = r.beatsPerMinute.toDouble(); available.add("نبض الراحة")
                } else missing.add("نبض الراحة")
            } catch (e: Exception) {
                missing.add("نبض الراحة")
            }
        } else missing.add("نبض الراحة")

        // ---------- HRV ----------
        if (can(HeartRateVariabilityRmssdRecord::class)) {
            try {
                val recs = client.readRecords(
                    ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, today)
                ).records
                if (recs.isNotEmpty()) {
                    hrv = recs.map { it.heartRateVariabilityMillis }.average()
                    available.add("HRV")
                } else missing.add("HRV")
            } catch (e: Exception) {
                missing.add("HRV")
            }
        } else missing.add("HRV")

        // ---------- الحركة ----------
        if (can(StepsRecord::class)) {
            try {
                steps = client.aggregate(
                    AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), today)
                )[StepsRecord.COUNT_TOTAL]?.toDouble()
                if (steps != null) available.add("الخطوات") else missing.add("الخطوات")
            } catch (e: Exception) {
                missing.add("الخطوات")
            }
        } else missing.add("الخطوات")

        // بدايات فترات مشي واضحة (250 خطوة أو أكتر في الفترة) للعلامات على المنحنى
        if (can(StepsRecord::class)) {
            try {
                val buckets = client.readRecords(ReadRecordsRequest(StepsRecord::class, today)).records
                    .sortedBy { it.startTime }
                for (b in buckets) {
                    if (b.count < 250) continue
                    addMarker(walkStarts, minuteOf(b.startTime), 30, 5)
                }
            } catch (e: Exception) {
            }
        }

        if (can(DistanceRecord::class)) {
            try {
                distanceKm = client.aggregate(
                    AggregateRequest(setOf(DistanceRecord.DISTANCE_TOTAL), today)
                )[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
                if (distanceKm != null) available.add("المسافة") else missing.add("المسافة")
            } catch (e: Exception) {
                missing.add("المسافة")
            }
        } else missing.add("المسافة")

        if (can(ActiveCaloriesBurnedRecord::class)) {
            try {
                activeKcal = client.aggregate(
                    AggregateRequest(setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL), today)
                )[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                if (activeKcal != null) available.add("السعرات النشطة") else missing.add("السعرات النشطة")
            } catch (e: Exception) {
                missing.add("السعرات النشطة")
            }
        } else missing.add("السعرات النشطة")

        if (can(TotalCaloriesBurnedRecord::class)) {
            try {
                totalKcalOut = client.aggregate(
                    AggregateRequest(setOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL), today)
                )[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
                if (totalKcalOut != null) available.add("إجمالي السعرات المحروقة")
            } catch (e: Exception) {
            }
        }

        // ---------- التمارين ----------
        if (can(ExerciseSessionRecord::class)) {
            try {
                val sessions = client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, today)).records
                var total = 0.0
                var vig = 0.0
                var mod = 0.0
                for (s in sessions) {
                    val minutes = Duration.between(s.startTime, s.endTime).toMinutes().toDouble()
                    if (minutes <= 0.0) continue
                    addMarker(sessionStarts, minuteOf(s.startTime), 15, 6)
                    total += minutes
                    // الشدة من كثافة السعرات النشطة داخل الجلسة (kcal/دقيقة)
                    val intensity = try {
                        val kcal = client.aggregate(
                            AggregateRequest(
                                setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                                TimeRangeFilter.between(s.startTime, s.endTime)
                            )
                        )[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                        if (kcal != null) kcal / minutes else null
                    } catch (e: Exception) {
                        null
                    }
                    when {
                        intensity == null -> mod += minutes
                        intensity >= 9.0 -> vig += minutes
                        intensity >= 4.5 -> mod += minutes
                        else -> Unit // حركة خفيفة جدًا: محسوبة في الإجمالي فقط
                    }
                }
                exerciseMinutes = total
                vigorousMinutes = vig
                moderateMinutes = mod
                available.add("التمارين")
            } catch (e: Exception) {
                missing.add("التمارين")
            }
        } else missing.add("التمارين")

        // ---------- التغذية ----------
        if (can(NutritionRecord::class)) {
            try {
                val recs = client.readRecords(ReadRecordsRequest(NutritionRecord::class, today)).records
                if (recs.isNotEmpty()) {
                    kcalIn = recs.sumOf { it.energy?.inKilocalories ?: 0.0 }
                    carbsG = recs.sumOf { it.totalCarbohydrate?.inGrams ?: 0.0 }
                    proteinG = recs.sumOf { it.protein?.inGrams ?: 0.0 }
                    fatG = recs.sumOf { it.totalFat?.inGrams ?: 0.0 }
                    for (r in recs) addMarker(mealStarts, minuteOf(r.startTime), 20, 6)
                    val last = recs.maxByOrNull { it.endTime }
                    if (last != null) {
                        lastMealMinutes = Duration.between(last.endTime, now).toMinutes().toDouble()
                            .coerceAtLeast(0.0)
                    }
                    available.add("التغذية")
                } else missing.add("التغذية")
            } catch (e: Exception) {
                missing.add("التغذية")
            }
        } else missing.add("التغذية")

        // ---------- الترطيب ----------
        if (can(HydrationRecord::class)) {
            try {
                waterL = client.aggregate(
                    AggregateRequest(setOf(HydrationRecord.VOLUME_TOTAL), today)
                )[HydrationRecord.VOLUME_TOTAL]?.inLiters
                if (waterL != null) available.add("الترطيب") else missing.add("الترطيب")
            } catch (e: Exception) {
                missing.add("الترطيب")
            }
        } else missing.add("الترطيب")

        // ---------- الإجهاد: Health Connect ما فيهوش نوع stress ----------
        if (can(MindfulnessSessionRecord::class)) {
            try {
                val recs = client.readRecords(ReadRecordsRequest(MindfulnessSessionRecord::class, today)).records
                if (recs.isNotEmpty()) {
                    mindfulnessMinutes = recs.sumOf {
                        Duration.between(it.startTime, it.endTime).toMinutes()
                    }.toDouble()
                    available.add("جلسات التأمل (بديل تقريبي للإجهاد)")
                }
            } catch (e: Exception) {
            }
        }

        // ---------- الجسم ----------
        val month = TimeRangeFilter.between(now.minus(Duration.ofDays(28)), now)
        if (can(WeightRecord::class)) {
            try {
                weightKg = client.readRecords(
                    ReadRecordsRequest(WeightRecord::class, month, ascendingOrder = false, pageSize = 1)
                ).records.firstOrNull()?.weight?.inKilograms
                if (weightKg != null) available.add("الوزن") else missing.add("الوزن")
            } catch (e: Exception) {
                missing.add("الوزن")
            }
        } else missing.add("الوزن")

        if (can(HeartRateRecord::class)) {
            try {
                val hr = client.aggregate(AggregateRequest(setOf(HeartRateRecord.BPM_AVG), today))
                heartRateAvg = hr[HeartRateRecord.BPM_AVG]?.toDouble()
                if (heartRateAvg != null) available.add("النبض")
            } catch (e: Exception) {
            }
        }

        return HealthSnapshot(
            sleepHours = sleepHours, sleepEfficiency = sleepEfficiency, wakeMinutes = wakeMinutes,
            hrv = hrv, rhr = rhr, steps = steps, distanceKm = distanceKm,
            activeKcal = activeKcal, totalKcalOut = totalKcalOut,
            exerciseMinutes = exerciseMinutes, vigorousMinutes = vigorousMinutes, moderateMinutes = moderateMinutes,
            kcalIn = kcalIn, carbsG = carbsG, proteinG = proteinG, fatG = fatG,
            lastMealMinutes = lastMealMinutes, waterL = waterL, mindfulnessMinutes = mindfulnessMinutes,
            weightKg = weightKg, heartRateAvg = heartRateAvg,
            sessionStarts = sessionStarts, mealStarts = mealStarts, walkStarts = walkStarts,
            available = available, missing = missing
        )
    }
}
