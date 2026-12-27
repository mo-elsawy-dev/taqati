package com.mo.taqati

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SharedPreferences bridge between the WebView page and the widget.
 * The page saves its input values and its card order through the TaqatiNative JS bridge;
 * the widget reads the same store.
 */
class TaqatiStore(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("taqati", Context.MODE_PRIVATE)

    data class Inputs(
        val sleepHours: Double,
        val wakeMinutes: Int,
        val quality: Int,
        val steps: Long,
        val nap: Int,
        val work: Int,
        val rpe: Int,
        val cardio: Int,
        val strength: Int,
        val pain: String,
        val last: String
    )

    fun saveInputs(json: String) {
        try {
            val o = JSONObject(json)
            val e = sp.edit()
            for (k in KEYS) if (o.has(k)) e.putString(k, o.optString(k, ""))
            e.apply()
        } catch (_: Exception) {
        }
    }

    fun inputs(): Inputs {
        val wake = sp.getString("wake", "07:00") ?: "07:00"
        val parts = wake.split(":")
        val wh = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 7
        val wm = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        return Inputs(
            sleepHours = sp.getString("sleep", "7")?.toDoubleOrNull() ?: 7.0,
            wakeMinutes = (wh.coerceIn(0, 23) * 60 + wm.coerceIn(0, 59)),
            quality = sp.getString("quality", "8")?.toIntOrNull() ?: 8,
            steps = sp.getString("steps", "3000")?.toLongOrNull() ?: 3000L,
            nap = sp.getString("nap", "0")?.toIntOrNull() ?: 0,
            work = sp.getString("mins", "0")?.toIntOrNull() ?: 0,
            rpe = sp.getString("rpe", "4")?.toIntOrNull() ?: 4,
            cardio = sp.getString("cardio", "0")?.toIntOrNull() ?: 0,
            strength = sp.getString("strength", "0")?.toIntOrNull() ?: 0,
            pain = sp.getString("pain", "none") ?: "none",
            last = sp.getString("last", "lower") ?: "lower"
        )
    }

    /** Page settings: the card order and anything else the page wants to keep. */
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

    fun lastScore(): Int = sp.getInt("w_score", -1)
    fun lastTime(): Long = sp.getLong("w_time", 0L)
    fun baselineScore(): Int = sp.getInt("w_base", -1)
    fun baselineTime(): Long = sp.getLong("w_base_time", 0L)
    fun dayKey(): String = sp.getString("w_day", "") ?: ""
    fun liveRead(): Boolean = sp.getBoolean("w_live", false)

    fun lastSyncTime(): Long = sp.getLong("last_sync", 0L)
    fun lastSyncLive(): Boolean = sp.getBoolean("last_sync_live", false)

    fun setLastSync(time: Long, live: Boolean) {
        sp.edit().putLong("last_sync", time).putBoolean("last_sync_live", live).apply()
    }

    /** Stores a new reading. The first reading of an energy day becomes that day's baseline. */
    fun recordSnapshot(score: Int, time: Long, day: String, live: Boolean) {
        val e = sp.edit()
        if (dayKey() != day || baselineScore() < 0) {
            e.putInt("w_base", score).putLong("w_base_time", time)
        }
        e.putInt("w_score", score).putLong("w_time", time).putString("w_day", day).putBoolean("w_live", live)
        e.apply()
    }

    companion object {
        val KEYS = arrayOf("sleep", "wake", "quality", "steps", "mins", "rpe", "nap", "cardio", "strength", "pain", "last")
    }
}
