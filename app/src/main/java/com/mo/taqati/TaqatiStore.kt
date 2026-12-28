package com.mo.taqati

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * كل ما يُحفظ على الجهاز: الإدخالات اليدوية، آخر قراءة من Health Connect،
 * آخر نتيجة من المحرك، وسجل 28 يوم لـ HRV ونبض الراحة والحمل.
 */
class TaqatiStore(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("taqati", Context.MODE_PRIVATE)

    // ---------------------------------------------------------- الإدخال اليدوي

    fun manualJson(): String = rollDay().toString()

    private fun today(): String = java.time.LocalDate.now().toString()

    /**
     * الإدخال اليومي يتصفّر مع يوم جديد: كل حاجة ما عدا وقت الاستيقاظ والوزن وسجل جلسات التمرين.
     * التصفير بيتكتب على الجهاز نفسه، مش بيتفلتر وقت القراءة بس.
     */
    private fun rollDay(): JSONObject {
        val o = try {
            JSONObject(sp.getString("manual", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        if (sp.getString("manual_day", "") != today()) {
            KEYS.filter { it != "wake" && it != "weight" && it != "sessions" }.forEach { o.remove(it) }
            sp.edit().putString("manual", o.toString()).putString("manual_day", today()).apply()
        }
        return o
    }

    fun saveManual(json: String) {
        try {
            val incoming = JSONObject(json)
            val merged = rollDay()
            val keys = incoming.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                merged.put(k, incoming.optString(k, ""))
            }
            sp.edit().putString("manual", merged.toString()).putString("manual_day", today()).apply()
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------- آخر قراءة HC

    fun snapshotJson(): String = sp.getString("snapshot", "") ?: ""

    fun saveSnapshot(json: String) {
        sp.edit().putString("snapshot", json).apply()
    }

    // ---------------------------------------------------------- آخر نتيجة

    fun resultJson(): String = sp.getString("result", "") ?: ""

    fun saveResult(json: String, available: Int, time: Long, live: Boolean) {
        sp.edit().putString("result", json)
            .putInt("w_score", available)
            .putLong("w_time", time)
            .putBoolean("w_live", live)
            .apply()
    }

    // ---------------------------------------------------------- الويدجيت

    fun availableScore(): Int = sp.getInt("w_score", -1)
    fun lastTime(): Long = sp.getLong("w_time", 0L)
    fun liveRead(): Boolean = sp.getBoolean("w_live", false)
    fun baselineScore(): Int = sp.getInt("w_base", -1)
    fun dayKey(): String = sp.getString("w_day", "") ?: ""

    /** أول قراءة في اليوم تبقى أساس اليوم، والفرق عنها هو اتجاه الويدجيت. */
    fun recordBaseline(available: Int, day: String) {
        if (dayKey() != day || baselineScore() < 0) {
            sp.edit().putInt("w_base", available).putString("w_day", day).apply()
        }
    }

    // ---------------------------------------------------------- المزامنة

    fun lastSyncTime(): Long = sp.getLong("last_sync", 0L)
    fun lastSyncLive(): Boolean = sp.getBoolean("last_sync_live", false)

    fun setLastSync(time: Long, live: Boolean) {
        sp.edit().putLong("last_sync", time).putBoolean("last_sync_live", live).apply()
    }

    // ---------------------------------------------------------- السجل التاريخي

    /**
     * v4.0: مقياس "الحمل" اتغير من نقاط مفتوحة (بتعدي 100) لمقياس 0..100.
     * مينفعش نخلط القديم بالجديد، فبنمسح سجل الحمل مرة واحدة بس ونسيب HRV ونبض الراحة زي ما هما.
     */
    fun migrateLoadHistory() {
        if (sp.getBoolean("hist_load_v4", false)) return
        sp.edit().remove("hist_load").putBoolean("hist_load_v4", true).apply()
    }

    fun pushDaily(key: String, day: String, value: Double) {
        val map = history(key)
        map[day] = value
        val keep = map.entries.sortedBy { it.key }.takeLast(28)
        val out = JSONObject()
        for (e in keep) out.put(e.key, e.value)
        sp.edit().putString("hist_$key", out.toString()).apply()
    }

    fun history(key: String): MutableMap<String, Double> {
        val out = LinkedHashMap<String, Double>()
        try {
            val o = JSONObject(sp.getString("hist_$key", "{}") ?: "{}")
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = o.optDouble(k, Double.NaN)
                if (!v.isNaN()) out[k] = v
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** الوسيط لآخر 28 يوم، بدون يوم اليوم نفسه. أقل من 3 قراءات = لا خط أساس بعد. */
    fun baseline(key: String, today: String): Double? {
        val values = history(key).filterKeys { it != today }.values.toList().sorted()
        if (values.size < 3) return null
        val n = values.size
        return if (n % 2 == 1) values[n / 2] else (values[n / 2 - 1] + values[n / 2]) / 2.0
    }

    /** متوسط الحمل لأيام سابقة (بدون اليوم). null لو مفيش سجل كفاية. */
    fun loadAverage(days: Int, today: String): Double? {
        val values = history("load").filterKeys { it < today }.entries.sortedBy { it.key }.takeLast(days)
        if (values.isEmpty()) return null
        return values.map { it.value }.average()
    }

    // ---------------------------------------------------------- تفضيلات الصفحة

    fun savePrefs(json: String) {
        try {
            val o = JSONObject(json)
            val e = sp.edit()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.startsWith("p_")) e.putString(k, o.optString(k, ""))
            }
            e.apply()
        } catch (_: Exception) {
        }
    }

    fun prefsJson(): String {
        val out = JSONObject()
        out.put("order", sp.getString("p_order", "") ?: "")
        val t = lastSyncTime()
        out.put("last_sync_text", if (t > 0) SimpleDateFormat("HH:mm", Locale.US).format(Date(t)) else "")
        out.put("last_sync_live", lastSyncLive())
        return out.toString()
    }

    companion object {
        val KEYS = arrayOf(
            "sleep", "wake", "quality", "stress", "energy", "fatigue", "soreness",
            "pain", "last", "kcal", "protein", "carbs", "fat", "water", "mealTime",
            "steps", "weight", "sessions"
        )
    }
}
