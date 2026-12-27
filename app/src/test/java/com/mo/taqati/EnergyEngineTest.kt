package com.mo.taqati

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** الحالات اللي طلبها Mo: قلة نوم مع تغذية جيدة، نوم جيد بعد تمرين شديد، يوم قليل الحركة. */
class EnergyEngineTest {

    private fun base() = EnergyEngine.In(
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
                kcalIn = 2100.0, proteinG = 140.0, carbsG = 220.0, fatG = 70.0, waterL = 2.0,
                minutesSinceMeal = 120.0, energyFeel = 5.0, fatigue = 5.0
            )
        )
        assertTrue("الطاقة المتاحة لازم تفضل فوق 30 مع 4.5 ساعة نوم: ${o.available}", o.available >= 30)
        assertTrue("الوقود عالي: ${o.fuel}", o.fuel >= 80)
        assertTrue("قلة النوم لازم تخفض التعافي: ${o.recovery}", o.recovery < 65)
        assertTrue("ممنوع مقاومة مع 4.5 ساعة نوم: ${o.rec.title}",
            o.rec.title != "تمارين مقاومة ثقيلة" && o.rec.title != "تمارين مقاومة متوسطة")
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
        assertNotEquals("تمارين مقاومة ثقيلة", o.rec.title)
        assertNotEquals("تمارين مقاومة متوسطة", o.rec.title)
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
        assertEquals("تمارين مقاومة ثقيلة", o.rec.title)
    }

    @Test
    fun missingSleepIsUnavailableNotZero() {
        val o = EnergyEngine.compute(base().copy(sleepHours = null, sleepQualityManual = null))
        assertTrue("بدون بيانات نوم الطاقة مش صفر: ${o.available}", o.available >= 35)
        assertTrue("التعافي يتحسب من الباقي: ${o.recovery}", o.recovery > 0)
        assertTrue("الثقة لازم تقل: ${o.confidence}", o.confidence < 100)
        assertTrue(o.missingKeys.contains("ساعات النوم"))
    }

    @Test
    fun noDataAtAllReportsUnavailableScores() {
        val o = EnergyEngine.compute(EnergyEngine.In(minutesAwake = 300.0, hourNow = 12.0))
        assertEquals(-1, o.recovery)
        assertEquals(-1, o.fuel)
        assertEquals(-1, o.load)
        assertEquals(0, o.confidence)
        assertTrue("من غير أي بيانات لازم توصية آمنة: ${o.rec.title}", o.rec.title == "مشي خفيف")
    }

    @Test
    fun highFuelNeverOverridesPoorRecovery() {
        val o = EnergyEngine.compute(
            base().copy(
                sleepHours = 3.0, sleepQualityManual = 2.0,
                hrv = 32.0, rhr = 72.0, fatigue = 9.0, soreness = 8.0, stress = 9.0,
                kcalIn = 2600.0, proteinG = 180.0, carbsG = 320.0, fatG = 90.0, waterL = 3.0,
                minutesSinceMeal = 60.0
            )
        )
        assertTrue("الوقود عالي: ${o.fuel}", o.fuel >= 80)
        assertTrue("التعافي منخفض: ${o.recovery}", o.recovery < 40)
        assertTrue("الوقود مش بيفتح مقاومة: ${o.rec.title}", o.rec.title == "راحة")
    }


    @Test
    fun burnedCaloriesAreMeasuredOrMarkedAsEstimate() {
        val measured = EnergyEngine.compute(base().copy(sleepHours = 7.0, totalKcalOut = 2400.0))
        assertEquals("measured", measured.kcalOutSource)
        assertEquals(2400.0, measured.kcalOut!!, 0.01)

        val estimated = EnergyEngine.compute(base().copy(sleepHours = 7.0, totalKcalOut = null))
        assertEquals("estimate", estimated.kcalOutSource)
        assertTrue("البديل لازم يكون أكبر من الصفر", (estimated.kcalOut ?: 0.0) > 0.0)
        assertNotEquals(2400.0, estimated.kcalOut!!, 0.01)
    }

    @Test
    fun formulaStaysInsideRange() {
        val o = EnergyEngine.compute(base().copy(sleepHours = 7.0))
        for (v in listOf(o.available, o.recovery, o.fuel, o.load, o.overall)) {
            assertTrue("قيمة خارج المدى: $v", v in 0..100)
        }
        assertTrue(o.chart.size == 17)
    }
}
