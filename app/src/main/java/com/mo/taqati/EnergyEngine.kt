package com.mo.taqati

import kotlin.math.roundToInt

/**
 * طاقتي v4.0: تقديرات من عدة مؤشرات. البيانات الناقصة لا تُحسب صفرًا، وأوزانها تتوزع على المتاح.
 *
 * المحرك ده pure Kotlin من غير أي اعتماد على أندرويد، فبيتختبر على الـJVM.
 * تحويل النتيجة لـJSON حصل في EnergyJson عشان المحرك يفضل قابل للاختبار.
 */
object EnergyEngine {

    const val AGE = 44.0
    const val HEIGHT_CM = 175.0

    /** أقصى نبض تقديري من العمر: 220 − 44 = 176. */
    const val MAX_HR = 220.0 - AGE

    /** كل اللي المحرك بيبص عليه. null = غير متاح. */
    data class In(
        val sleepHours: Double? = null,
        val sleepSource: String = "measured",
        val sleepEfficiency: Double? = null,
        val sleepQualityManual: Double? = null,
        val hrv: Double? = null,
        val hrvBaseline: Double? = null,
        val rhr: Double? = null,
        val rhrBaseline: Double? = null,
        val steps: Double? = null,
        val distanceKm: Double? = null,
        val activeKcal: Double? = null,
        val totalKcalOut: Double? = null,
        val exerciseMinutes: Double? = null,
        val vigorousMinutes: Double? = null,
        val moderateMinutes: Double? = null,
        val load48: Double? = null,
        val load72: Double? = null,
        val kcalIn: Double? = null,
        val kcalInSource: String = "none",
        val carbsG: Double? = null,
        val proteinG: Double? = null,
        val fatG: Double? = null,
        val waterL: Double? = null,
        val minutesSinceMeal: Double? = null,
        val weightKg: Double? = null,
        val weightSource: String = "none",
        val stress: Double? = null,
        val energyFeel: Double? = null,
        val fatigue: Double? = null,
        val soreness: Double? = null,
        val pain: String = "none",
        val lastStrength: String = "none",
        val minutesAwake: Double = 300.0,
        val hourNow: Double = 12.0,
        val sessions: List<Session> = emptyList(),
        /** حمل الأيام السابقة (0..100) عشان سقف المجهود يبقى من سجله هو. */
        val loadHistory: List<Double> = emptyList()
    )

    data class Part(val key: String, val label: String, val source: String, val value: Int)

    /** جلسة تمرين مسجّلة: المجموعة العضلية وكام ساعة عدّت عليها. */
    data class Session(val group: String, val hoursAgo: Double, val minutes: Double? = null)

    /** منطقة على خريطة الجسم: جاهزة / بتستشفى / لسه / مفيش بيانات. */
    data class ZoneRecovery(
        val key: String,
        val label: String,
        val hoursSince: Double?,
        val recovery: Int,
        val state: String
    )

    /** استشفاء مجموعة عضلية: نسبة تقديرية من وقت الجلسة، وجاهزة للتمرين ولا لأ. */
    data class GroupRecovery(
        val key: String,
        val label: String,
        val hoursSince: Double,
        val recovery: Int,
        val ready: Boolean
    )

    data class Out(
        val available: Int,
        val recovery: Int,
        val fuel: Int,
        val load: Int,
        val strain: Int,
        val overall: Int,
        val rec: String,
        val why: String,
        val measured: Int,
        val manual: Int,
        val estimate: Int,
        val missing: Int,
        val confidence: Int,
        val parts: List<Part>,
        val missingKeys: List<String>,
        val chart: List<Int>,
        val chartStartHour: Int,
        val sleepHours: Double?,
        val hrv: Double?,
        val hrvBaseline: Double?,
        val rhr: Double?,
        val rhrBaseline: Double?,
        val steps: Double?,
        val distanceKm: Double?,
        val activeKcal: Double?,
        val kcalOut: Double?,
        val kcalOutSource: String,
        val kcalIn: Double?,
        val proteinG: Double?,
        val waterL: Double?,
        val loadPoints: Int,
        val activityClass: String,
        val readiness: Int,
        val readinessParts: List<Part>,
        val groups: List<GroupRecovery>,
        val predict: List<Int>,
        val predictStartHour: Int,
        val sleepScore: Int,
        val exertion: Int,
        val exertionCeiling: Int,
        val zones: List<ZoneRecovery>
    )

    private fun clip(v: Double) = v.coerceIn(0.0, 100.0)

    /** خط متعدد: map(x, x0,y0, x1,y1, ...) بنقاط x متزايدة. */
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

    private fun mix(p: List<Pair<Double?, Double>>): Double? {
        val have = p.filter { it.first != null }
        val w = have.sumOf { it.second }
        return if (w == 0.0) null else have.sumOf { it.first!! * it.second } / w
    }

    /**
     * المتناول مقابل حصته لحد الساعة دي: كامل بين 0.85 و1.15، وبينزل لو قل أو زاد.
     * الحد الأعلى هو اللي بيمنع إن الأكل الزيادة ياخد درجة كاملة.
     */
    private fun intakeScore(ratio: Double): Double = map(
        ratio,
        0.0, 10.0, 0.25, 30.0, 0.50, 55.0, 0.70, 80.0, 0.85, 100.0,
        1.15, 100.0, 1.40, 78.0, 1.80, 52.0, 2.50, 28.0
    )

    /** سقف لدرجة الوقود كلها لما المتناول يعدّي احتياج اليوم كامل. */
    private fun overeatingCap(ratio: Double): Double = map(
        ratio,
        0.90, 100.0, 1.15, 88.0, 1.30, 70.0, 1.50, 50.0, 2.00, 25.0
    )

    /** نقاط الحركة اليومية 0..100: خطوات + تمرين موزون بالشدة، أو السعرات النشطة لو أكبر. */
    fun loadPoints(steps: Double?, active: Double?, vig: Double?, mod: Double?, ex: Double?): Double? {
        if (listOf(steps, active, vig, mod, ex).all { it == null }) return null
        val training = (vig ?: 0.0) * 1.1 + (mod ?: 0.0) * 0.6 +
            ((ex ?: 0.0) - (vig ?: 0.0) - (mod ?: 0.0)).coerceAtLeast(0.0) * 0.25
        // السعرات النشطة بتشمل المشي والتمرين، فبناخد الأكبر بدل الجمع المزدوج
        return clip(maxOf((steps ?: 0.0) / 250.0 + training, (active ?: 0.0) / 10.0))
    }

    fun compute(i: In): Out {
        val parts = ArrayList<Part>()
        val cov = ArrayList<Pair<String, Double>>()
        val missing = ArrayList<String>()
        fun part(key: String, label: String, source: String, v: Double?, w: Double): Pair<Double?, Double> {
            val src = if (v == null) "none" else source
            parts.add(Part(key, label, src, if (v == null) -1 else clip(v).roundToInt()))
            cov.add(src to w)
            if (v == null) missing.add(label)
            return v to w
        }

        // ---- النوم: منحنى v3.1 نفسه (7.5 لـ8.5 ساعة = كامل، وقلة النوم بتنزّل الدرجة) ----
        val duration = i.sleepHours?.let {
            map(it, 0.0, 0.0, 3.0, 15.0, 4.0, 35.0, 5.0, 50.0, 6.0, 68.0, 7.0, 86.0,
                7.5, 100.0, 8.5, 100.0, 9.5, 88.0, 11.0, 70.0, 13.0, 55.0)
        }
        val quality = i.sleepEfficiency?.let { clip((it - 0.6) / 0.35 * 100) } ?: i.sleepQualityManual?.times(10)
        val sleep = mix(listOf(duration to 0.65, quality to 0.35))

        val hrv = if (i.hrv != null && i.hrvBaseline != null && i.hrvBaseline > 0)
            clip(75 + (i.hrv / i.hrvBaseline - 1) * 150) else null
        val rhr = if (i.rhr != null && i.rhrBaseline != null) clip(75 - (i.rhr - i.rhrBaseline) * 5) else null

        // ---- الإجهاد البدني 0..100: حركة النهارده + متوسط آخر يومين وتلاتة ----
        val moved = loadPoints(i.steps, i.activeKcal, i.vigorousMinutes, i.moderateMinutes, i.exerciseMinutes)
        val strain = mix(listOf(moved to 0.50, i.load48 to 0.35, i.load72 to 0.15))?.let { clip(it) }
        val prior = strain?.let { clip(100 - it * 0.7) }
        val body = mix(listOf(
            i.fatigue?.let { (10 - it) / 9 * 100 } to 0.4,
            i.soreness?.let { (10 - it) / 9 * 100 } to 0.35,
            i.stress?.let { (10 - it) / 9 * 100 } to 0.25
        ))

        val recovery = mix(listOf(
            part("recovery_sleep", "النوم", i.sleepSource, sleep, 0.40),
            part("recovery_hrv", "HRV مقارنة بمتوسطك", "measured", hrv, 0.20),
            part("recovery_rhr", "نبض الراحة مقارنة بمتوسطك", "measured", rhr, 0.15),
            part("recovery_load", "الإجهاد البدني من الحركة", "estimate", prior, 0.10),
            part("recovery_body", "تعبك وآلامك وإجهادك", "manual", body, 0.15)
        ))

        // ---- الاستعداد البدني: "أقدر أشيل حديد النهارده؟" ----
        // رقم مستقل عن الطاقة المتاحة: الوزن الأكبر للحمل التراكمي والجسم، مش للنوم،
        // وما بيدخلش في المؤشر العام ولا في الطاقة المتاحة.
        val readinessLoad = strain?.let { clip(100 - it) }
        val readiness = mix(listOf(
            sleep to 0.30,
            hrv to 0.20,
            rhr to 0.15,
            readinessLoad to 0.20,
            body to 0.15
        ))
        val readinessParts = listOf(
            Part(
                "readiness_sleep", "النوم",
                if (sleep == null) "none" else i.sleepSource,
                if (sleep == null) -1 else clip(sleep).roundToInt()
            ),
            Part(
                "readiness_hrv", "HRV مقارنة بمتوسطك",
                if (hrv == null) "none" else "measured",
                if (hrv == null) -1 else hrv.roundToInt()
            ),
            Part(
                "readiness_rhr", "نبض الراحة مقارنة بمتوسطك",
                if (rhr == null) "none" else "measured",
                if (rhr == null) -1 else rhr.roundToInt()
            ),
            Part(
                "readiness_load", "الحمل التراكمي",
                if (readinessLoad == null) "none" else "estimate",
                if (readinessLoad == null) -1 else readinessLoad.roundToInt()
            ),
            Part(
                "readiness_body", "تعبك وآلامك وإجهادك",
                if (body == null) "none" else "manual",
                if (body == null) -1 else body.roundToInt()
            )
        )

        // ---- استشفاء كل مجموعة عضلية من الجلسات المسجّلة ----
        // النافذة ساعات استشفاء تقريبية: علوي 48، رجل 72، وبتتوسّع لو الجلسة كانت أطول.
        val groupWindows = listOf(
            "upper" to 48.0, "push" to 48.0, "pull" to 48.0,
            "lower" to 72.0, "legs" to 72.0
        )
        val groupLabels = mapOf(
            "upper" to "الجزء العلوي", "push" to "دفع", "pull" to "سحب",
            "lower" to "الرجل", "legs" to "الرجل"
        )
        val groups = ArrayList<GroupRecovery>()
        for ((key, window) in groupWindows) {
            val last = i.sessions.filter { it.group == key }.minByOrNull { it.hoursAgo } ?: continue
            val factor = last.minutes?.let { (it / 60.0).coerceIn(0.7, 1.6) } ?: 1.0
            val hours = last.hoursAgo.coerceAtLeast(0.0)
            val pct = clip(hours / (window * factor) * 100)
            groups.add(GroupRecovery(key, groupLabels[key] ?: key, hours, pct.roundToInt(), pct >= 85.0))
        }
        fun familyKeys(family: String) =
            if (family == "upper") listOf("upper", "push", "pull") else listOf("lower", "legs")

        /** true = كل المجموعات المسجّلة في العائلة استشفت، false = واحدة لسه، null = مفيش تسجيل. */
        fun familyReady(family: String): Boolean? {
            val found = groups.filter { it.key in familyKeys(family) }
            if (found.isEmpty()) return null
            return found.all { it.ready }
        }

        /** أضعف مجموعة في العائلة هي اللي بتحكم جاهزيتها. */
        fun familyRecovery(family: String): Int? {
            val found = groups.filter { it.key in familyKeys(family) }
            if (found.isEmpty()) return null
            return found.minOf { it.recovery }
        }

        // ---- الوقود: المتناول مقابل حصته لحد الساعة، مع سقف لما يعدّي احتياج اليوم ----
        // أرضية 0.35 عشان فطار عادي مش يتحسب إنه زيادة على الجدول
        val dayShare = ((i.hourNow - 7) / 14).coerceIn(0.35, 1.0)
        val kg = i.weightKg
        val dayTarget = kg?.times(30) ?: 2200.0
        val energy = i.kcalIn?.let { intakeScore(it / (dayTarget * dayShare)) }
        // الماكروز بنفس منحنى السعرات: الزيادة على حصة الساعة بتنزّل الدرجة، مش بتتقص عند 100
        val protein = i.proteinG?.let { intakeScore(it / ((kg?.times(1.6) ?: 110.0) * dayShare)) }
        val carbs = i.carbsG?.let { intakeScore(it / ((kg?.times(3) ?: 220.0) * dayShare)) }
        val fat = i.fatG?.let { intakeScore(it / ((kg?.times(0.8) ?: 65.0) * dayShare)) }
        val water = i.waterL?.let { clip(it / ((kg?.times(0.033) ?: 2.5) * dayShare) * 100) }
        val meal = i.minutesSinceMeal?.let {
            map(it, 0.0, 85.0, 45.0, 95.0, 60.0, 100.0, 240.0, 100.0, 300.0, 78.0, 420.0, 50.0, 600.0, 25.0)
        }
        val food = listOf(
            part("fuel_kcal", "السعرات", i.kcalInSource, energy, 0.30),
            part("fuel_carbs", "الكارب", i.kcalInSource, carbs, 0.20),
            part("fuel_protein", "البروتين", i.kcalInSource, protein, 0.15),
            part("fuel_fat", "الدهون", i.kcalInSource, fat, 0.05),
            part("fuel_water", "المياه", "estimate", water, 0.20),
            part("fuel_meal", "توقيت آخر وجبة", "manual", meal, 0.10)
        )
        val overCap = i.kcalIn?.let { overeatingCap(it / dayTarget) }
        // من غير سعرات مفيش درجة وقود: المية وتوقيت الوجبة لوحدهم مينفعش ياخدوا 100
        val fuel = if (energy == null) null
        else mix(food)?.let { v -> if (overCap != null) minOf(v, overCap) else v }

        // ---- الطاقة المتاحة الآن: من التعافي والوقود والإحساس واليقظة، ناقص حركة النهارده ----
        val today = moved
        val feel = i.energyFeel?.let { (it - 1) / 9 * 100 }
        val awake = clip(100 - (i.minutesAwake / 60 - 3).coerceAtLeast(0.0) * 5)
        val available = if (recovery == null && feel == null) null else
            (mix(listOf(recovery to 0.45, fuel to 0.20, feel to 0.20, awake to 0.15))!! -
                (today ?: 0.0) * 0.10).coerceIn(5.0, 100.0)

        // ---- المؤشر العام: من نفس الأجزاء اللي بيعلنها ----
        val overall = mix(listOf(
            recovery to 0.40,
            fuel to 0.25,
            available to 0.20,
            today?.let { 100 - it } to 0.15
        ))

        // ---- التوصية: على الأرقام المقرّبة اللي المستخدم شايفها، مش على الكسر الداخلي ----
        val recR = recovery?.roundToInt() ?: -1
        val fuelR = fuel?.roundToInt() ?: -1
        val availR = available?.roundToInt() ?: -1
        val todayR = today?.roundToInt() ?: -1
        val strained = (i.soreness ?: 0.0) >= 7 || (strain ?: 0.0) >= 60
        val (rec, why) = when {
            i.pain == "joint" -> "راحة" to "عندك ألم حاد أو في المفاصل. لو استمر اكشف عند طبيب."
            recR < 0 -> "مشي خفيف" to "مفيش بيانات تعافي كفاية. ادخل نومك وإحساسك."
            recR < 35 -> "راحة" to "التعافي ضعيف، والأكل لوحده مش بيعوضه."
            recR < 50 -> "إطالات واستشفاء" to "التعافي أقل من المطلوب للتمرين."
            i.sleepHours != null && i.sleepHours < 6.0 ->
                "مشي خفيف" to "نمت أقل من 6 ساعات. النهارده مش يوم مقاومة."
            todayR >= 60 -> "إطالات واستشفاء" to "عملت مجهود كبير النهارده."
            recR < 65 || strained -> "مشي خفيف" to "مجهود سابق أو آلام أو تعافي متوسط."
            fuelR in 0..44 -> "كارديو متوسط" to "الوقود قليل على مقاومة تقيلة."
            recR >= 78 && fuelR >= 65 && availR >= 65 && i.pain == "none" ->
                "تمارين مقاومة ثقيلة" to "التعافي والوقود والطاقة كويسين."
            else -> "تمارين مقاومة متوسطة" to "تعافيك كويس، من غير ما توصل للفشل العضلي."
        }
        // ---- خريطة الجسم: كل منطقة بتاخد آخر جلسة غطّتها ----
        // الجلسات اللي بيتسجلها المستخدم بتغطي مناطق، والمنطقة اللي مالهاش جلسة تفضل "مفيش بيانات".
        val zoneGroups = listOf(
            Triple("chest", "الصدر", listOf("upper", "push")),
            Triple("shoulders", "الكتف", listOf("upper", "push")),
            Triple("back", "الظهر", listOf("upper", "pull")),
            Triple("arms", "الذراع", listOf("upper", "push", "pull")),
            Triple("core", "البطن", listOf("upper")),
            Triple("quads", "الفخذ الأمامي", listOf("lower", "legs")),
            Triple("hamstrings", "الفخذ الخلفي", listOf("lower", "legs")),
            Triple("glutes", "المؤخرة", listOf("lower", "legs")),
            Triple("calves", "السمانة", listOf("lower", "legs"))
        )
        val zones = zoneGroups.map { (key, label, cover) ->
            val last = i.sessions.filter { it.group in cover }.minByOrNull { it.hoursAgo }
            if (last == null) {
                ZoneRecovery(key, label, null, -1, "unknown")
            } else {
                val window = if (key in listOf("quads", "hamstrings", "glutes", "calves")) 72.0 else 48.0
                val factor = last.minutes?.let { (it / 60.0).coerceIn(0.7, 1.6) } ?: 1.0
                val hours = last.hoursAgo.coerceAtLeast(0.0)
                val pct = clip(hours / (window * factor) * 100)
                val state = when {
                    pct >= 85.0 -> "ready"
                    pct >= 40.0 -> "recovering"
                    else -> "not"
                }
                ZoneRecovery(key, label, hours, pct.roundToInt(), state)
            }
        }

        // ---- سقف المجهود: من سجله هو، مش رقم ثابت من برة ----
        // السقف = متوسط حمله في آخر 14 يوم × 1.25، بحد أدنى 60 وبحد أقصى 100.
        val hist = i.loadHistory.filter { it > 0.0 }.takeLast(14)
        val exertionCeiling = if (hist.size < 3) 100
        else (hist.average() * 1.25).coerceIn(60.0, 100.0).roundToInt()
        val exertion = today?.roundToInt() ?: -1

        // ---- التوصية: علوي ولا سفلي من اللي استشفى فعلًا، مش بالتبديل ----
        var recText = rec
        var whyText = why
        var focus = ""
        if (rec.startsWith("تمارين")) {
            val upReady = familyReady("upper")
            val loReady = familyReady("lower")
            val upPct = familyRecovery("upper")
            val loPct = familyRecovery("lower")
            if (upReady == null && loReady == null) {
                // مفيش جلسات مسجّلة: نفس القاعدة القديمة (آلامك وآخر تمرين)
                focus = when {
                    i.pain == "upper" || i.lastStrength == "upper" -> " (سفلي)"
                    i.pain == "lower" || i.lastStrength == "lower" -> " (علوي)"
                    else -> ""
                }
            } else if (upReady == true || loReady == true) {
                val upperOk = upReady == true
                val lowerOk = loReady == true
                focus = if (upperOk && lowerOk) {
                    if ((loPct ?: 0) > (upPct ?: 0)) " (سفلي)" else " (علوي)"
                } else if (upperOk) " (علوي)" else " (سفلي)"
                whyText = why + " " + if (focus == " (سفلي)")
                    "الرجل استشفت " + (loPct ?: 0) + "%."
                else "الجزء العلوي استشفى " + (upPct ?: 0) + "%."
            } else {
                // فيه جلسات مسجّلة ولسه مفيش مجموعة وصلت 85%
                recText = "إطالات واستشفاء"
                whyText = "مجموعاتك لسه بتستشفى (" +
                    groups.joinToString(" · ") { it.label + " " + it.recovery + "%" } +
                    "). المقاومة بتبدأ عند 85%."
            }
        }

        // ---- الثقة: نسبة الأوزان المتوفرة، مقسمة حسب مصدرها ----
        val totalW = cov.sumOf { it.second }
        fun share(src: String) =
            if (totalW <= 0.0) 0 else (cov.filter { it.first == src }.sumOf { it.second } / totalW * 100).roundToInt()
        val measured = share("measured")
        val manual = share("manual")
        val estimate = share("estimate")
        val missShare = share("none")
        val confidence = (measured + (manual + estimate) / 2).coerceIn(0, 100)

        // ---- منحنى تقديري من الاستيقاظ لحد الآن ----
        val hours = (i.minutesAwake / 60).toInt().coerceIn(1, 18)
        val chart = if (available == null) emptyList<Int>()
        else (0..hours).map { clip(available + (hours - it) * 2.5).roundToInt() }

        // ---- توقع الساعات الجاية: امتداد لنفس ميل المنحنى، وموسوم تقدير في الصفحة ----
        // بيبدأ من الرقم الحالي نفسه، فمفيش قفزة بين المقاس والمتوقع.
        val predict = if (available == null) emptyList()
        else (0..4).map { clip(available - it * 2.5).roundToInt() }

        // ---- السعرات المحروقة: قياس من Health Connect أو تقدير موسوم ----
        val bmr = i.weightKg?.let { w -> 10.0 * w + 6.25 * HEIGHT_CM - 5.0 * AGE + 5.0 }
        val kcalOutEstimate = bmr?.let { it * 1.2 + (i.activeKcal ?: 0.0) }
        val kcalOut = i.totalKcalOut ?: kcalOutEstimate
        val kcalOutSource = when {
            i.totalKcalOut != null -> "measured"
            kcalOutEstimate != null -> "estimate"
            else -> "none"
        }

        return Out(
            available = available?.roundToInt() ?: -1,
            recovery = recovery?.roundToInt() ?: -1,
            fuel = fuel?.roundToInt() ?: -1,
            load = today?.roundToInt() ?: -1,
            strain = strain?.roundToInt() ?: -1,
            overall = overall?.roundToInt() ?: -1,
            rec = recText + focus,
            why = whyText,
            measured = measured,
            manual = manual,
            estimate = estimate,
            missing = missShare,
            confidence = confidence,
            parts = parts,
            missingKeys = missing,
            chart = chart,
            chartStartHour = ((i.hourNow.toInt() - hours) + 24) % 24,
            sleepHours = i.sleepHours,
            hrv = i.hrv,
            hrvBaseline = i.hrvBaseline,
            rhr = i.rhr,
            rhrBaseline = i.rhrBaseline,
            steps = i.steps,
            distanceKm = i.distanceKm,
            activeKcal = i.activeKcal,
            kcalOut = kcalOut,
            kcalOutSource = kcalOutSource,
            kcalIn = i.kcalIn,
            proteinG = i.proteinG,
            waterL = i.waterL,
            loadPoints = today?.roundToInt() ?: -1,
            readiness = readiness?.roundToInt() ?: -1,
            readinessParts = readinessParts,
            groups = groups,
            predict = predict,
            predictStartHour = i.hourNow.toInt(),
            sleepScore = sleep?.roundToInt() ?: -1,
            exertion = exertion,
            exertionCeiling = exertionCeiling,
            zones = zones,
            activityClass = when {
                today == null -> "unknown"
                today < 10 -> "none"
                today < 30 -> "light"
                today < 60 -> "moderate"
                else -> "vigorous"
            }
        )
    }
}
