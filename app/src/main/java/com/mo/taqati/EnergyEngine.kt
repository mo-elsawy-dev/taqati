package com.mo.taqati

import java.util.Locale
import kotlin.math.roundToInt

/**
 * طاقتي v3.0، محرك طاقة متعدد العوامل.
 *
 * Pure Kotlin (no Android imports) so it can be compiled and tested on its own.
 * Four independent scores plus one overall score:
 *   Recovery     ، النوم + HRV + نبض الراحة + التعب/آلام العضلات + الإجهاد الذاتي
 *   Fuel         ، السعرات والماكروز وتوقيت الوجبات والترطيب
 *   Activity Load، الحمل المتراكم على 24/48/72 ساعة (كمية لا "جودة")
 *   Available    ، تقدير الطاقة الآن: التعافي + الوقود + الإحساس الذاتي + الساعة البيولوجية − الحمل
 *   Overall      ، 0.40×التعافي + 0.25×الوقود + 0.20×الطاقة المتاحة + 0.15×(100−الحمل)
 *
 * Missing data is null, never zero: a missing component drops out of its score and lowers
 * the confidence, it does not pull the score down.
 */
object EnergyEngine {

    const val AGE = 44.0
    const val HEIGHT_CM = 175.0

    /** Everything the engine can look at. null = غير متاح. */
    data class In(
        // النوم
        val sleepHours: Double? = null,
        val sleepSource: String = "measured",     // measured | manual
        val sleepEfficiency: Double? = null,      // 0..1 (من مراحل النوم)
        val sleepQualityManual: Double? = null,   // 0..10
        // الفسيولوجيا
        val hrv: Double? = null,
        val hrvBaseline: Double? = null,
        val rhr: Double? = null,
        val rhrBaseline: Double? = null,
        // النشاط اليوم
        val steps: Double? = null,
        val distanceKm: Double? = null,
        val activeKcal: Double? = null,
        val totalKcalOut: Double? = null,
        val exerciseMinutes: Double? = null,
        val vigorousMinutes: Double? = null,
        val moderateMinutes: Double? = null,
        // الحمل المتراكم (نقاط محفوظة من الأيام السابقة)
        val load48: Double? = null,
        val load72: Double? = null,
        // التغذية
        val kcalIn: Double? = null,
        val kcalInSource: String = "none",        // measured | manual | none
        val carbsG: Double? = null,
        val proteinG: Double? = null,
        val fatG: Double? = null,
        val waterL: Double? = null,
        val minutesSinceMeal: Double? = null,
        // الجسم
        val weightKg: Double? = null,
        val weightSource: String = "none",        // measured | manual | estimate | none
        // إدخال يدوي
        val stress: Double? = null,               // 1..10
        val energyFeel: Double? = null,           // 1..10
        val fatigue: Double? = null,              // 1..10
        val soreness: Double? = null,             // 1..10
        val pain: String = "none",                // none | upper | lower | joint
        val lastStrength: String = "none",        // none | upper | lower
        // الساعة
        val minutesAwake: Double = 300.0,
        val hourNow: Double = 12.0
    )

    data class Part(
        val key: String,
        val label: String,
        val value: Double,      // 0..100، أو -1 = غير متاح
        val weight: Double,
        val source: String      // measured | manual | estimate | none
    )

    data class Rec(val title: String, val why: String)

    data class Out(
        val available: Int,
        val recovery: Int,
        val fuel: Int,
        val load: Int,
        val overall: Int,
        val confidence: Int,
        val measured: Int,
        val manual: Int,
        val estimate: Int,
        val missing: Int,
        val activityClass: String,
        val loadPoints: Double,
        val rec: Rec,
        val sleepHours: Double?,
        val hrv: Double?,
        val hrvBaseline: Double?,
        val rhr: Double?,
        val rhrBaseline: Double?,
        val steps: Double?,
        val distanceKm: Double?,
        val kcalIn: Double?,
        val kcalOut: Double?,
        val kcalOutSource: String,   // measured (إجمالي محروق من Health Connect) | estimate (BMR + نشاط) | none
        val activeKcal: Double?,
        val proteinG: Double?,
        val waterL: Double?,
        val parts: List<Part>,
        val missingKeys: List<String>,
        val chart: List<Int>,
        val chartStartHour: Int
    )

    // ---------------------------------------------------------------- helpers

    private fun clamp(v: Double, a: Double, b: Double): Double = if (v < a) a else if (v > b) b else v

    /** Piecewise linear map: map(x, x0,y0, x1,y1, ...) with increasing x. */
    private fun map(x: Double, vararg p: Double): Double {
        if (p.size < 4) return 0.0
        if (x <= p[0]) return p[1]
        var i = 0
        while (i + 3 < p.size) {
            val x0 = p[i]; val y0 = p[i + 1]; val x1 = p[i + 2]; val y1 = p[i + 3]
            if (x <= x1) return if (x1 == x0) y1 else y0 + (y1 - y0) * (x - x0) / (x1 - x0)
            i += 2
        }
        return p[p.size - 1]
    }

    /** Weighted mean over the parts that exist. -1 when nothing is available. */
    private fun weighted(parts: List<Part>): Int {
        val live = parts.filter { it.value >= 0.0 }
        val w = live.sumOf { it.weight }
        if (w <= 0.0) return -1
        return clamp(live.sumOf { it.value * it.weight } / w, 0.0, 100.0).roundToInt()
    }

    private fun sleepDurationScore(h: Double): Double = map(
        h,
        0.0, 0.0, 3.0, 15.0, 4.0, 35.0, 5.0, 50.0, 6.0, 68.0, 7.0, 86.0,
        7.5, 100.0, 8.5, 100.0, 9.5, 88.0, 11.0, 70.0, 13.0, 55.0
    )

    /** منحنى الساعة البيولوجية: إزاحة على الطاقة حسب ساعات الاستيقاظ. */
    private fun circadian(minutesAwake: Double): Double = map(
        minutesAwake,
        0.0, -9.0, 60.0, -4.0, 180.0, 1.0, 300.0, 4.0, 480.0, 3.0,
        660.0, -2.0, 840.0, -8.0, 1020.0, -14.0, 1260.0, -18.0
    )


    /** نقاط الحمل اليومية: خطوات + سعرات نشطة + دقائق تمرين موزونة بالشدة. null لو مفيش أي بيانات حركة. */
    fun loadPoints(
        steps: Double?,
        activeKcal: Double?,
        vigorousMinutes: Double?,
        moderateMinutes: Double?,
        exerciseMinutes: Double?
    ): Double? {
        if (steps == null && activeKcal == null && exerciseMinutes == null) return null
        return (steps ?: 0.0) / 1000.0 + (activeKcal ?: 0.0) / 10.0 +
            (vigorousMinutes ?: 0.0) * 2.2 + (moderateMinutes ?: 0.0) * 1.2
    }

    // ---------------------------------------------------------------- engine

    fun compute(i: In): Out {
        val missing = ArrayList<String>()
        val parts = ArrayList<Part>()

        // ======================= النوم =======================
        val sleepParts = ArrayList<Part>()
        if (i.sleepHours != null) {
            sleepParts += Part("sleep_duration", "مدة النوم", sleepDurationScore(i.sleepHours), 0.65, i.sleepSource)
        } else {
            missing.add("ساعات النوم")
        }
        val quality: Part? = when {
            i.sleepEfficiency != null -> Part(
                "sleep_quality", "جودة النوم",
                map(clamp(i.sleepEfficiency, 0.4, 1.0), 0.60, 30.0, 0.75, 55.0, 0.85, 75.0, 0.92, 90.0, 0.98, 100.0),
                0.35, "measured"
            )
            i.sleepQualityManual != null -> Part(
                "sleep_quality", "جودة النوم",
                clamp(i.sleepQualityManual, 0.0, 10.0) * 10.0, 0.35, "manual"
            )
            else -> null
        }
        if (quality != null) sleepParts += quality else missing.add("جودة النوم")
        val sleepScore = weighted(sleepParts)
        parts.addAll(sleepParts)

        // ======================= التعافي =======================
        val recParts = ArrayList<Part>()
        if (sleepScore >= 0) {
            recParts += Part("recovery_sleep", "النوم", sleepScore.toDouble(), 0.40,
                if (sleepParts.any { it.source == "manual" }) "manual" else "measured")
        } else {
            missing.add("التعافي من النوم")
        }
        if (i.hrv != null && i.hrvBaseline != null && i.hrvBaseline > 1.0) {
            val ratio = i.hrv / i.hrvBaseline
            recParts += Part("recovery_hrv", "HRV مقابل خطك الأساسي",
                map(ratio, 0.60, 15.0, 0.75, 35.0, 0.90, 55.0, 1.00, 72.0, 1.10, 88.0, 1.25, 100.0, 1.60, 100.0),
                0.20, "measured")
        } else {
            missing.add("HRV (السجل التاريخي)")
        }
        if (i.rhr != null && i.rhrBaseline != null) {
            val d = i.rhr - i.rhrBaseline
            recParts += Part("recovery_rhr", "نبض الراحة مقابل خطك",
                map(d, -12.0, 100.0, -6.0, 92.0, -2.0, 82.0, 0.0, 72.0, 3.0, 58.0, 6.0, 42.0, 10.0, 25.0, 16.0, 10.0),
                0.15, "measured")
        } else {
            missing.add("نبض الراحة (السجل التاريخي)")
        }
        if (i.fatigue != null || i.soreness != null) {
            val f = i.fatigue ?: 5.0
            val s = i.soreness ?: 3.0
            val subj = 100.0 - ((f - 1.0) / 9.0 * 70.0 + (s - 1.0) / 9.0 * 30.0)
            recParts += Part("recovery_subjective", "تعبك وآلام عضلاتك", clamp(subj, 0.0, 100.0), 0.15, "manual")
        } else {
            missing.add("الإحساس بالتعب وآلام العضلات")
        }
        if (i.stress != null) {
            recParts += Part("recovery_stress", "الإجهاد الذاتي",
                clamp(100.0 - (i.stress - 1.0) / 9.0 * 100.0, 0.0, 100.0), 0.10, "manual")
        } else {
            missing.add("مستوى الإجهاد (إدخال يدوي)")
        }
        val recovery = weighted(recParts)
        parts.addAll(recParts)

        // ======================= الوقود =======================
        val fuelParts = ArrayList<Part>()
        val bmr: Double? = i.weightKg?.let { w -> 10.0 * w + 6.25 * HEIGHT_CM - 5.0 * AGE + 5.0 }
        val targetIn: Double? = bmr?.let { it * 1.2 + (i.activeKcal ?: 0.0) }
        if (i.kcalIn != null && targetIn != null && targetIn > 800.0) {
            val r = i.kcalIn / targetIn
            fuelParts += Part("fuel_intake", "السعرات المتناولة",
                map(r, 0.0, 10.0, 0.25, 30.0, 0.50, 55.0, 0.70, 80.0, 0.85, 100.0, 1.15, 100.0, 1.40, 80.0, 1.80, 55.0, 2.50, 30.0),
                0.30, if (i.kcalInSource == "manual") "manual" else "measured")
        } else {
            missing.add("السعرات المتناولة")
        }
        val wForMacros = i.weightKg ?: 80.0
        val macroSource = when (i.weightSource) {
            "measured", "manual" -> if (i.kcalInSource == "manual") "manual" else "measured"
            else -> "estimate"
        }
        if (i.proteinG != null) {
            val r = i.proteinG / (1.6 * wForMacros)
            fuelParts += Part("fuel_protein", "البروتين",
                map(r, 0.0, 20.0, 0.35, 45.0, 0.60, 65.0, 0.85, 90.0, 1.00, 100.0, 1.60, 100.0, 2.20, 85.0),
                0.20, macroSource)
        } else {
            missing.add("البروتين")
        }
        if (i.carbsG != null) {
            val r = i.carbsG / (3.5 * wForMacros)
            fuelParts += Part("fuel_carbs", "الكربوهيدرات",
                map(r, 0.0, 15.0, 0.30, 45.0, 0.55, 70.0, 0.80, 95.0, 1.00, 100.0, 1.50, 95.0, 2.20, 75.0),
                0.15, macroSource)
        } else {
            missing.add("الكربوهيدرات")
        }
        if (i.fatG != null) {
            val r = i.fatG / (0.9 * wForMacros)
            fuelParts += Part("fuel_fat", "الدهون",
                map(r, 0.0, 25.0, 0.30, 50.0, 0.60, 85.0, 1.00, 100.0, 1.70, 80.0, 2.50, 50.0),
                0.10, macroSource)
        } else {
            missing.add("الدهون")
        }
        if (i.minutesSinceMeal != null) {
            fuelParts += Part("fuel_timing", "توقيت آخر وجبة",
                map(i.minutesSinceMeal, 0.0, 85.0, 45.0, 95.0, 60.0, 100.0, 240.0, 100.0, 300.0, 78.0, 420.0, 50.0, 600.0, 25.0),
                0.10, "manual")
        } else {
            missing.add("وقت آخر وجبة")
        }
        if (i.waterL != null) {
            val need = 2.3 + (i.exerciseMinutes ?: 0.0) / 60.0 * 0.5
            val r = i.waterL / need
            fuelParts += Part("fuel_water", "الترطيب",
                map(r, 0.0, 10.0, 0.30, 40.0, 0.55, 65.0, 0.80, 88.0, 1.00, 100.0, 1.40, 100.0),
                0.15, if (i.kcalInSource == "measured") "measured" else "manual")
        } else {
            missing.add("الترطيب (الترطيب المسجّل)")
        }
        val fuel = weighted(fuelParts)
        parts.addAll(fuelParts)

        // ======================= الحمل البدني =======================
        val loadToday: Double? = loadPoints(
            i.steps, i.activeKcal, i.vigorousMinutes, i.moderateMinutes, i.exerciseMinutes
        )
        if (loadToday == null) missing.add("الحركة اليوم (خطوات/سعرات نشطة)")
        val weightedLoad: Double? = loadToday?.let { t ->
            val l48 = i.load48 ?: t
            val l72 = i.load72 ?: l48
            0.5 * t + 0.3 * l48 + 0.2 * l72
        }
        val loadScore = weightedLoad?.let {
            map(it, 0.0, 0.0, 20.0, 15.0, 50.0, 35.0, 90.0, 52.0, 140.0, 68.0, 200.0, 82.0, 300.0, 95.0, 400.0, 100.0).roundToInt()
        } ?: -1
        val activityClass = when {
            weightedLoad == null -> "unknown"
            weightedLoad < 15.0 -> "none"
            weightedLoad < 50.0 -> "light"
            weightedLoad < 120.0 -> "moderate"
            else -> "vigorous"
        }

        // ======================= الطاقة المتاحة الآن =======================
        val recBase = if (recovery >= 0) recovery.toDouble() else 50.0
        fun availableAt(minutesAwake: Double, loadScale: Double): Double {
            var v = 45.0 + 0.30 * (recBase - 50.0)
            if (fuel >= 0) v += 0.15 * (fuel - 50.0)
            if (i.energyFeel != null) v += 0.20 * (i.energyFeel * 10.0 - 50.0)
            v += circadian(minutesAwake)
            if (weightedLoad != null) {
                v -= (weightedLoad - 25.0).coerceIn(0.0, 220.0) / 10.0 * loadScale
            }
            return clamp(v, 5.0, 100.0)
        }
        val available = availableAt(i.minutesAwake, 1.0).roundToInt()

        // ======================= المؤشر العام =======================
        val overallParts = ArrayList<Part>()
        if (recovery >= 0) overallParts += Part("overall_recovery", "التعافي", recovery.toDouble(), 0.40, "measured")
        if (fuel >= 0) overallParts += Part("overall_fuel", "الوقود", fuel.toDouble(), 0.25, "measured")
        overallParts += Part("overall_available", "الطاقة المتاحة", available.toDouble(), 0.20, "estimate")
        if (loadScore >= 0) overallParts += Part("overall_load", "الحمل (معكوس)", (100 - loadScore).toDouble(), 0.15, "measured")
        val overall = weighted(overallParts)
        parts.addAll(overallParts)

        // ======================= الموثوقية =======================
        val cov = ArrayList<Pair<Double, String>>()
        cov.add(0.18 to if (i.sleepHours != null) i.sleepSource else "none")
        cov.add(0.06 to (quality?.source ?: "none"))
        cov.add(0.08 to if (i.hrv != null && i.hrvBaseline != null) "measured" else "none")
        cov.add(0.06 to if (i.rhr != null && i.rhrBaseline != null) "measured" else "none")
        cov.add(0.07 to if (i.fatigue != null || i.soreness != null) "manual" else "none")
        cov.add(0.05 to if (i.stress != null) "manual" else "none")
        cov.add(0.10 to (if (i.kcalIn != null) i.kcalInSource else "none"))
        cov.add(0.06 to (if (i.proteinG != null) macroSource else "none"))
        cov.add(0.05 to (if (i.carbsG != null) macroSource else "none"))
        cov.add(0.04 to (if (i.fatG != null) macroSource else "none"))
        cov.add(0.04 to if (i.minutesSinceMeal != null) "manual" else "none")
        cov.add(0.05 to if (i.waterL != null) "manual" else "none")
        cov.add(0.08 to if (i.steps != null) "measured" else "none")
        cov.add(0.06 to if (i.activeKcal != null) "measured" else "none")
        cov.add(0.05 to if (i.exerciseMinutes != null) "measured" else "none")
        cov.add(0.03 to i.weightSource)
        val totalW = cov.sumOf { it.first }
        fun share(src: String): Int =
            (100.0 * cov.filter { it.second == src }.sumOf { it.first } / totalW).roundToInt()
        val measuredShare = share("measured")
        val manualShare = share("manual")
        val estimateShare = share("estimate")
        val missingShare = 100 - measuredShare - manualShare - estimateShare
        val confidence = (100 - missingShare).coerceIn(0, 100)

        val rec = recommend(i, recovery, fuel, weightedLoad, activityClass, available)

        val chart = ArrayList<Int>()
        for (k in 0..16) {
            val ma = k * 60.0
            chart.add(availableAt(ma, (ma / 960.0).coerceIn(0.0, 1.0)).roundToInt())
        }
        val chartStartHour = (((i.hourNow - i.minutesAwake / 60.0).toInt() % 24) + 24) % 24

        val kcalOut = i.totalKcalOut ?: bmr?.let { it * 1.2 + (i.activeKcal ?: 0.0) }
        val kcalOutSource = when {
            i.totalKcalOut != null -> "measured"
            kcalOut != null -> "estimate"
            else -> "none"
        }

        return Out(
            available = available,
            recovery = recovery,
            fuel = fuel,
            load = loadScore,
            overall = if (overall >= 0) overall else available,
            confidence = confidence,
            measured = measuredShare,
            manual = manualShare,
            estimate = estimateShare,
            missing = missingShare,
            activityClass = activityClass,
            loadPoints = weightedLoad ?: 0.0,
            rec = rec,
            sleepHours = i.sleepHours,
            hrv = i.hrv,
            hrvBaseline = i.hrvBaseline,
            rhr = i.rhr,
            rhrBaseline = i.rhrBaseline,
            steps = i.steps,
            distanceKm = i.distanceKm,
            kcalIn = i.kcalIn,
            kcalOut = kcalOut,
            kcalOutSource = kcalOutSource,
            activeKcal = i.activeKcal,
            proteinG = i.proteinG,
            waterL = i.waterL,
            parts = parts,
            missingKeys = missing,
            chart = chart,
            chartStartHour = chartStartHour
        )
    }

    // ------------------------------------------------------------ التوصية

    private fun pct(v: Int): String = if (v >= 0) "$v/100" else "غير متاح"

    /**
     * التوصية الرياضية. القاعدة الصلبة: مؤشر وقود عالٍ لا يفتح تمارين مقاومة إذا كان التعافي ضعيفًا.
     * الترتيب: ألم مفصلي ← تعافٍ منخفض جدًا ← حمل متراكم عالٍ ← بوابات التعافي ← حمل اليوم.
     */
    fun recommend(i: In, recovery: Int, fuel: Int, load: Double?, cls: String, available: Int): Rec {
        val r = if (recovery >= 0) recovery else 50
        val l = load ?: 0.0
        val sore = i.soreness ?: 0.0
        val fuelLine = if (fuel >= 0) "، الوقود ${pct(fuel)}" else "، الوقود غير مسجّل"
        val loadLine = "الحمل على 72 ساعة ${l.roundToInt()} نقطة"

        if (i.pain == "joint") {
            return Rec(
                "راحة",
                "سجّلت ألمًا حادًا أو في المفاصل، والتمرين عليه يزيد الأمر سوءًا. لو الألم مستمر أو معه تورم، راجع طبيبًا."
            )
        }
        if (recovery < 0) {
            return Rec(
                "مشي خفيف",
                "التعافي غير متاح لسه، مفيش قراءات نوم أو HRV أو نبض راحة. اعمل مزامنة من الترس أو أدخل بياناتك، والحركة الخفيفة النهارده آمنة في كل الأحوال."
            )
        }
        if (r < 35) {
            return Rec(
                "راحة",
                "التعافي ${pct(r)}، جسمك في أضعف نقطة تعافٍ اليوم$fuelLine. $loadLine. حتى لو أكلت كويس، الوقود مش بيعوّض التعافي."
            )
        }
        if (i.sleepHours != null && i.sleepHours < 5.0) {
            return Rec(
                "مشي خفيف",
                "نمت ${String.format(Locale.US, "%.1f", i.sleepHours)} ساعة بس، والنوم هو العامل الأساسي في التعافي. مشي خفيف 20–30 دقيقة وإطالة، وبلاش مقاومة ثقيلة النهارده$fuelLine."
            )
        }
        if (r < 50) {
            val title = if (l >= 100.0) "إطالات واستشفاء" else "مشي خفيف"
            val why = if (l >= 100.0)
                "التعافي ${pct(r)} مع حمل متراكم $loadLine، حركة خفيفة وإطالة أفضل من جلسة تمرين."
            else
                "التعافي ${pct(r)}. مشي 20–30 دقيقة بنبض هادي ينشّط الدورة الدموية من غير ما يزوّد الحمل$fuelLine."
            return Rec(title, why)
        }
        if (l >= 150.0 && r < 75) {
            return Rec(
                "إطالات واستشفاء",
                "حمل آخر 72 ساعة عالٍ (${l.roundToInt()} نقطة) والتعافي ${pct(r)} لسه ما لحقش. يوم استشفاء الآن يمنع الإجهاد المتراكم."
            )
        }
        if (r < 60) {
            return if (l >= 90.0) Rec(
                "مشي خفيف",
                "التعافي ${pct(r)} والحمل ${l.roundToInt()} نقطة، مش وقت مقاومة. مشي خفيف 25–35 دقيقة مع إطالة."
            ) else Rec(
                "كارديو متوسط",
                "التعافي ${pct(r)} يسمح بكارديو متوسط (20–30 دقيقة، نبض تقدر تتكلم معاه)، وممنوع مقاومة ثقيلة النهارده$fuelLine."
            )
        }
        if (sore >= 7.0) {
            return Rec(
                "مشي خفيف",
                "عضلاتك مرهقة ($sore من 10) مع تعافٍ ${pct(r)}، حركة خفيفة وإطالة أفضل من تمرين يزيد التمزق العضلي."
            )
        }
        if (l >= 120.0) {
            return Rec(
                "مشي خفيف",
                "الحمل المتراكم ${l.roundToInt()} نقطة عالي. تعافيك ${pct(r)} كويس، لكن الجسم محتاج يوم أخف عشان الحمل ينزل."
            )
        }
        if (r >= 72 && l < 60.0 && (fuel < 0 || fuel >= 55) && (i.sleepHours != null && i.sleepHours >= 7.0)) {
            return Rec(
                "تمارين مقاومة ثقيلة",
                "تعافٍ ${pct(r)}$fuelLine، والحمل منخفض (${l.roundToInt()} نقطة)، جسمك مستعد لحمل ثقيل: 3–5 مجموعات، 4–8 تكرارات، وقّف قبل الفشل بتكرار."
            )
        }
        if (r >= 65 && l < 90.0) {
            return Rec(
                "تمارين مقاومة متوسطة",
                "تعافٍ ${pct(r)}$fuelLine والحمل ${l.roundToInt()} نقطة، مقاومة متوسطة: 3 مجموعات، 8–12 تكرار، سيب 2–3 تكرارات في الاحتياط."
            )
        }
        return Rec(
            "كارديو متوسط",
            "التعافي ${pct(r)} متوسط والحمل ${l.roundToInt()} نقطة. كارديو متوسط 25–35 دقيقة أنسب من مقاومة ثقيلة النهارده."
        )
    }

    // ------------------------------------------------------------ JSON للواجهة

    /** JSON flat للواجهة والويدجيت. مفاتيح ثابتة، والقيم الناقصة null. */
    /** نقطة دخول عامة: JSON النتيجة. */
    fun json(o: Out): String = o.toJson()

    fun Out.toJson(): String {
        fun n(v: Double?): String = if (v == null) "null" else String.format(Locale.US, "%.1f", v)
        fun s(v: String): String = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val b = StringBuilder(4096)
        b.append("{")
        b.append("\"available\":").append(available).append(',')
        b.append("\"recovery\":").append(recovery).append(',')
        b.append("\"fuel\":").append(fuel).append(',')
        b.append("\"load\":").append(load).append(',')
        b.append("\"overall\":").append(overall).append(',')
        b.append("\"confidence\":").append(confidence).append(',')
        b.append("\"measured\":").append(measured).append(',')
        b.append("\"manual\":").append(manual).append(',')
        b.append("\"estimate\":").append(estimate).append(',')
        b.append("\"missing\":").append(missing).append(',')
        b.append("\"activityClass\":").append(s(activityClass)).append(',')
        b.append("\"loadPoints\":").append(String.format(Locale.US, "%.0f", loadPoints)).append(',')
        b.append("\"rec\":").append(s(rec.title)).append(',')
        b.append("\"why\":").append(s(rec.why)).append(',')
        b.append("\"sleepHours\":").append(n(sleepHours)).append(',')
        b.append("\"hrv\":").append(n(hrv)).append(',')
        b.append("\"hrvBaseline\":").append(n(hrvBaseline)).append(',')
        b.append("\"rhr\":").append(n(rhr)).append(',')
        b.append("\"rhrBaseline\":").append(n(rhrBaseline)).append(',')
        b.append("\"steps\":").append(n(steps)).append(',')
        b.append("\"distanceKm\":").append(n(distanceKm)).append(',')
        b.append("\"kcalIn\":").append(n(kcalIn)).append(',')
        b.append("\"kcalOut\":").append(n(kcalOut)).append(',')
        b.append("\"kcalOutSource\":").append(s(kcalOutSource)).append(',')
        b.append("\"activeKcal\":").append(n(activeKcal)).append(',')
        b.append("\"proteinG\":").append(n(proteinG)).append(',')
        b.append("\"waterL\":").append(n(waterL)).append(',')
        b.append("\"chartStartHour\":").append(chartStartHour).append(',')
        b.append("\"chart\":[")
        chart.forEachIndexed { idx, v -> if (idx > 0) b.append(','); b.append(v) }
        b.append("],")
        b.append("\"parts\":[")
        parts.forEachIndexed { idx, p ->
            if (idx > 0) b.append(',')
            b.append("{\"k\":").append(s(p.key))
            b.append(",\"l\":").append(s(p.label))
            b.append(",\"v\":").append(String.format(Locale.US, "%.0f", p.value))
            b.append(",\"s\":").append(s(p.source)).append('}')
        }
        b.append("],")
        b.append("\"missingKeys\":[")
        missingKeys.forEachIndexed { idx, k -> if (idx > 0) b.append(','); b.append(s(k)) }
        b.append("]}")
        return b.toString()
    }
}
