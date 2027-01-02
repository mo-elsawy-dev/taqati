package com.mo.taqati

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** دمج جلسات النوم: ليلة متقسمة، جلسات متداخلة من الساعة والموبايل، وفجوة طويلة. */
class SleepMergeTest {

    private fun h(minutes: Long) = minutes * 60_000L

    @Test
    fun splitNightIsOneNightWithTheFullTotal() {
        // 23:00–04:00 و04:30–09:00 = 5 + 4.5 = 9.5 ساعة
        val start = 0L
        val nights = SleepMerge.nights(
            listOf(
                SleepMerge.Session(start, start + h(300)),
                SleepMerge.Session(start + h(330), start + h(600))
            )
        )
        assertEquals(1, nights.size)
        assertEquals(2, nights[0].sessions)
        assertEquals(570.0, nights[0].inBedMinutes, 0.01)
        assertEquals(570.0, nights[0].asleepMinutes, 0.01)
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

    // ------------------------------------------------ أيام النوم (الظهر للظهر)
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: String, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(LocalDate.parse(day), LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun daysOf(vararg s: SleepMerge.Session) =
        SleepMerge.days(SleepMerge.nights(s.toList()), zone)

    @Test
    fun afternoonNapJoinsTheSameSleepDay() {
        val days = daysOf(
            SleepMerge.Session(at("2027-01-01", 23), at("2027-01-02", 9)),
            SleepMerge.Session(at("2027-01-02", 14), at("2027-01-02", 15))
        )
        assertEquals(1, days.size)
        assertEquals("نوم 10 ساعات + قيلولة ساعة", 11.0, days[0].totalAsleep / 60.0, 0.01)
        assertEquals(1, days[0].naps.size)
        assertEquals(10.0, (days[0].main?.asleepMinutes ?: 0.0) / 60.0, 0.01)
    }

    @Test
    fun eveningNapDoesNotCreateAPhantomShortDay() {
        val days = daysOf(
            SleepMerge.Session(at("2027-01-02", 20), at("2027-01-02", 21)),
            SleepMerge.Session(at("2027-01-02", 23), at("2027-01-03", 7))
        )
        assertEquals("قيلولة المسا ونوم الليل في نفس اليوم", 1, days.size)
        assertEquals("ساعة قيلولة + 8 ساعات نوم", 9.0, days[0].totalAsleep / 60.0, 0.01)
        assertEquals(8.0, (days[0].main?.asleepMinutes ?: 0.0) / 60.0, 0.01)
    }

    @Test
    fun nightShiftSleepIsOneDay() {
        val days = daysOf(SleepMerge.Session(at("2027-01-02", 8), at("2027-01-02", 14)))
        assertEquals(1, days.size)
        assertEquals(6.0, days[0].totalAsleep / 60.0, 0.01)
        assertTrue(days[0].naps.isEmpty())
    }

    @Test
    fun theLongestBlockIsTheMainSleepEvenIfItIsInTheDay() {
        val days = daysOf(
            SleepMerge.Session(at("2027-01-01", 23), at("2027-01-02", 1)),
            SleepMerge.Session(at("2027-01-02", 13), at("2027-01-02", 16))
        )
        assertEquals(1, days.size)
        assertEquals(180.0, days[0].main?.asleepMinutes ?: 0.0, 0.01)
        assertEquals(1, days[0].naps.size)
    }
}
