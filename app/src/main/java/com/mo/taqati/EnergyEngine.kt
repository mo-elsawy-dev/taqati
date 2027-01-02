package com.mo.taqati

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * طاقتي 7.0 — محرك مبني على نماذج منشورة، وكل مؤشر بيعلن معادلته ومرجعه والمدخلات اللي استخدمها.
 *
 * قواعد ثابتة:
 *  - البيانات الناقصة تُعرض "غير متاح"، ومش بتتحسب صفر ولا بتتقدر.
 *  - مفيش أي حساب للأكل أو السعرات أو المياه في المحرك خلاص.
 *  - الأوزان بتتوزع على المتاح، والمؤشر بيقول أي مدخلات دخلت فيه.
 *
 * المحرك pure Kotlin (من غير أندرويد) عشان يتختبر على الـJVM.
 */
object EnergyEngine {

    const val AGE = 44.0

    /** أقصى نبض تقديري بمعادلة تاناكا 2001: 208 − 0.7×العمر. */
    val HR_MAX = 208.0 - 0.7 * AGE

    /** احتياج النوم اللي بنقيس عليه (إجماع AASM/SRS 2015: 7 ساعات على الأقل، والهدف 7–9). */
    const val SLEEP_NEED = 8.0

    /** جلسة تمرين مسجّلة: كام يوم عدّى (0 = النهارده)، وكام ساعة، ومتوسط النبض أو RPE. */
    data class Session(
        val daysAgo: Int = 0,
        val hoursAgo: Double = 0.0,
        val minutes: Double? = null,
        val avgHr: Double? = null,
        val rpe: Double? = null,
        val group: String? = null
    )

    data class In(
        val sleepHours: Double? = null,
        val sleepEfficiency: Double? = null,
        val sleepQuality: Double? = null,
        /** ساعات النوم لآخر 14 ليلة (الأقدم الأول) لحساب نقص النوم. */
        val sleepNights: List<Double> = emptyList(),
        /** عدد جلسات النوم اللي اتدمجت في ليلة أمس. */
        val sleepSessions: Int = 0,
        /** وقت السرير للليلة المدموجة بالساعات. */
        val sleepInBed: Double? = null,
        /** قيلولة بالساعات اتجمعت مع نفس يوم النوم. */
        val napHours: Double? = null,
        val rhr: Double? = null,
        /** نبض الراحة اليومي لآخر 28 يوم. */
        val rhrHistory: List<Double> = emptyList(),
        val hrv: Double? = null,
        val hrvHistory: List<Double> = emptyList(),
        val steps: Double? = null,
        val distanceKm: Double? = null,
        val exerciseMinutes: Double? = null,
        val sessions: List<Session> = emptyList(),
        /** Hooper Index: تعب، إجهاد، آلام عضلات، جودة نوم — كل واحد 1..7. */
        val fatigue: Double? = null,
        val stress: Double? = null,
        val soreness: Double? = null,
        val energyFeel: Double? = null,
        val pain: String = "none",
        val minutesAwake: Double = 300.0,
        val hourNow: Double = 12.0
    )

    /** مدخل واحد استُخدم في مؤشر: اسمه، قيمته كنص، ومصدره. */
    data class Item(val label: String, val value: String, val source: String)

    /** مؤشر كامل: رقمه ومعادلته ومرجعه والمدخلات اللي دخلت فيه. */
    data class Indicator(
        val key: String,
        val title: String,
        val question: String,
        val value: Int,
        val display: String,
        val unit: String,
        val formula: String,
        val reference: String,
        val inputs: List<Item>,
        val missing: List<String>
    )

    data class GroupRecovery(val key: String, val label: String, val hoursSince: Double, val recovery: Int, val ready: Boolean)
    data class ZoneRecovery(val key: String, val label: String, val hoursSince: Double?, val recovery: Int, val state: String)

    data class Out(
        val available: Int,
        val recovery: Int,
        val sleepScore: Int,
        val load: Int,
        val wellness: Int,
        val hooper: Int,
        val acwr: Double,
        val acuteUnits: Double,
        val chronicUnits: Double,
        val sleepHours: Double?,
        val sleepDebt: Double?,
        val sleepSessions: Int,
        val sleepInBed: Double?,
        val napHours: Double?,
        val steps: Double?,
        val hrv: Double?,
        val hrvBaseline: Double?,
        val rhr: Double?,
        val rhrBaseline: Double?,
        val rec: String,
        val why: String,
        val indicators: List<Indicator>,
        val groups: List<GroupRecovery>,
        val zones: List<ZoneRecovery>,
        val chart: List<Int>,
        val chartStartHour: Int,
        val missing: List<String>
    )

    private fun clip(v: Double, lo: Double = 0.0, hi: Double = 100.0) = v.coerceIn(lo, hi)

    /** تنسيق ثابت بالأرقام اللاتينية مهما كانت لغة الجهاز. */
    fun fmt(v: Double?, digits: Int = 0): String = when {
        v == null -> "غير متاح"
        digits <= 0 -> String.format(java.util.Locale.US, "%.0f", v)
        else -> String.format(java.util.Locale.US, "%.${digits}f", v)
    }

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

    /** المتوسط والانحراف المعياري. */
    private fun stats(v: List<Double>): Pair<Double, Double>? {
        if (v.size < 3) return null
        val m = v.average()
        val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
        return m to sd
    }

    /**
     * أقل تغيّر معتبر = 0.5×الانحراف المعياري (Plews 2013)، وبأرضية عملية عشان ما نقسمش على صفر:
     * 1.5 نبضة لنبض الراحة و1.0 ms لـ HRV.
     */
    private fun swc(sd: Double, floor: Double) = max(0.5 * sd, floor)

    private fun mix(vararg p: Pair<Double?, Double>): Double? {
        val have = p.filter { it.first != null }
        val w = have.sumOf { it.second }
        if (w <= 0.0) return null
        return have.sumOf { it.first!! * it.second } / w
    }

    /** درجة مدة النوم: 100 بين 7 و9 ساعات (AASM/SRS 2015)، وبتنزل برة المدى. */
    fun sleepDurationScore(h: Double): Double = map(
        h, 3.0, 0.0, 4.0, 33.0, 5.0, 60.0, 6.0, 80.0, 7.0, 100.0,
        9.0, 100.0, 10.0, 80.0, 11.0, 50.0, 12.0, 20.0
    )

    /** درجة نقص النوم: 100 من غير نقص، وتنزل لصفر عند 14 ساعة نقص متراكم. */
    fun sleepDebtScore(debtHours: Double): Double = clip(100.0 - debtHours / 14.0 * 100.0)

    /**
     * نقص النوم خلال الأسبوع: مجموع العجز عن 8 ساعات في آخر 7 ليالي، والنوم الزيادة بيرجّع نص الزيادة.
     * المرجع: Van Dongen et al. 2003 (تأثير تراكم قلة النوم)، وإجماع AASM/SRS 2015 على 7 ساعات كحد أدنى.
     */
    fun sleepDebt(nights: List<Double>): Double? {
        if (nights.isEmpty()) return null
        var debt = 0.0
        for (h in nights.takeLast(7)) {
            if (h < SLEEP_NEED) debt += SLEEP_NEED - h
            else debt -= (h - SLEEP_NEED) * 0.5
        }
        return max(0.0, debt)
    }

    /** كفاءة النوم من الجلسة: (نوم فعلي ÷ وقت في السرير). 85% فأكثر = ممتاز. */
    fun efficiencyScore(eff: Double): Double = clip((eff - 0.70) / 0.15 * 100.0)

    /** نبض الراحة: 100 عند خط أساسك، وكل "أقل تغيّر معتبر" فوقه بينزل 20 درجة. */
    fun rhrScore(rhr: Double, baseline: Pair<Double, Double>): Double {
        val (mean, sd) = baseline
        val delta = rhr - mean
        return clip(100.0 - delta / swc(sd, 1.5) * 15.0)
    }

    /** HRV: 50 عند خط أساسك، وكل SWC فوقه +20، وتحته −20. */
    fun hrvScore(hrv: Double, baseline: Pair<Double, Double>): Double {
        val (mean, sd) = baseline
        val z = (hrv - mean) / swc(sd, 1.0)
        return clip(50.0 + z * 20.0)
    }

    /** مؤشر Hooper: مجموع 4 بنود من 1 لـ7 = 4..28، والرقم الأعلى معناه أسوأ. */
    fun hooperIndex(fatigue: Double?, stress: Double?, soreness: Double?, sleepQuality: Double?): Double? {
        val items = listOf(fatigue, stress, soreness, sleepQuality).filterNotNull()
        if (items.isEmpty()) return null
        // لو ناقص بند، بنحوّل المتوسط لمقياس 4 بنود ونقول في الشاشة إنه جزئي
        return items.average() * 4.0
    }

    /** جلسة واحدة: TRIMP (Banister 1991) من النبض، أو sRPE (Foster 2001) لو النبض مش موجود. */
    fun trimp(minutes: Double, avgHr: Double?, restHr: Double?): Double? {
        if (avgHr == null || restHr == null || minutes <= 0.0) return null
        val reserve = HR_MAX - restHr
        if (reserve <= 1.0) return null
        val hrr = ((avgHr - restHr) / reserve).coerceIn(0.3, 1.0)
        return minutes * hrr * 0.64 * exp(1.92 * hrr)
    }

    fun srpe(minutes: Double?, rpe: Double?): Double? {
        if (minutes == null || rpe == null || minutes <= 0.0 || rpe <= 0.0) return null
        return minutes * rpe
    }

    /** نسبة الحمل الحاد للمزمن (ACWR): آخر 7 أيام ÷ متوسط الأسبوع في آخر 28 يوم. */
    fun acwr(acute: Double, chronic: Double): Double? = if (chronic > 0.0) acute / chronic else null

    fun compute(i: In): Out {
        val missing = ArrayList<String>()

        // ---------------------------------------------------------------- النوم
        // احتياج النوم احتياج يوم كامل، فدرجة المدة بتتحسب على إجمالي يوم النوم: نوم الليل + القيلولة
        val dayHours = i.sleepHours?.let { it + (i.napHours ?: 0.0) }
        val duration = dayHours?.let { sleepDurationScore(it) }
        val debt = sleepDebt(i.sleepNights)
        val debtScore = debt?.let { sleepDebtScore(it) }
        // كفاءة النوم من غير كتلة نوم معروفة مالهاش معنى، فمش بتدي درجة لوحدها
        val effScore = if (dayHours == null) null else i.sleepEfficiency?.let { efficiencyScore(it) }
        val sleep = mix(duration to 0.50, debtScore to 0.30, effScore to 0.20)
        if (duration == null) missing.add("ساعات النوم")
        if (debt == null) missing.add("سجل أيام النوم")

        // ---------------------------------------------------- نبض الراحة و HRV
        val rhrBase = stats(i.rhrHistory)
        val rhrPart = if (i.rhr != null && rhrBase != null) rhrScore(i.rhr, rhrBase) else null
        if (i.rhr == null) missing.add("نبض الراحة") else if (rhrBase == null) missing.add("سجل 28 يوم لنبض الراحة")
        val hrvBase = stats(i.hrvHistory)
        val hrvPart = if (i.hrv != null && hrvBase != null) hrvScore(i.hrv, hrvBase) else null
        // HRV مش بيتحسب لو مفيش سجل — وبيتعرض "غير متاح" ومش بيتوزن بصفر
        if (i.hrv == null) missing.add("HRV") else if (hrvBase == null) missing.add("سجل 28 يوم لـ HRV")

        // ------------------------------------------------------------- الإحساس
        val hooper = hooperIndex(i.fatigue, i.stress, i.soreness, i.sleepQuality)
        val wellness = hooper?.let { clip((28.0 - it) / 24.0 * 100.0) }
        if (i.fatigue == null || i.stress == null || i.soreness == null || i.sleepQuality == null) missing.add("Hooper (تعب/إجهاد/آلام/جودة نوم)")

        // -------------------------------------------------------- الحمل التدريبي
        val recent = i.sessions.filter { it.daysAgo in 0..27 }
        var trimpMin = 0.0
        var srpeMin = 0.0
        var trimp7 = 0.0
        var trimp28 = 0.0
        var srpe7 = 0.0
        var srpe28 = 0.0
        var excluded = 0
        for (s in recent) {
            val mins = s.minutes ?: 0.0
            val t = trimp(mins, s.avgHr, i.rhr)
            val r = srpe(s.minutes, s.rpe)
            if (t != null) {
                trimpMin += mins; trimp28 += t
                if (s.daysAgo <= 6) trimp7 += t
            }
            if (r != null) {
                srpeMin += mins; srpe28 += r
                if (s.daysAgo <= 6) srpe7 += r
            }
            if (t == null && r == null) excluded++
        }
        val useTrimp = trimpMin >= srpeMin && trimpMin > 0.0
        val useSrpe = !useTrimp && srpeMin > 0.0
        val acute = if (useTrimp) trimp7 else if (useSrpe) srpe7 else 0.0
        val total28 = if (useTrimp) trimp28 else if (useSrpe) srpe28 else 0.0
        val chronic = if (total28 > 0.0) total28 / 4.0 else 0.0
        val ratio = acwr(acute, chronic)
        val loadMethod = if (useTrimp) "TRIMP (Banister)" else if (useSrpe) "sRPE (Foster)" else ""
        if (ratio == null) missing.add("جلسات تمرين مسجّلة")

        // ------------------------------------------------------- الطاقة المتاحة
        val recovery = mix(sleep to 0.40, rhrPart to 0.20, hrvPart to 0.20, wellness to 0.20)
        val feel = i.energyFeel?.let { clip((it - 1.0) / 9.0 * 100.0) }
            ?: i.fatigue?.let { clip((7.0 - it) / 6.0 * 100.0) }
        val hoursAwake = (i.minutesAwake / 60.0).coerceAtLeast(0.0)
        val awake = clip(100.0 - max(0.0, hoursAwake - 3.0) * 5.0)
        val todayLoad = recent.filter { it.daysAgo == 0 }
            .mapNotNull { if (useTrimp) trimp(it.minutes ?: 0.0, it.avgHr, i.rhr) else srpe(it.minutes, it.rpe) }
            .sum()
        val dailyChronic = if (chronic > 0.0) chronic / 7.0 else 0.0
        val movementPenalty = if (dailyChronic > 0.0) clip(todayLoad / dailyChronic * 20.0, 0.0, 40.0) else 0.0
        if (feel == null) missing.add("إحساسك بالطاقة")
        val available = if (recovery == null && feel == null) null else mix(
            recovery to 0.50, feel to 0.25, awake to 0.15, (100.0 - movementPenalty) to 0.10
        )

        // ------------------------------------------------ استشفاء المجموعات والعضلات
        val groupWindows = listOf("upper" to 48.0, "push" to 48.0, "pull" to 48.0, "lower" to 72.0, "legs" to 72.0)
        val groupLabels = mapOf(
            "upper" to "الجزء العلوي", "push" to "دفع", "pull" to "سحب",
            "lower" to "الرجل", "legs" to "الرجل"
        )
        val groups = ArrayList<GroupRecovery>()
        for ((key, window) in groupWindows) {
            val last = i.sessions.filter { it.group == key }.minByOrNull { it.hoursAgo } ?: continue
            val factor = last.minutes?.let { (it / 60.0).coerceIn(0.7, 1.6) } ?: 1.0
            val hours = last.hoursAgo.coerceAtLeast(0.0)
            val pct = clip(hours / (window * factor) * 100.0)
            groups.add(GroupRecovery(key, groupLabels[key] ?: key, hours, pct.roundToInt(), pct >= 85.0))
        }
        fun familyKeys(family: String) = if (family == "upper") listOf("upper", "push", "pull") else listOf("lower", "legs")
        fun familyReady(family: String): Boolean? {
            val found = groups.filter { it.key in familyKeys(family) }
            if (found.isEmpty()) return null
            return found.all { it.ready }
        }
        fun familyRecovery(family: String): Int? {
            val found = groups.filter { it.key in familyKeys(family) }
            if (found.isEmpty()) return null
            return found.minOf { it.recovery }
        }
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
                val pct = clip(hours / (window * factor) * 100.0)
                val state = when {
                    pct >= 85.0 -> "ready"
                    pct >= 40.0 -> "recovering"
                    else -> "not"
                }
                ZoneRecovery(key, label, hours, pct.roundToInt(), state)
            }
        }

        // -------------------------------------------------------------- التوصية
        val recR = recovery?.roundToInt() ?: -1
        val acwrR = ratio
        val strained = (i.soreness ?: 0.0) >= 6.0 || (acwrR ?: 0.0) >= 1.5
        var (rec, why) = when {
            i.pain == "joint" -> "راحة" to "عندك ألم حاد أو في المفاصل. لو استمر اكشف عند طبيب."
            recR < 0 -> "مشي خفيف" to "مفيش بيانات تعافي كفاية. سجّل نومك وإحساسك."
            recR < 35 -> "راحة" to "التعافي ضعيف النهارده."
            recR < 50 -> "إطالات واستشفاء" to "التعافي أقل من المطلوب للتمرين."
            i.sleepHours != null && i.sleepHours < 6.0 ->
                "مشي خفيف" to "نمت أقل من 6 ساعات. النهارده مش يوم مقاومة."
            acwrR != null && acwrR > 1.5 -> "إطالات واستشفاء" to "حمل الأسبوع أعلى من متوسطك بـ" + fmt((acwrR - 1) * 100.0) + "%."
            recR < 65 || strained -> "مشي خفيف" to "تعافي متوسط أو آلام أو حمل مرتفع."
            recR >= 78 && (acwrR == null || acwrR in 0.8..1.3) && i.pain == "none" ->
                "تمارين مقاومة ثقيلة" to "التعافي كويس وحملك في المدى الآمن."
            else -> "تمارين مقاومة متوسطة" to "تعافيك كويس، من غير ما توصل للفشل العضلي."
        }
        var focus = ""
        if (rec.startsWith("تمارين")) {
            val upReady = familyReady("upper")
            val loReady = familyReady("lower")
            val upPct = familyRecovery("upper")
            val loPct = familyRecovery("lower")
            if (upReady == null && loReady == null) {
                focus = ""
            } else if (upReady == true || loReady == true) {
                focus = when {
                    upReady == true && loReady == true -> if ((loPct ?: 0) > (upPct ?: 0)) " (سفلي)" else " (علوي)"
                    upReady == true -> " (علوي)"
                    else -> " (سفلي)"
                }
                why += if (focus == " (سفلي)") " الرجل استشفت ${loPct ?: 0}%." else " الجزء العلوي استشفى ${upPct ?: 0}%."
            } else {
                rec = "إطالات واستشفاء"
                why = "مجموعاتك لسه بتستشفى (" + groups.joinToString(" · ") { it.label + " " + it.recovery + "%" } +
                    "). المقاومة بتبدأ عند 85%."
            }
        }

        // ------------------------------------------------------------ منحنى اليوم
        val hours = hoursAwake.toInt().coerceIn(1, 18)
        val chart = if (available == null) emptyList()
        else (0..hours).map { clip(available + (hours - it) * 2.5).roundToInt() }

        // -------------------------------------------------------- قائمة المؤشرات
        val indicators = ArrayList<Indicator>()
        fun pct(v: Double?) = if (v == null) -1 else v.roundToInt()

        indicators.add(
            Indicator(
                key = "available", title = "الطاقة المتاحة الآن",
                question = "طاقتي دلوقتي كام من 100، بناءً على تعافيّ وإحساسي ووقت اليقظة وحركتي؟",
                value = pct(available), display = fmt(available), unit = "من 100",
                formula = "0.50×التعافي + 0.25×إحساسك بالطاقة + 0.15×اليقظة (100 − 5 لكل ساعة بعد أول 3) + 0.10×(100 − خصم حركة النهارده)",
                reference = "تركيب من مبادئ مراقبة الحمل والتعافي (Banister 1991؛ Hooper & Mackinnon 1995؛ Plews 2013). الأوزان قرار تصميمي، مش معادلة منشورة.",
                inputs = listOf(
                    Item("التعافي", fmt(recovery), if (recovery == null) "none" else "derived"),
                    Item("إحساسك بالطاقة", fmt(i.energyFeel), if (i.energyFeel == null) "none" else "manual"),
                    Item("ساعات اليقظة", fmt(hoursAwake, 1), "derived"),
                    Item("حمل النهارده", if (todayLoad > 0.0) fmt(todayLoad) else "غير متاح", if (todayLoad > 0.0) "derived" else "none")
                ),
                missing = listOfNotNull(
                    if (recovery == null) "التعافي" else null,
                    if (i.energyFeel == null) "إحساسك بالطاقة" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "recovery", title = "التعافي",
                question = "جسمي استشفى كفاية من اللي عملته الفترة اللي فاتت؟",
                value = pct(recovery), display = fmt(recovery), unit = "من 100",
                formula = "0.40×درجة النوم + 0.20×نبض الراحة مقابل خط أساسك + 0.20×HRV مقابل خط أساسك + 0.20×Hooper",
                reference = "Plews et al. 2013 (خط الأساس الفردي وأقل تغيّر معتبر 0.5×SD)؛ Hooper & Mackinnon 1995 (Hooper Index)؛ AASM/SRS 2015 للنوم.",
                inputs = listOf(
                    Item("درجة النوم", fmt(sleep), if (sleep == null) "none" else "derived"),
                    Item("نبض الراحة", fmt(i.rhr), if (i.rhr == null) "none" else "measured"),
                    Item("خط أساس نبض الراحة", fmt(rhrBase?.first), if (rhrBase == null) "none" else "derived"),
                    Item("HRV", fmt(i.hrv), if (i.hrv == null) "none" else "measured"),
                    Item("خط أساس HRV", fmt(hrvBase?.first), if (hrvBase == null) "none" else "derived"),
                    Item("Hooper", if (hooper == null) "غير متاح" else fmt(hooper) + " من 28", if (hooper == null) "none" else "manual")
                ),
                missing = listOfNotNull(
                    if (sleep == null) "درجة النوم" else null,
                    if (rhrPart == null) "نبض الراحة مقابل خط الأساس" else null,
                    if (hrvPart == null) "HRV مقابل خط الأساس" else null,
                    if (wellness == null) "Hooper" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "sleep", title = "النوم",
                question = "نومي كفاية لاحتياجي اليومي (نوم + قيلولة)، ولا في نقص متراكم خلال الأسبوع؟",
                value = pct(sleep), display = fmt(sleep), unit = "من 100",
                formula = "0.50×المدة مقابل 7–9 ساعات (إجمالي يوم النوم = نوم الليل + القيلولة) + 0.30×نقص النوم خلال الأسبوع (آخر 7 أيام نوم، 8 ساعات/يوم) + 0.20×كفاءة النوم",
                reference = "Watson et al. 2015 (AASM/SRS: 7 ساعات فأكثر لكل 24 ساعة للبالغين، فالقيلولة بتتحسب في نفس الاحتياج)؛ Van Dongen et al. 2003 (تراكم قلة النوم)؛ كفاءة النوم من مراحل جلسة Health Connect. نافذة النقص: آخر 7 أيام نوم، واليوم يبدأ 6 المسا.",
                inputs = listOf(
                    Item("ساعات النوم (كتلة الليل)", fmt(i.sleepHours, 1), if (i.sleepHours == null) "none" else "measured"),
                    Item("إجمالي يوم النوم (نوم + قيلولة)", fmt(dayHours, 1), if (dayHours == null) "none" else "derived"),
                    Item("نقص النوم خلال الأسبوع", if (debt == null) "غير متاح" else fmt(debt, 1) + " ساعة", if (debt == null) "none" else "derived"),
                    Item("نافذة الحساب", "آخر 7 أيام نوم، واليوم يبدأ 6 المسا", "derived"),
                    Item("ليالي في السجل", i.sleepNights.size.toString(), if (i.sleepNights.isEmpty()) "none" else "measured"),
                    Item("وقت في السرير", i.sleepInBed?.let { fmt(it, 1) + " ساعة" } ?: "غير متاح", if (i.sleepInBed == null) "none" else "measured"),
                    Item("جلسات الليلة", if (i.sleepSessions > 0) i.sleepSessions.toString() else "غير متاح", if (i.sleepSessions > 0) "measured" else "none"),
                    Item("قيلولة في نفس يوم النوم", i.napHours?.let { fmt(it, 1) + " ساعة" } ?: "مفيش", "measured"),
                    Item("كفاءة النوم", i.sleepEfficiency?.let { fmt(it * 100.0) + "%" } ?: "غير متاح", if (i.sleepEfficiency == null) "none" else "measured")
                ),
                missing = listOfNotNull(
                    if (duration == null) "ساعات النوم" else null,
                    if (debt == null) "سجل الليالي" else null,
                    if (effScore == null) "كفاءة النوم" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "load", title = "الحمل التدريبي",
                question = "حمل تمريني في آخر 7 أيام مقارنة بمتوسط الأسبوع في آخر 28 يوم (ACWR)؟",
                value = if (ratio == null) -1 else clip(ratio * 50.0).roundToInt(),
                display = if (ratio == null) "غير متاح" else fmt(ratio, 2),
                unit = if (ratio == null) "" else "ACWR",
                formula = if (useTrimp)
                    "TRIMP = دقائق × HRr × 0.64 × e^(1.92×HRr)، حيث HRr = (متوسط نبض الجلسة − نبض الراحة) ÷ (أقصى نبض − نبض الراحة). ACWR = مجموع 7 أيام ÷ (مجموع 28 يوم ÷ 4)"
                else "sRPE = RPE × الدقائق لكل جلسة. ACWR = مجموع 7 أيام ÷ (مجموع 28 يوم ÷ 4)",
                reference = "Banister 1991 (TRIMP)؛ Tanaka et al. 2001 (أقصى نبض = 208 − 0.7×العمر)؛ Foster et al. 2001 (sRPE)؛ Gabbett 2016 (ACWR: 0.8–1.3 هو المدى الآمن).",
                inputs = listOf(
                    Item("طريقة الحساب", if (loadMethod.isEmpty()) "غير متاح" else loadMethod, if (loadMethod.isEmpty()) "none" else "derived"),
                    Item("حمل 7 أيام", if (acute > 0.0) fmt(acute) + " وحدة" else "غير متاح", if (acute > 0.0) "derived" else "none"),
                    Item("متوسط الأسبوع (28 يوم)", if (chronic > 0.0) fmt(chronic) + " وحدة" else "غير متاح", if (chronic > 0.0) "derived" else "none"),
                    Item("جلسات في النافذة", recent.size.toString(), "measured"),
                    Item("جلسات من غير نبض أو RPE", excluded.toString(), if (excluded > 0) "none" else "measured"),
                    Item("نبض الراحة (لـ TRIMP)", fmt(i.rhr), if (i.rhr == null) "none" else "measured")
                ),
                missing = listOfNotNull(
                    if (ratio == null) "جلسات بنبض مسجّل أو RPE" else null,
                    if (excluded > 0) "$excluded جلسة من غير بيانات شدة" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "wellness", title = "الإحساس الذاتي (Hooper)",
                question = "تعبك وإجهادك وآلامك وجودة نومك النهارده؟",
                value = pct(wellness), display = fmt(wellness), unit = "من 100",
                formula = "Hooper = تعب + إجهاد + آلام عضلات + جودة نوم (كل بند 1–7، المجموع 4–28). الدرجة = (28 − المجموع) ÷ 24 × 100",
                reference = "Hooper & Mackinnon 1995 (Hooper Index) — مقياس منشور لمراقبة الإجهاد والاستشفاء.",
                inputs = listOf(
                    Item("التعب", fmt(i.fatigue), if (i.fatigue == null) "none" else "manual"),
                    Item("الإجهاد", fmt(i.stress), if (i.stress == null) "none" else "manual"),
                    Item("آلام العضلات", fmt(i.soreness), if (i.soreness == null) "none" else "manual"),
                    Item("جودة النوم", fmt(i.sleepQuality), if (i.sleepQuality == null) "none" else "manual"),
                    Item("مجموع Hooper", if (hooper == null) "غير متاح" else fmt(hooper) + " من 28", if (hooper == null) "none" else "manual")
                ),
                missing = listOfNotNull(
                    if (i.fatigue == null) "التعب" else null,
                    if (i.stress == null) "الإجهاد" else null,
                    if (i.soreness == null) "آلام العضلات" else null,
                    if (i.sleepQuality == null) "جودة النوم" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "hrv", title = "HRV",
                question = "تغيّر نبضك بين الضربات مقابل خط أساسك — مؤشر على توازن الجهاز العصبي؟",
                value = pct(hrvPart), display = if (i.hrv == null) "غير متاح" else fmt(i.hrv) + " ms", unit = "RMSSD",
                formula = "الدرجة = 50 + 20×(HRV − متوسطك) ÷ (0.5×الانحراف المعياري لمتوسطك)",
                reference = "Plews et al. 2013 (خط أساس فردي و SWC = 0.5×SD). لو Samsung Health مش بيكتب HRV في Health Connect، المؤشر بيفضل غير متاح ومش بيدخل في التعافي.",
                inputs = listOf(
                    Item("HRV النهارده", fmt(i.hrv), if (i.hrv == null) "none" else "measured"),
                    Item("متوسط 28 يوم", fmt(hrvBase?.first), if (hrvBase == null) "none" else "derived"),
                    Item("عدد القراءات", i.hrvHistory.size.toString(), if (i.hrvHistory.isEmpty()) "none" else "measured")
                ),
                missing = listOfNotNull(
                    if (i.hrv == null) "قراءة HRV" else null,
                    if (i.hrv != null && hrvBase == null) "سجل 28 يوم" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "rhr", title = "نبض الراحة",
                question = "نبضك وقت الراحة النهارده أعلى ولا أقل من خط أساسك؟",
                value = pct(rhrPart), display = if (i.rhr == null) "غير متاح" else fmt(i.rhr) + " bpm", unit = "bpm",
                formula = "الدرجة = 100 − 15×(نبض النهارده − متوسطك) ÷ (0.5×الانحراف المعياري لمتوسطك، بأرضية 1.5 نبضة)",
                reference = "Plews et al. 2013 (مقارنة الفرد بنفسه، مش بأرقام السكان)؛ خط الأساس = آخر 28 قراءة يومية.",
                inputs = listOf(
                    Item("نبض الراحة النهارده", fmt(i.rhr), if (i.rhr == null) "none" else "measured"),
                    Item("متوسط 28 يوم", fmt(rhrBase?.first), if (rhrBase == null) "none" else "derived"),
                    Item("عدد القراءات", i.rhrHistory.size.toString(), if (i.rhrHistory.isEmpty()) "none" else "measured")
                ),
                missing = listOfNotNull(
                    if (i.rhr == null) "قراءة نبض الراحة" else null,
                    if (i.rhr != null && rhrBase == null) "سجل 28 يوم" else null
                )
            )
        )
        indicators.add(
            Indicator(
                key = "movement", title = "الحركة النهارده",
                question = "مشيت واتحركت قد إيه النهارده؟",
                value = i.steps?.let { clip(it / 100.0).roundToInt() } ?: -1,
                display = if (i.steps == null) "غير متاح" else fmt(i.steps) + " خطوة",
                unit = "خطوة",
                formula = "خطوات اليوم من Health Connect + دقائق التمارين المسجّلة. الشريط بيمثل 10000 خطوة = 100.",
                reference = "الخطوات اليومية مؤشر نشاط عام (WHO 2020: 150 دقيقة نشاط أسبوعيًا)، والرقم مش درجة صحة.",
                inputs = listOf(
                    Item("الخطوات", fmt(i.steps), if (i.steps == null) "none" else "measured"),
                    Item("المسافة", i.distanceKm?.let { fmt(it, 1) + " كم" } ?: "غير متاح", if (i.distanceKm == null) "none" else "measured"),
                    Item("دقائق تمارين", fmt(i.exerciseMinutes), if (i.exerciseMinutes == null) "none" else "measured")
                ),
                missing = listOfNotNull(if (i.steps == null) "الخطوات" else null)
            )
        )

        return Out(
            available = available?.roundToInt() ?: -1,
            recovery = recovery?.roundToInt() ?: -1,
            sleepScore = sleep?.roundToInt() ?: -1,
            load = if (ratio == null) -1 else clip(ratio * 50.0).roundToInt(),
            wellness = wellness?.roundToInt() ?: -1,
            hooper = hooper?.roundToInt() ?: -1,
            acwr = ratio ?: -1.0,
            acuteUnits = acute,
            chronicUnits = chronic,
            sleepHours = i.sleepHours,
            sleepDebt = debt,
            sleepSessions = i.sleepSessions,
            sleepInBed = i.sleepInBed,
            napHours = i.napHours,
            steps = i.steps,
            hrv = i.hrv,
            hrvBaseline = hrvBase?.first,
            rhr = i.rhr,
            rhrBaseline = rhrBase?.first,
            rec = rec + focus,
            why = why,
            indicators = indicators,
            groups = groups,
            zones = zones,
            chart = chart,
            chartStartHour = ((i.hourNow.toInt() - hours) + 24) % 24,
            missing = missing.distinct()
        )
    }
}
