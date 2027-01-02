package com.mo.taqati

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** دمج جلسات النوم: ليلة متقسمة، جلسات متداخلة من الساعة والموبايل، وفجوة طويلة. */
class SleepMergeTest {

    private fun h(minutes: Long) = minutes * 60_000L

    @Test
    fun splitNightIsOneNightWithTheFullTotal() {
        // 23:00–04:00 و04:30–09:00 = 4.5 + 4.5 = 9 ساعات
        val start = 0L
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(300)),
                SleepMerge.Session(start + h(330), start + h(600))
            )
        )
        assertEquals(1, nights.size)
        assertEquals(2, nights[0].sessions)
        assertEquals(600.0, nights[0].inBedMinutes, 0.01)
        assertEquals(600.0, nights[0].asleepMinutes, 0.01)
    }

    @Test
    fun overlappingSessionsFromPhoneAndWatchAreNotDoubleCounted() {
        val start = 0L
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(480)),
                SleepMerge.Session(start + h(30), start + h(500))
            )
        )
        assertEquals(1, nights.size)
        assertEquals(500.0, nights[0].inBedMinutes, 0.01)
        assertEquals(500.0, nights[0].asleepMinutes, 0.01)
    }

    @Test
    fun awakeTimeIsSubtractedOnce() {
        val start = 0L
        val awake = listOf(start + h(100) to start + h(130))
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(300), awake),
                SleepMerge.Session(start + h(300), start + h(600), awake)
            )
        )
        assertEquals(1, nights.size)
        assertEquals(600.0, nights[0].inBedMinutes, 0.01)
        assertEquals(570.0, nights[0].asleepMinutes, 0.01)
    }

    @Test
    fun longGapStartsANewNight() {
        val start = 0L
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(450)),
                SleepMerge.Session(start + h(600), start + h(630))
            )
        )
        assertEquals(2, nights.size)
        assertEquals(1, nights[0].sessions)
        assertEquals(30.0, nights[1].inBedMinutes, 0.01)
    }

    @Test
    fun emptyInputGivesNoNight() {
        assertTrue(SleepMerge.nights(emptyList()).isEmpty())
    }

    @Test
    fun headlineUsesMergedTotalNotTheLongestPart() {
        val start = 0L
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(294)),              // 4.9 ساعة
                SleepMerge.Session(start + h(300), start + h(540))       // 4 ساعات بعد فجوة 6 دقائق
            )
        )
        assertEquals(1, nights.size)
        val total = nights[0].asleepMinutes / 60.0
        assertEquals(8.9, total, 0.01)
        assertTrue("المجموع أكبر من أطول جزء", total > 294.0 / 60.0)
    }
}
