package com.mo.taqati

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * يربط Health Connect بالإدخال اليدوي وبالمحرك: يبني مدخلات المحرك، يحدّث السجل التاريخي
 * (خط الأساس لـ HRV ونبض الراحة، وسجل الحمل)، ويحفظ النتيجة للويدجيت.
 */
object EnergyPipeline {

    fun snapshotToJson(s: HealthSnapshot): String {
        val o = JSONObject()
        fun put(k: String, v: Double?) { if (v != null) o.put(k, v) }
        put("sleepHours", s.sleepHours)
        put("sleepEfficiency", s.sleepEfficiency)
        put("wakeMinutes", s.wakeMinutes?.toDouble())
        put("hrv", s.hrv)
        put("rhr", s.rhr)
        put("steps", s.steps)
        put("distanceKm", s.distanceKm)
        put("activeKcal", s.activeKcal)
        put("totalKcalOut", s.totalKcalOut)
        put("exerciseMinutes", s.exerciseMinutes)
        put("vigorousMinutes", s.vigorousMinutes)
        put("moderateMinutes", s.moderateMinutes)
        put("kcalIn", s.kcalIn)
        put("carbsG", s.carbsG)
        put("proteinG", s.proteinG)
        put("fatG", s.fatG)
        put("lastMealMinutes", s.lastMealMinutes)
        put("waterL", s.waterL)
        put("mindfulnessMinutes", s.mindfulnessMinutes)
        put("weightKg", s.weightKg)
        put("heartRateAvg", s.heartRateAvg)
        o.put("available", s.available.joinToString("|"))
        o.put("missing", s.missing.joinToString("|"))
        return o.toString()
    }

    fun snapshotFromJson(text: String): HealthSnapshot? {
        if (text.isBlank()) return null
        return try {
            val o = JSONObject(text)
            fun d(k: String): Double? = if (o.has(k)) o.optDouble(k, Double.NaN).let { if (it.isNaN()) null else it } else null
            HealthSnapshot(
                sleepHours = d("sleepHours"),
                sleepEfficiency = d("sleepEfficiency"),
                wakeMinutes = d("wakeMinutes")?.toInt(),
                hrv = d("hrv"), rhr = d("rhr"), steps = d("steps"), distanceKm = d("distanceKm"),
                activeKcal = d("activeKcal"), totalKcalOut = d("totalKcalOut"),
                exerciseMinutes = d("exerciseMinutes"), vigorousMinutes = d("vigorousMinutes"),
                moderateMinutes = d("moderateMinutes"),
                kcalIn = d("kcalIn"), carbsG = d("carbsG"), proteinG = d("proteinG"), fatG = d("fatG"),
                lastMealMinutes = d("lastMealMinutes"), waterL = d("waterL"),
                mindfulnessMinutes = d("mindfulnessMinutes"), weightKg = d("weightKg"),
                heartRateAvg = d("heartRateAvg"),
                available = (o.optString("available", "")).split("|").filter { it.isNotBlank() },
                missing = (o.optString("missing", "")).split("|").filter { it.isNotBlank() }
            )
        } catch (e: Exception) {
            null
        }
    }

    /** يحسب النتيجة من آخر قراءة محفوظة + الإدخال اليدوي، ويحفظها للويدجيت. */
    fun compute(ctx: Context, manualJson: String, snap: HealthSnapshot?, fresh: Boolean = false): String {
        val store = TaqatiStore(ctx)
        store.migrateLoadHistory()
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
        val day = if (nowMin < wakeMin) LocalDate.now().minusDays(1) else LocalDate.now()
        val dayKey = day.toString()

        // ---- السجل التاريخي وخط الأساس ----
        // السجل يتكتب من قراءة Health Connect الحقيقية بس، مش من إعادة حساب الصفحة
        if (fresh) snap?.hrv?.let { store.pushDaily("hrv", dayKey, it) }
        if (fresh) snap?.rhr?.let { store.pushDaily("rhr", dayKey, it) }
        val loadNow = EnergyEngine.loadPoints(
            snap?.steps, snap?.activeKcal, snap?.vigorousMinutes, snap?.moderateMinutes, snap?.exerciseMinutes
        )
        if (fresh) loadNow?.let { store.pushDaily("load", dayKey, it) }
        val hrvBase = store.baseline("hrv", dayKey)
        val rhrBase = store.baseline("rhr", dayKey)
        val load48 = store.loadAverage(2, dayKey)
        val load72 = store.loadAverage(3, dayKey)

        // ---- الإدخال اليدوي ----
        val mealManual = parseClock(text("mealTime", ""))
        val sinceMeal: Double? = snap?.lastMealMinutes
            ?: mealManual?.let { ((((nowMin - it) % 1440) + 1440) % 1440).toDouble() }

        val manualSleep = num("sleep")
        val sleepHours = snap?.sleepHours ?: manualSleep
        val kcalSnap = snap?.kcalIn
        val kcalManual = num("kcal")
        val weightSnap = snap?.weightKg
        val weightManual = num("weight")

        val input = EnergyEngine.In(
            sleepHours = sleepHours,
            sleepSource = if (snap?.sleepHours != null) "measured" else "manual",
            sleepEfficiency = snap?.sleepEfficiency,
            sleepQualityManual = num("quality"),
            hrv = snap?.hrv,
            hrvBaseline = hrvBase,
            rhr = snap?.rhr,
            rhrBaseline = rhrBase,
            steps = snap?.steps ?: num("steps"),
            distanceKm = snap?.distanceKm,
            activeKcal = snap?.activeKcal,
            totalKcalOut = snap?.totalKcalOut,
            exerciseMinutes = snap?.exerciseMinutes,
            vigorousMinutes = snap?.vigorousMinutes,
            moderateMinutes = snap?.moderateMinutes,
            load48 = load48,
            load72 = load72,
            kcalIn = kcalSnap ?: kcalManual,
            kcalInSource = if (kcalSnap != null) "measured" else if (kcalManual != null) "manual" else "none",
            carbsG = snap?.carbsG ?: num("carbs"),
            proteinG = snap?.proteinG ?: num("protein"),
            fatG = snap?.fatG ?: num("fat"),
            waterL = snap?.waterL ?: num("water"),
            minutesSinceMeal = sinceMeal,
            weightKg = weightSnap ?: weightManual,
            weightSource = when {
                weightSnap != null -> "measured"
                weightManual != null -> "manual"
                else -> "none"
            },
            stress = num("stress"),
            energyFeel = num("energy"),
            fatigue = num("fatigue"),
            soreness = num("soreness"),
            pain = text("pain", "none"),
            lastStrength = text("last", "none"),
            minutesAwake = minutesAwake.toDouble(),
            hourNow = nowMin / 60.0
        )

        val out = EnergyEngine.compute(input)
        // رصيد الطاقة بيتحط جنب النتيجة، مش بدل الطاقة المتاحة
        val json = EnergyJson.json(out, BodyBattery.today(ctx))
        val live = snap != null && (snap.steps != null || snap.sleepHours != null)
        // إعادة الحساب بتحفظ النتيجة لكن مبتلمسش وقت آخر قراءة ولا أساس اليوم
        store.saveResult(json, out.available, if (fresh) System.currentTimeMillis() else store.lastTime(), live)
        if (fresh && out.available >= 0) store.recordBaseline(out.available, dayKey)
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
