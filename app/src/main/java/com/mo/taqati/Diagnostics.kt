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
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * شاشة التشخيص: بتقول بالظبط Samsung Health بيكتب إيه في Health Connect على الجهاز ده.
 *
 * لكل نوع سجل بيعلنه التطبيق: الإذن ممنوح ولا لأ، فيه بيانات ولا لأ، كام سجل في آخر 7 أيام،
 * وأحدث سجل إمتى. ده بيخلي أي رقم في التطبيق مبني على بيانات موجودة فعلًا، مش على افتراض.
 */
object Diagnostics {

    /** وقت نهاية/تسجيل السجل — بأنواعه الملموسة لأن واجهات InstantRecord/IntervalRecord داخلية. */
    private fun endOf(r: Record): Instant? = when (r) {
        is SleepSessionRecord -> r.endTime
        is ExerciseSessionRecord -> r.endTime
        is StepsRecord -> r.endTime
        is DistanceRecord -> r.endTime
        is HeartRateRecord -> r.endTime
        is RestingHeartRateRecord -> r.time
        is HeartRateVariabilityRmssdRecord -> r.time
        else -> null
    }

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private class Probe(
        val key: String,
        val label: String,
        val kclass: kotlin.reflect.KClass<out Record>,
        val fetch: suspend (HealthConnectClient, TimeRangeFilter) -> List<Record>
    )

    private val probes = listOf(
        Probe("SleepSessionRecord", "جلسات النوم", SleepSessionRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, f)).records
        },
        Probe("RestingHeartRateRecord", "نبض الراحة", RestingHeartRateRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(RestingHeartRateRecord::class, f)).records
        },
        Probe("HeartRateVariabilityRmssdRecord", "HRV (RMSSD)", HeartRateVariabilityRmssdRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, f)).records
        },
        Probe("HeartRateRecord", "النبض", HeartRateRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(HeartRateRecord::class, f)).records
        },
        Probe("StepsRecord", "الخطوات", StepsRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(StepsRecord::class, f)).records
        },
        Probe("DistanceRecord", "المسافة", DistanceRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(DistanceRecord::class, f)).records
        },
        Probe("ExerciseSessionRecord", "جلسات التمرين", ExerciseSessionRecord::class) { c, f ->
            c.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, f)).records
        }
    )

    suspend fun read(ctx: Context): String {
        val out = JSONObject()
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        out.put("generated", stamp.withZone(zone).format(now))
        val status = HealthConnectClient.getSdkStatus(ctx)
        out.put(
            "sdk", when (status) {
                HealthConnectClient.SDK_AVAILABLE -> "available"
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "update_required"
                else -> "unavailable"
            }
        )
        val rows = JSONArray()
        val text = StringBuilder()
        text.append("طاقتي ").append(version(ctx)).append(" — تشخيص Health Connect\n")
        text.append("الوقت: ").append(stamp.withZone(zone).format(now)).append("\n\n")

        if (status != HealthConnectClient.SDK_AVAILABLE) {
            out.put("types", rows)
            text.append("Health Connect غير متاح على الجهاز.\n")
            out.put("text", text.toString())
            return out.toString()
        }

        val client = HealthConnectClient.getOrCreate(ctx)
        val granted = client.permissionController.getGrantedPermissions()
        out.put("background", HealthReader.BG_PERMISSION in granted)
        text.append("إذن القراءة في الخلفية: ").append(if (HealthReader.BG_PERMISSION in granted) "ممنوح" else "غير ممنوح").append("\n\n")

        val from = now.minus(Duration.ofDays(7))
        val filter = TimeRangeFilter.between(from, now)

        for (probe in probes) {
            val name = probe.key
            val label = probe.label
            val row = JSONObject()
            row.put("key", name)
            row.put("label", label)
            val permitted = HealthPermission.getReadPermission(probe.kclass) in granted
            row.put("permission", permitted)
            var count = -1
            var newest: Instant? = null
            var error: String? = null
            if (permitted) {
                try {
                    val recs = probe.fetch(client, filter)
                    count = recs.size
                    newest = recs.mapNotNull { endOf(it) }.maxOrNull()
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                }
            }
            row.put("count7", count)
            row.put("newest", newest?.let { stamp.withZone(zone).format(it) } ?: JSONObject.NULL)
            row.put("error", error ?: JSONObject.NULL)
            rows.put(row)

            text.append(if (permitted) "✓ " else "✗ ").append(label).append(" (").append(name).append(")\n")
            text.append("   الإذن: ").append(if (permitted) "ممنوح" else "غير ممنوح").append("\n")
            if (permitted) {
                text.append("   آخر 7 أيام: ").append(if (count < 0) "قراءة فاشلة" else "$count سجل").append("\n")
                text.append("   أحدث سجل: ").append(newest?.let { stamp.withZone(zone).format(it) } ?: "مفيش").append("\n")
            }
            if (error != null) text.append("   خطأ: ").append(error).append("\n")
        }
        out.put("types", rows)
        out.put("text", text.toString())
        return out.toString()
    }

    fun version(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
