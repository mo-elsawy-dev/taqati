package com.mo.taqati

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** حالات Mo: قلة نوم مع تغذية جيدة، نوم جيد بعد تمرين شديد، يوم قليل الحركة، وأكل زيادة. */
class EnergyEngineTest {

    private fun base() = EnergyEngine.In(
        sleepHours = 7.0,
        hrv = 58.0, hrvBaseline = 60.0, rhr = 59.0, rhrBaseline = 58.0,
        steps = 4000.0, activeKcal = 180.0, exerciseMinutes = 0.0,
        kcalIn = 1600.0, kcalInSource = "manual", proteinG = 100.0, carbsG = 160.0, fatG = 55.0,
        waterL = 1.2, minutesSinceMeal = 240.0,
        weightKg = 88.0, weightSource = "manual",
        stress = 5.0, energyFeel = 6.0, fatigue = 4.0, soreness = 2.0,
        minutesAwake = 300.0, hourNow = 12.0
    )

    @Test
    fun shortSleepWithGoodFoodIsNotZeroAndNotResistance() {
        val o = EnergyEngine.compute(
            base().copy(
                sleepHours = 4.5, sleepQualityManual = 6.0,
                kcalIn = 1400.0, proteinG = 70.0, carbsG = 130.0, fatG = 35.0, waterL = 2.0,
                minutesSinceMeal = 120.0, energyFeel = 5.0, fatigue = 5.0
            )
        )
        assertTrue("الطاقة المتاحة لازم تفضل فوق 30 مع 4.5 ساعة نوم: ${o.available}", o.available >= 30)
        assertTrue("الوقود عالي: ${o.fuel}", o.fuel >= 75)
        assertTrue("قلة النوم لازم تخفض التعافي: ${o.recovery}", o.recovery < 65)
        assertTrue("ممنوع مقاومة مع 4.5 ساعة نوم: ${o.rec}",
            o.rec != "تمارين مقاومة ثقيلة" && o.rec != "تمارين مقاومة متوسطة")
    }

    @Test
    fun goodSleepAfterHardSessionRaisesLoadAndBlocksHeavyWork() {
        val o = EnergyEngine.compute(
            base().copy(
                sleepHours = 8.2, sleepQualityManual = 8.5,
                hrv = 45.0, rhr = 68.0,
                steps = 14000.0, activeKcal = 900.0, exerciseMinutes = 70.0,
                vigorousMinutes = 40.0, moderateMinutes = 30.0,
                load48 = 180.0, load72 = 160.0, soreness = 7.0
            )
        )
        assertTrue("الحمل لازم يكون عالي: ${o.load}", o.load >= 60)
        assertTrue("التعافي لازم يتأثر بضرب النبض و HRV: ${o.recovery}", o.recovery < 70)
        assertNotEquals("تمارين مقاومة ثقيلة", o.rec)
        assertNotEquals("تمارين مقاومة متوسطة", o.rec)
    }

    @Test
    fun lowMovementDayDoesNotFakeRecoveryButAllowsTraining() {
        val o = EnergyEngine.compute(
            base().copy(
                sleepHours = 7.4, sleepQualityManual = 8.0,
                hrv = 62.0, rhr = 56.0,
                steps = 1200.0, activeKcal = 90.0, load48 = 40.0, load72 = 35.0,
                energyFeel = 7.0, fatigue = 3.0
            )
        )
        assertTrue("قلة الحركة مش تعافٍ: التعافي جاي من النوم/HRV/النبض: ${o.recovery}", o.recovery in 60..95)
        assertTrue("الحمل منخفض: ${o.load}", o.load < 45)
        assertEquals("تمارين مقاومة ثقيلة", o.rec)
    }

    @Test
    fun missingSleepIsUnavailableNotZero() {
        val o = EnergyEngine.compute(base().copy(sleepHours = null, sleepQualityManual = null))
        assertTrue("بدون بيانات نوم الطاقة مش صفر: ${o.available}", o.available >= 35)
        assertTrue("التعافي يتحسب من الباقي: ${o.recovery}", o.recovery > 0)
        assertTrue("الثقة لازم تقل: ${o.confidence}", o.confidence < 100)
        assertTrue("لازم يقول إن النوم ناقص: ${o.missingKeys}", o.missingKeys.contains("النوم"))
    }

    @Test
    fun noDataAtAllReportsUnavailableScores() {
        val o = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertEquals(-1, o.recovery)
        assertEquals(-1, o.fuel)
        assertEquals(-1, o.load)
        assertEquals(-1, o.available)
        assertEquals(0, o.confidence)
        assertTrue("من غير أي بيانات لازم توصية آمنة: ${o.rec}", o.rec == "مشي خفيف")
    }

    @Test
    fun highFuelNeverOverridesPoorRecovery() {
        val o = EnergyEngine.compute(
            base().copy(
                sleepHours = 3.0, sleepQualityManual = 2.0,
                hrv = 32.0, rhr = 72.0, fatigue = 9.0, soreness = 8.0, stress = 9.0,
                kcalIn = 1200.0, proteinG = 100.0, carbsG = 120.0, fatG = 40.0, waterL = 2.0,
                minutesSinceMeal = 60.0
            )
        )
        assertTrue("الوقود عالي: ${o.fuel}", o.fuel >= 75)
        assertTrue("التعافي منخفض: ${o.recovery}", o.recovery < 40)
        assertTrue("الوقود مش بيفتح مقاومة: ${o.rec}", o.rec == "راحة")
    }

    @Test
    fun burnedCaloriesAreMeasuredOrMarkedAsEstimate() {
        val measured = EnergyEngine.compute(base().copy(totalKcalOut = 2400.0))
        assertEquals("measured", measured.kcalOutSource)
        assertEquals(2400.0, measured.kcalOut!!, 0.01)

        val estimated = EnergyEngine.compute(base().copy(totalKcalOut = null))
        assertEquals("estimate", estimated.kcalOutSource)
        assertTrue("البديل لازم يكون أكبر من الصفر", (estimated.kcalOut ?: 0.0) > 0.0)
        assertNotEquals(2400.0, estimated.kcalOut!!, 0.01)
        // التقدير = BMR × 1.2 + السعرات النشطة
        val bmr = 10.0 * 88.0 + 6.25 * EnergyEngine.HEIGHT_CM - 5.0 * EnergyEngine.AGE + 5.0
        assertEquals(bmr * 1.2 + 180.0, estimated.kcalOut!!, 0.01)

        val nothing = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertEquals("none", nothing.kcalOutSource)
        assertEquals(null, nothing.kcalOut)
    }

    @Test
    fun overeatingCostsPoints() {
        val normal = EnergyEngine.compute(base().copy(kcalIn = 1600.0))
        val over = EnergyEngine.compute(base().copy(kcalIn = 3600.0, proteinG = 180.0, carbsG = 420.0, fatG = 120.0))
        assertTrue("الأكل الزيادة لازم ينزل بالوقود: عادي ${normal.fuel} · زيادة ${over.fuel}",
            over.fuel <= normal.fuel - 10)
        assertTrue("سقف الوقود مع 3600 سعرة: ${over.fuel}", over.fuel <= 70)
    }

    @Test
    fun mealTimingMatters() {
        val fresh = EnergyEngine.compute(base().copy(minutesSinceMeal = 120.0))
        val stale = EnergyEngine.compute(base().copy(minutesSinceMeal = 600.0))
        assertTrue("توقيت الوجبة لازم يفرق: ${fresh.fuel} · ${stale.fuel}", stale.fuel <= fresh.fuel - 5)
    }

    @Test
    fun strainIsClippedEvenWithOldScaleHistory() {
        val o = EnergyEngine.compute(base().copy(load48 = 300.0, load72 = 250.0))
        assertTrue("الإجهاد لازم يفضل 0..100: ${o.strain}", o.strain in 0..100)
        assertTrue("والتعافي يتحسب من غير ما ينهار: ${o.recovery}", o.recovery >= 0)
    }

    @Test
    fun fuelNeedsCaloriesBeforeItCanScore() {
        val waterOnly = EnergyEngine.compute(
            base().copy(kcalIn = null, proteinG = null, carbsG = null, fatG = null, waterL = 1.5, minutesSinceMeal = 60.0)
        )
        assertEquals("مفيش سعرات يبقى مفيش درجة وقود: ${waterOnly.fuel}", -1, waterOnly.fuel)

        val proteinOnly = EnergyEngine.compute(
            base().copy(kcalIn = null, proteinG = 200.0, carbsG = null, fatG = null, waterL = null, minutesSinceMeal = null)
        )
        assertEquals("بروتين لوحده مش وقود: ${proteinOnly.fuel}", -1, proteinOnly.fuel)
    }

    @Test
    fun maxHrComesFromAge() {
        assertEquals(176.0, EnergyEngine.MAX_HR, 0.001)
    }

    // ---------------------------------------------------------------- v5.0

    @Test
    fun readinessIsSeparateFromRecoveryAndAnswersTrainingCapacity() {
        val o = EnergyEngine.compute(base())
        assertTrue("الاستعداد لازم يكون رقم موجود: ${o.readiness}", o.readiness in 0..100)
        assertTrue("الاستعداد مش نسخة من التعافي", o.readiness != o.recovery)
        assertTrue("الاستعداد ليه أجزاء معلنة: ${o.readinessParts.size}", o.readinessParts.size == 5)
        assertTrue("أجزاء الاستعداد ليها مصدر",
            o.readinessParts.all { it.source == "measured" || it.source == "manual" || it.source == "estimate" || it.source == "none" })

        val nothing = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertEquals("من غير بيانات مفيش استعداد", -1, nothing.readiness)
    }

    @Test
    fun accumulatedLoadHitsReadinessHarderThanRecovery() {
        val low = EnergyEngine.compute(
            base().copy(steps = 1200.0, activeKcal = 90.0, load48 = 40.0, load72 = 35.0)
        )
        val high = EnergyEngine.compute(
            base().copy(
                steps = 14000.0, activeKcal = 900.0, exerciseMinutes = 70.0,
                vigorousMinutes = 40.0, moderateMinutes = 30.0, load48 = 180.0, load72 = 160.0
            )
        )
        assertTrue("يوم بحمل عالي الاستعداد أقل: ${low.readiness} · ${high.readiness}", high.readiness < low.readiness)
        assertTrue(
            "الحمل التراكمي لازم يفرق في الاستعداد أكتر من التعافي: " +
                "استعداد ${low.readiness}->${high.readiness} · تعافي ${low.recovery}->${high.recovery}",
            (low.readiness - high.readiness) > (low.recovery - high.recovery)
        )
    }

    @Test
    fun muscleGroupsComeFromLoggedSessionsWithHoursSince() {
        val o = EnergyEngine.compute(
            base().copy(
                sessions = listOf(
                    EnergyEngine.Session("upper", 50.0, 60.0),
                    EnergyEngine.Session("lower", 5.0, 70.0)
                )
            )
        )
        val upper = o.groups.firstOrNull { it.key == "upper" }
        val lower = o.groups.firstOrNull { it.key == "lower" }
        assertTrue("العلوي لازم يكون مسجّل", upper != null)
        assertTrue("الرجل لازم تكون مسجّلة", lower != null)
        assertEquals(50.0, upper!!.hoursSince, 0.01)
        assertEquals(5.0, lower!!.hoursSince, 0.01)
        assertTrue("العلوي استشفى بعد 50 ساعة: ${upper.recovery}", upper.ready)
        assertTrue("الرجل لسه بعد 5 ساعات: ${lower.recovery}", !lower.ready)
    }

    @Test
    fun recommendationPicksTheRecoveredGroupInsteadOfAlternating() {
        val o = EnergyEngine.compute(
            base().copy(
                sessions = listOf(
                    EnergyEngine.Session("upper", 50.0, 60.0),
                    EnergyEngine.Session("lower", 5.0, 70.0)
                )
            )
        )
        assertEquals("تمارين مقاومة ثقيلة (علوي)", o.rec)
    }

    @Test
    fun noRecoveredGroupBlocksResistanceTraining() {
        val o = EnergyEngine.compute(
            base().copy(sessions = listOf(EnergyEngine.Session("lower", 5.0, 70.0)))
        )
        assertEquals("إطالات واستشفاء", o.rec)
        assertTrue("لازم يقول إن المجموعة لسه بتستشفى: ${o.why}", o.why.contains("85%"))
    }

    @Test
    fun withoutLoggedSessionsTheOldFocusRuleStands() {
        val o = EnergyEngine.compute(base().copy(lastStrength = "upper"))
        assertEquals("تمارين مقاومة ثقيلة (سفلي)", o.rec)
    }

    @Test
    fun predictionStartsAtTheCurrentScoreAndStaysInRange() {
        val o = EnergyEngine.compute(base())
        assertEquals("التوقع 5 ساعات", 5, o.predict.size)
        assertEquals("التوقع بيبدأ من الرقم الحالي", o.available, o.predict[0])
        assertTrue("التوقع داخل 0..100", o.predict.all { it in 0..100 })
        for (i in 1 until o.predict.size) {
            assertTrue("التوقع بينزل مع الوقت: ${o.predict}", o.predict[i] <= o.predict[i - 1])
        }
        assertEquals("بداية التوقع عند الساعة الحالية", 12, o.predictStartHour)

        val nothing = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertTrue("من غير طاقة متاحة مفيش توقع", nothing.predict.isEmpty())
    }

    // ---------------------------------------------------------------- v6.0

    @Test
    fun bodyMapZonesComeFromLoggedSessions() {
        val o = EnergyEngine.compute(
            base().copy(
                sessions = listOf(
                    EnergyEngine.Session("upper", 50.0, 60.0),
                    EnergyEngine.Session("lower", 5.0, 70.0)
                )
            )
        )
        fun z(k: String) = o.zones.first { it.key == k }
        assertEquals("الصدر من جلسة علوي استشفى", "ready", z("chest").state)
        assertEquals("الكتف كذلك", "ready", z("shoulders").state)
        assertEquals("الذراع كذلك", "ready", z("arms").state)
        assertEquals("الفخذ الأمامي لسه بعد 5 ساعات", "not", z("quads").state)
        assertEquals("السمانة كذلك", "not", z("calves").state)
        assertEquals(50.0, z("chest").hoursSince!!, 0.01)
        assertEquals(9, o.zones.size)
    }

    @Test
    fun bodyMapZonesWithoutDataStayUnknown() {
        val o = EnergyEngine.compute(base().copy(sessions = listOf(EnergyEngine.Session("push", 50.0, 55.0))))
        fun z(k: String) = o.zones.first { it.key == k }
        assertEquals("الظهر مش من ضمن جلسة دفع، فمفيش بيانات", "unknown", z("back").state)
        assertEquals(-1, z("back").recovery)
        assertEquals(null, z("back").hoursSince)
        assertEquals("الفخذ الأمامي مش من ضمن جلسة دفع", "unknown", z("quads").state)
        assertEquals("الصدر من جلسة الدفع", "ready", z("chest").state)
    }

    @Test
    fun zoneRecoveryMovesThroughItsStates() {
        fun stateAt(h: Double) = EnergyEngine.compute(
            base().copy(sessions = listOf(EnergyEngine.Session("lower", h, 60.0)))
        ).zones.first { it.key == "quads" }.state
        assertEquals("لسه بعد 10 ساعات", "not", stateAt(10.0))
        assertEquals("بتستشفى بعد 35 ساعة", "recovering", stateAt(35.0))
        assertEquals("جاهزة بعد 65 ساعة", "ready", stateAt(65.0))
    }

    @Test
    fun exertionCeilingComesFromHisOwnRecentLoad() {
        val o = EnergyEngine.compute(base().copy(loadHistory = listOf(40.0, 60.0, 80.0)))
        assertEquals("السقف = متوسط 60 × 1.25 = 75", 75, o.exertionCeiling)
        assertEquals("المجهود هو حمل النهارده", o.load, o.exertion)

        val noHistory = EnergyEngine.compute(base())
        assertEquals("من غير سجل السقف 100", 100, noHistory.exertionCeiling)

        val lowHistory = EnergyEngine.compute(base().copy(loadHistory = listOf(10.0, 10.0, 10.0)))
        assertEquals("السقف مابينزلش تحت 60", 60, lowHistory.exertionCeiling)

        val highHistory = EnergyEngine.compute(base().copy(loadHistory = listOf(100.0, 100.0, 100.0)))
        assertEquals("السقف مابيعديش 100", 100, highHistory.exertionCeiling)
    }

    @Test
    fun sleepScoreIsAvailableOnlyWithSleepData() {
        val o = EnergyEngine.compute(base())
        assertTrue("النوم محسوب: ${o.sleepScore}", o.sleepScore in 0..100)
        val nothing = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertEquals(-1, nothing.sleepScore)
    }

    @Test
    fun formulaStaysInsideRange() {
        val o = EnergyEngine.compute(base())
        for (v in listOf(o.available, o.recovery, o.fuel, o.load, o.overall, o.strain)) {
            assertTrue("قيمة خارج المدى: $v", v in 0..100)
        }
        assertTrue("طول المنحنى: ${o.chart.size}", o.chart.size in 2..19)
        assertEquals(o.confidence, o.measured + (o.manual + o.estimate) / 2)
    }
}
