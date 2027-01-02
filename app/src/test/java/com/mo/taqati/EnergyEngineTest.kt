package com.mo.taqati

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اختبارات محرك 7.0: النماذج المنشورة، والبيانات الناقصة، وحدود الطاقة المتاحة.
 */
class EnergyEngineTest {

    private fun nights(h: Double, n: Int = 14) = List(n) { h }

    private fun base() = EnergyEngine.In(
        sleepHours = 8.0,
        sleepEfficiency = 0.92,
        sleepNights = nights(8.0),
        sleepQuality = 2.0,
        fatigue = 2.0,
        stress = 2.0,
        soreness = 2.0,
        energyFeel = 7.0,
        minutesAwake = 300.0,
        hourNow = 12.0
    )

    private fun EnergyEngine.Out.ind(key: String) = indicators.first { it.key == key }

    @Test
    fun goodNightAndCalmBodyScoreHigh() {
        val o = EnergyEngine.compute(base())
        assertTrue("درجة النوم: ${o.sleepScore}", o.sleepScore >= 90)
        assertTrue("التعافي: ${o.recovery}", o.recovery >= 70)
        assertTrue("الطاقة المتاحة: ${o.available}", o.available in 60..100)
    }

    @Test
    fun shortSleepLowersScoresButNeverZeroesEnergy() {
        val o = EnergyEngine.compute(base().copy(sleepHours = 4.5, sleepNights = nights(4.5)))
        assertTrue("النوم لازم ينزل: ${o.sleepScore}", o.sleepScore < 60)
        assertTrue("الطاقة مش صفر: ${o.available}", o.available >= 25)
        assertTrue("ممنوع مقاومة تقيلة: ${o.rec}", !o.rec.contains("ثقيلة"))
    }

    @Test
    fun sleepDebtAccumulatesOverSevenNights() {
        val o = EnergyEngine.compute(base().copy(sleepHours = 6.0, sleepNights = nights(6.0)))
        assertNotNull(o.sleepDebt)
        assertEquals("14 ليلة من 6 ساعات = نقص 14 ساعة (النافذة 7 ليالي)", 14.0, o.sleepDebt ?: -1.0, 0.001)
        assertTrue("درجة النوم بالنقص: ${o.sleepScore}", o.sleepScore < 70)
    }

    @Test
    fun sleepDebtWindowIsTheLastSevenNights() {
        val seven = EnergyEngine.sleepDebt(nights(6.0, 7))
        val fourteen = EnergyEngine.sleepDebt(nights(6.0, 14))
        assertEquals(14.0, seven ?: -1.0, 0.001)
        assertEquals("النافذة 7 ليالي حتى لو السجل 14", 14.0, fourteen ?: -1.0, 0.001)
    }

    @Test
    fun sleepDebtIsZeroWhenNightsMatchNeed() {
        val debt = EnergyEngine.sleepDebt(nights(8.0))
        assertEquals(0.0, debt ?: -1.0, 0.001)
    }

    @Test
    fun missingHrvIsUnavailableAndNotZero() {
        val o = EnergyEngine.compute(base().copy(hrv = null, hrvHistory = emptyList()))
        val hrv = o.ind("hrv")
        assertEquals(-1, hrv.value)
        assertEquals("غير متاح", hrv.display)
        assertTrue("التعافي لازم يتحسب من المتاح: ${o.recovery}", o.recovery >= 0)
        assertTrue(hrv.missing.isNotEmpty())
    }

    @Test
    fun hrvOnlyCountsWhenABaselineExists() {
        val noBase = EnergyEngine.compute(base().copy(hrv = 45.0, hrvHistory = listOf(45.0)))
        assertEquals(-1, noBase.ind("hrv").value)
        val withBase = EnergyEngine.compute(
            base().copy(hrv = 50.0, hrvHistory = listOf(40.0, 44.0, 46.0, 48.0, 50.0, 52.0, 54.0))
        )
        assertTrue("HRV فوق الأساس لازم يدي درجة: ${withBase.ind("hrv").value}", withBase.ind("hrv").value > 50)
    }

    @Test
    fun restingHeartRateIsComparedWithOwnBaseline() {
        val history = listOf(53.0, 54.0, 55.0, 56.0, 57.0).let { it + it + it + it + it + it }.take(28)
        val atBase = EnergyEngine.compute(base().copy(rhr = 55.0, rhrHistory = history))
        assertTrue("عند خط الأساس: ${atBase.ind("rhr").value}", atBase.ind("rhr").value >= 95)
        val high = EnergyEngine.compute(base().copy(rhr = 62.0, rhrHistory = history))
        assertTrue("نبض أعلى من الأساس لازم ينزل: ${high.ind("rhr").value}", high.ind("rhr").value < 60)
        assertTrue("التعافي لازم يتأثر: ${high.recovery} < ${atBase.recovery}", high.recovery < atBase.recovery)
    }

    @Test
    fun trainingLoadUsesTrimpAndComparesSevenToTwentyEightDays() {
        val heavy = (0..6).map { EnergyEngine.Session(daysAgo = it, hoursAgo = it * 24.0, minutes = 60.0, avgHr = 150.0) }
        val light = (7..27).map { EnergyEngine.Session(daysAgo = it, hoursAgo = it * 24.0, minutes = 60.0, avgHr = 110.0) }
        val o = EnergyEngine.compute(base().copy(rhr = 55.0, sessions = heavy + light))
        assertTrue("وحدات الحمل: ${o.acuteUnits}", o.acuteUnits > 0.0)
        assertTrue("ACWR: ${o.acwr}", o.acwr > 1.2)
        assertTrue(o.ind("load").formula.contains("TRIMP"))
    }

    @Test
    fun sessionsWithoutIntensityGiveNoLoadInsteadOfZero() {
        val sessions = (0..5).map { EnergyEngine.Session(daysAgo = it, hoursAgo = it * 24.0, minutes = 45.0) }
        val o = EnergyEngine.compute(base().copy(sessions = sessions))
        assertEquals("غير متاح", o.ind("load").display)
        assertEquals(-1, o.ind("load").value)
    }

    @Test
    fun sessionRpeIsUsedWhenHeartRateIsMissing() {
        val sessions = (0..6).map {
            EnergyEngine.Session(daysAgo = it, hoursAgo = it * 24.0, minutes = 60.0, rpe = 7.0)
        }
        val o = EnergyEngine.compute(base().copy(sessions = sessions))
        assertTrue(o.ind("load").formula.contains("sRPE"))
        assertTrue("حمل 7 أيام: ${o.acuteUnits}", o.acuteUnits > 0.0)
    }

    @Test
    fun trimpRisesWithIntensity() {
        val easy = EnergyEngine.trimp(60.0, 110.0, 55.0) ?: 0.0
        val hard = EnergyEngine.trimp(60.0, 160.0, 55.0) ?: 0.0
        assertTrue("$hard > $easy", hard > easy)
        assertNull(EnergyEngine.trimp(60.0, null, 55.0))
    }

    @Test
    fun hooperIndexRunsFromFourToTwentyEight() {
        val best = EnergyEngine.compute(base().copy(fatigue = 1.0, stress = 1.0, soreness = 1.0, sleepQuality = 1.0))
        assertEquals(4, best.hooper)
        assertEquals(100, best.wellness)
        val worst = EnergyEngine.compute(base().copy(fatigue = 7.0, stress = 7.0, soreness = 7.0, sleepQuality = 7.0))
        assertEquals(28, worst.hooper)
        assertEquals(0, worst.wellness)
        assertTrue("الإحساس السيئ لازم ينزل التعافي: ${worst.recovery} < ${best.recovery}", worst.recovery < best.recovery)
    }

    @Test
    fun noFoodOrCalorieIndicatorAnywhere() {
        val o = EnergyEngine.compute(base())
        val keys = o.indicators.map { it.key }
        assertTrue(!keys.contains("fuel"))
        assertTrue(!keys.contains("food"))
        for (i in o.indicators) {
            assertTrue("معادلة ناقصة للمؤشر ${i.key}", i.formula.isNotBlank())
            assertTrue("مرجع ناقص للمؤشر ${i.key}", i.reference.isNotBlank())
        }
    }

    @Test
    fun availableEnergyStaysInRangeAcrossExtremes() {
        val worst = EnergyEngine.compute(
            base().copy(
                sleepHours = 3.0, sleepNights = nights(3.0), sleepEfficiency = 0.6,
                fatigue = 7.0, stress = 7.0, soreness = 7.0, sleepQuality = 7.0, energyFeel = 1.0,
                minutesAwake = 960.0
            )
        )
        assertTrue("أقل قيمة: ${worst.available}", worst.available in 1..40)
        val best = EnergyEngine.compute(base().copy(energyFeel = 10.0, minutesAwake = 60.0))
        assertTrue("أعلى قيمة: ${best.available}", best.available in 70..100)
    }

    @Test
    fun noDataAtAllGivesUnavailableNotZero() {
        val o = EnergyEngine.compute(EnergyEngine.In())
        assertEquals(-1, o.available)
        assertEquals(-1, o.recovery)
        assertEquals(-1, o.sleepScore)
        assertTrue(o.missing.isNotEmpty())
    }

    @Test
    fun aNapLiftsSleepRecoveryAndEnergy() {
        val night = base().copy(sleepHours = 6.0, sleepNights = nights(6.0))
        val withNap = night.copy(napHours = 1.0)
        val a = EnergyEngine.compute(night)
        val b = EnergyEngine.compute(withNap)
        assertTrue("درجة النوم لازم تطلع بالقيلولة: ${b.sleepScore} > ${a.sleepScore}", b.sleepScore > a.sleepScore)
        assertTrue("التعافي لازم يطلع: ${b.recovery} > ${a.recovery}", b.recovery > a.recovery)
        assertTrue("الطاقة المتاحة لازم تطلع: ${b.available} > ${a.available}", b.available > a.available)
        assertTrue("الفرق لازم يبان مش رقم صغير: ${b.available - a.available}", b.available - a.available >= 3)
        assertTrue("القيلولة لازم تظهر في مدخلات المؤشر",
            b.ind("sleep").inputs.any { it.label.contains("قيلولة") && it.value.contains("1") })
        assertTrue("المعادلة لازم تذكر إجمالي يوم النوم", b.ind("sleep").formula.contains("القيلولة"))
    }

    @Test
    fun aNapCannotInventSleepWithoutANight() {
        val o = EnergyEngine.compute(base().copy(sleepHours = null, sleepNights = emptyList(), napHours = 1.0))
        assertEquals("من غير نوم ليل مفيش درجة نوم", -1, o.sleepScore)
    }
}
