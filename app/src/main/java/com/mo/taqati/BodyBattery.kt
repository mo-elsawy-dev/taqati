package com.mo.taqati

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * رصيد طاقة تقديري (زي Body Battery): بيتشحن بالنوم، وبيتحسب من الاستيقاظ كل ربع ساعة
 * من النبض والخطوات. بيعيد حساب اليوم كله كل مرة، فالبيانات المتأخرة من الساعة بتدخل في الحساب.
 *
 * ده رقم تقديري جانب المحرك، مش بديل لدرجة الطاقة المتاحة.
 */
object BodyBattery {

    private const val PREF = "battery"
    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun today(c: Context): JSONObject? = try {
        val p = sp(c)
        if (p.getString("day", "") == LocalDate.now().toString()) p.getString("json", null)?.let { JSONObject(it) }
        else null
    } catch (_: Exception) {
        null
    }

    suspend fun update(c: Context, snap: HealthSnapshot) {
        try {
            val client = HealthConnectClient.getOrCreate(c)
            val granted = client.permissionController.getGrantedPermissions()
            fun can(k: kotlin.reflect.KClass<out Record>) = HealthPermission.getReadPermission(k) in granted
            if (!can(SleepSessionRecord::class) || !can(HeartRateRecord::class) || !can(StepsRecord::class)) return

            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            val midnight = LocalDate.now().atStartOfDay(zone).toInstant()
            val sleeps = client.readRecords(
                ReadRecordsRequest(
                    SleepSessionRecord::class,
                    TimeRangeFilter.between(midnight.minus(Duration.ofHours(14)), now)
                )
            ).records.filter { it.endTime.isAfter(midnight) }
            // من غير نوم مسجل مانفترضش رصيد
            val main = sleeps.maxByOrNull { Duration.between(it.startTime, it.endTime) } ?: return
            val wake = main.endTime

            val prefs = sp(c)
            val day = LocalDate.now().toString()
            if (prefs.getString("day", "") != day) {
                val yesterday = LocalDate.now().minusDays(1).toString()
                val prev = if (prefs.getString("day", "") == yesterday) prefs.getInt("level", 30) else 30
                prefs.edit().putInt("prev", prev).apply()
            }

            val hours = snap.sleepHours ?: (Duration.between(main.startTime, wake).toMinutes() / 60.0)
            val length = (hours / 7.5).coerceAtMost(1.0) * 100
            val quality = snap.sleepEfficiency?.let { ((it - 0.6) / 0.35 * 100).coerceIn(0.0, 100.0) } ?: length
            var level = (prefs.getInt("prev", 30) + (length * 0.7 + quality * 0.3) * 0.65).coerceIn(5.0, 100.0)

            val step = Duration.ofMinutes(15)
            val bucketList = if (Duration.between(wake, now) < step) emptyList() else
                client.aggregateGroupByDuration(
                    AggregateGroupByDurationRequest(
                        setOf(HeartRateRecord.BPM_AVG, StepsRecord.COUNT_TOTAL),
                        TimeRangeFilter.between(wake, now),
                        step
                    )
                ).sortedBy { it.startTime }

            // بنطابق الجرد على الوقت اللي بيغطيه، مش على إنه يبدأ بالظبط عند وقت الاستيقاظ
            fun bucketAt(t: Instant) = bucketList.firstOrNull { !it.startTime.isAfter(t) && it.endTime.isAfter(t) }

            val rest = snap.rhr ?: 60.0
            val maxHr = EnergyEngine.HR_MAX
            val curve = arrayListOf(level.toInt())
            var t = wake
            var slots = 0
            var withHr = 0
            while (!t.plus(step).isAfter(now)) {
                val b = bucketAt(t)?.result
                val hr = b?.get(HeartRateRecord.BPM_AVG)?.toDouble()
                val steps = (b?.get(StepsRecord.COUNT_TOTAL)?.toLong() ?: 0L).coerceAtMost(2000L) / 1000.0
                val napping = sleeps.any { it !== main && it.startTime.isBefore(t.plus(step)) && it.endTime.isAfter(t) }
                val x = if (hr == null) null else ((hr - rest) / (maxHr - rest)).coerceIn(0.0, 1.0)
                level += when {
                    napping -> 4.0
                    x == null -> -(0.8 + steps * 0.8)
                    x < 0.08 && steps < 0.05 -> 0.5
                    else -> -(0.5 + x * x * 20 + steps * 0.8)
                }
                level = level.coerceIn(5.0, 100.0)
                slots++
                if (hr != null) withHr++
                if (slots % 4 == 0) curve.add(level.toInt())
                t = t.plus(step)
            }
            if (slots % 4 != 0 || slots == 0) curve.add(level.toInt())

            val out = JSONObject()
                .put("level", level.toInt())
                .put("chart", JSONArray(curve))
                .put("start", wake.atZone(zone).hour)
                .put("coverage", if (slots == 0) 0 else withHr * 100 / slots)
            prefs.edit().putString("day", day).putInt("level", level.toInt()).putString("json", out.toString()).apply()
        } catch (_: Exception) {
        }
    }
}
