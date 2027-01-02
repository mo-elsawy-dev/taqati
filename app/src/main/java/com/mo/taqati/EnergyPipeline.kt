package com.mo.taqati

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * يربط Health Connect بالإدخال اليدوي وبالمحرك.
 *
 * المحرك 7.0 بياخد سجلات (ليالي نوم، نبض راحة يومي، HRV يومي، جلسات) عشان يحسب خط أساسه بنفسه،
 * والإدخال اليدوي بيدخل كـ Hooper (1–7) وإحساس بالطاقة وجلسات فيها RPE.
 */
object EnergyPipeline {

    fun snapshotToJson(s: HealthSnapshot): String {
        val o = JSONObject()
        fun put(k: String, v: Double?) { if (v != null) o.put(k, v) }
        put("sleepHours", s.sleepHours)
        put("sleepEfficiency", s.sleepEfficiency)
        o.put("sleepSessions", s.sleepSessions)
        put("sleepInBed", s.sleepInBed)
        put("napHours", s.napHours)
        put("wakeMinutes", s.wakeMinutes?.toDouble())
        put("rhr", s.rhr)
        put("steps", s.steps)
        put("distanceKm", s.distanceKm)
        put("exerciseMinutes", s.exerciseMinutes)
        o.put("sleepNights", s.sleepNights.joinToString("|"))
        o.put("rhrHistory", s.rhrHistory.joinToString("|"))
        o.put("hrvHistory", s.hrvHistory.joinToString("|"))
        put("hrv", s.hrv)
        val sess = JSONArray()
        for (x in s.sessions) {
            sess.put(
                JSONObject().put("d", x.daysAgo).put("h", x.hoursAgo)
                    .put("m", x.minutes ?: JSONObject.NULL).put("hr", x.avgHr ?: JSONObject.NULL)
            )
        }
        o.put("sessions", sess)
        o.put("available", s.available.joinToString("|"))
        o.put("missing", s.missing.joinToString("|"))
        return o.toString()
    }

    fun snapshotFromJson(text: String): HealthSnapshot? {
        if (text.isBlank()) return null
        return try {
            val o = JSONObject(text)
            fun d(k: String): Double? = if (o.has(k) && !o.isNull(k)) o.optDouble(k, Double.NaN).let { if (it.isNaN()) null else it } else null
            val sessions = ArrayList<RawSession>()
            val arr = o.optJSONArray("sessions")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val x = arr.optJSONObject(i) ?: continue
                    sessions.add(
                        RawSession(
                            daysAgo = x.optInt("d", 0),
                            hoursAgo = x.optDouble("h", 0.0),
                            minutes = if (x.isNull("m")) null else x.optDouble("m", Double.NaN).takeIf { !it.isNaN() },
                            avgHr = if (x.isNull("hr")) null else x.optDouble("hr", Double.NaN).takeIf { !it.isNaN() }
                        )
                    )
                }
            }
            HealthSnapshot(
                sleepHours = d("sleepHours"),
                sleepEfficiency = d("sleepEfficiency"),
                wakeMinutes = d("wakeMinutes")?.toInt(),
                sleepNights = doubles(o.optString("sleepNights", "")),
                sleepSessions = o.optInt("sleepSessions", 0),
                sleepInBed = d("sleepInBed"),
                napHours = d("napHours"),
                rhr = d("rhr"),
                rhrHistory = doubles(o.optString("rhrHistory", "")),
                hrv = d("hrv"),
                hrvHistory = doubles(o.optString("hrvHistory", "")),
                steps = d("steps"),
                distanceKm = d("distanceKm"),
                exerciseMinutes = d("exerciseMinutes"),
                sessions = sessions,
                available = (o.optString("available", "")).split("|").filter { it.isNotBlank() },
                missing = (o.optString("missing", "")).split("|").filter { it.isNotBlank() }
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun doubles(v: String): List<Double> =
        v.split("|").mapNotNull { it.trim().toDoubleOrNull() }

    /** يحسب النتيجة من آخر قراءة محفوظة + الإدخال اليدوي، ويحفظها للويدجيت. */
    fun compute(ctx: Context, manualJson: String, snap: HealthSnapshot?, fresh: Boolean = false): String {
        val store = TaqatiStore(ctx)
        val m = try {
            JSONObject(manualJson.ifBlank { "{}" })
        } catch (e: Exception) {
            JSONObject()
        }
        fun num(k: String): Double? = m.optString(k, "").trim().toDoubleOrNull()
        fun text(k: String, def: String): String = m.optString(k, def).ifBlank { def }

        val now = ZonedDateTime.now()
        val nowMin = now.hour * 60 + now.minute
        val wakeMin = snap?.wakeMinutes ?: parseClock(text("wake", "07:00")) ?: 420
        val minutesAwake = (((nowMin - wakeMin) % 1440) + 1440) % 1440
        val dayKey = LocalDate.now().toString()

        // ---- جلسات التمرين اليدوية: [{g:"upper",t:1690000000000,m:55,rpe:7}] ----
        val sessions = ArrayList<EnergyEngine.Session>()
        val manualWorkouts = ArrayList<Int>()
        val nowMs = System.currentTimeMillis()
        for (x in snap?.sessions ?: emptyList()) {
            sessions.add(
                EnergyEngine.Session(
                    daysAgo = x.daysAgo,
                    hoursAgo = x.hoursAgo,
                    minutes = x.minutes,
                    avgHr = x.avgHr,
                    rpe = null,
                    group = null
                )
            )
        }
        try {
            val arr = JSONArray(text("sessions", "[]"))
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                val g = o.optString("g", "")
                if (g != "upper" && g != "push" && g != "pull" && g != "lower" && g != "legs") continue
                val t = o.optLong("t", 0L)
                if (t <= 0L) continue
                val hoursAgo = (nowMs - t) / 3_600_000.0
                if (hoursAgo < 0.0 || hoursAgo > 24 * 28) continue
                val mins = o.optDouble("m", Double.NaN).takeIf { !it.isNaN() }
                val rpe = o.optDouble("rpe", Double.NaN).takeIf { !it.isNaN() }
                sessions.add(
                    EnergyEngine.Session(
                        daysAgo = (hoursAgo / 24.0).toInt(),
                        hoursAgo = hoursAgo,
                        minutes = mins,
                        avgHr = null,
                        rpe = rpe,
                        group = g
                    )
                )
                if (hoursAgo <= 24.0) {
                    val cal = java.util.Calendar.getInstance()
                    cal.timeInMillis = t
                    manualWorkouts.add(cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE))
                }
            }
        } catch (e: Exception) {
        }

        // ---- النوم: اللي جاي من Health Connect، وإلا الإدخال اليدوي ----
        val manualSleep = num("sleep")
        val nights = when {
            !snap?.sleepNights.isNullOrEmpty() -> snap!!.sleepNights
            manualSleep != null -> listOf(manualSleep)
            else -> emptyList()
        }

        val input = EnergyEngine.In(
            sleepHours = snap?.sleepHours ?: manualSleep,
            sleepEfficiency = snap?.sleepEfficiency,
            sleepQuality = num("quality"),
            sleepNights = nights,
            sleepSessions = snap?.sleepSessions ?: 0,
            sleepInBed = snap?.sleepInBed,
            napHours = snap?.napHours,
            rhr = snap?.rhr,
            rhrHistory = snap?.rhrHistory ?: emptyList(),
            hrv = snap?.hrv,
            hrvHistory = snap?.hrvHistory ?: emptyList(),
            steps = snap?.steps ?: num("steps"),
            distanceKm = snap?.distanceKm,
            exerciseMinutes = snap?.exerciseMinutes,
            sessions = sessions,
            fatigue = num("fatigue"),
            stress = num("stress"),
            soreness = num("soreness"),
            energyFeel = num("energy"),
            pain = text("pain", "none"),
            minutesAwake = minutesAwake.toDouble(),
            hourNow = nowMin / 60.0
        )

        val out = EnergyEngine.compute(input)

        // ---- علامات التمرين على منحنى اليوم ----
        val events = JSONArray()
        for (x in snap?.sessions ?: emptyList()) {
            if (x.daysAgo != 0) continue
            val hour = ((nowMin - (x.hoursAgo * 60).toInt()) % 1440 + 1440) % 1440
            events.put(JSONObject().put("t", "workout").put("h", hour))
        }
        manualWorkouts.forEach { events.put(JSONObject().put("t", "workout").put("h", it).put("m", "manual")) }

        val json = EnergyJson.json(out, BodyBattery.today(ctx), events)
        val live = snap != null && (snap.steps != null || snap.sleepHours != null)
        store.saveResult(json, out.available, if (fresh) System.currentTimeMillis() else store.lastTime(), live)
        if (fresh && out.available >= 0) store.recordBaseline(out.available, dayKey)
        if (fresh) {
            snap?.sleepHours?.let { store.pushDaily("sleep", dayKey, it) }
            snap?.rhr?.let { store.pushDaily("rhr", dayKey, it) }
            snap?.hrv?.let { store.pushDaily("hrv", dayKey, it) }
        }
        return json
    }

    /** قراءة جديدة من Health Connect ثم حساب وحفظ. null = Health Connect غير متاح. */
    suspend fun sync(ctx: Context, requireBackground: Boolean): String? {
        val snap = HealthReader.read(ctx, requireBackground) ?: return null
        val store = TaqatiStore(ctx)
        store.saveSnapshot(snapshotToJson(snap))
        BodyBattery.update(ctx, snap)
        val json = compute(ctx, store.manualJson(), snap, fresh = true)
        store.setLastSync(System.currentTimeMillis(), true)
        return json
    }

    private fun parseClock(v: String): Int? {
        val parts = v.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].trim().toIntOrNull() ?: return null
        val mi = parts[1].trim().toIntOrNull() ?: return null
        if (h !in 0..23 || mi !in 0..59) return null
        return h * 60 + mi
    }
}
