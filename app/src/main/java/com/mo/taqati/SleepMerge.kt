package com.mo.taqati

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * دمج جلسات النوم من Health Connect في "ليلة" واحدة.
 *
 * Samsung Health ممكن يكتب الليلة الواحدة كذا جلسة (قومة، أو الساعة اتشالت شوية)،
 * وممكن كمان الموبايل والساعة يكتبوا جلسات متداخلة لنفس الليلة. الجمع العادي بيضاعف الوقت،
 * فبنجمع الفترات (union) مش بنجمع الأرقام.
 *
 * pure Kotlin عشان يتختبر على الـJVM.
 */
object SleepMerge {

    data class Session(
        val start: Long,
        val end: Long,
        /** فترات الصحيان داخل الجلسة (epoch millis). */
        val awake: List<Pair<Long, Long>> = emptyList()
    )

    data class Night(
        val start: Long,
        val end: Long,
        val inBedMinutes: Double,
        val asleepMinutes: Double,
        val sessions: Int
    )

    /** يوم نوم واحد: كتلته الأساسية والقيلولة اللي فيه. */
    data class Day(
        val date: LocalDate,
        val totalAsleep: Double,
        val main: Night?,
        val naps: List<Night>
    )

    /**
     * يوم النوم بيبدأ 6 المسا: أي نوم بيخلص بعد كده بيتنسب لليوم اللي قبله، فقيلولة العصر
     * بتنضم لنوم الليلة اللي قبلها، وقيلولة المسا بتنضم لنوم الليل اللي بعدها، ومفيش "يوم" فاضي فيه قيلولة بس.
     */
    const val DAY_SHIFT_HOURS = 18L

    fun sleepDay(endMillis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(endMillis - DAY_SHIFT_HOURS * 3600L * 1000L).atZone(zone).toLocalDate()

    /** تجميع الليالي على أيام النوم: المجموع للعجز، وأكبر كتلة هي النوم الأساسي. */
    fun days(nights: List<Night>, zone: ZoneId): List<Day> {
        val grouped = LinkedHashMap<LocalDate, MutableList<Night>>()
        for (n in nights) {
            grouped.getOrPut(sleepDay(n.end, zone)) { ArrayList() }.add(n)
        }
        return grouped.entries.sortedBy { it.key }.map { e ->
            val main = e.value.maxByOrNull { it.inBedMinutes }
            Day(
                date = e.key,
                totalAsleep = e.value.sumOf { it.asleepMinutes },
                main = main,
                naps = e.value.filter { it !== main }
            )
        }
    }

    /** مجموع دقائق اتحاد الفترات — التداخل بيتحسب مرة واحدة. */
    fun unionMinutes(intervals: List<Pair<Long, Long>>): Double {
        val valid = intervals.filter { it.second > it.first }.sortedBy { it.first }
        if (valid.isEmpty()) return 0.0
        var total = 0L
        var curStart = valid[0].first
        var curEnd = valid[0].second
        for (i in 1 until valid.size) {
            val s = valid[i].first
            val e = valid[i].second
            if (s <= curEnd) {
                if (e > curEnd) curEnd = e
            } else {
                total += curEnd - curStart
                curStart = s
                curEnd = e
            }
        }
        total += curEnd - curStart
        return total / 60000.0
    }

    /**
     * جلسة بتتضم لليلة اللي قبلها لو الفجوة بينهم 60 دقيقة أو أقل.
     * الفجوة الأطول معناها نومة تانية (قيلولة أو نوم متقطع) وبتفضل ليلة لوحدها.
     */
    fun nights(sessions: List<Session>, gapMinutes: Long = 60): List<Night> {
        val valid = sessions.filter { it.end > it.start }.sortedBy { it.start }
        if (valid.isEmpty()) return emptyList()
        val groups = ArrayList<MutableList<Session>>()
        for (s in valid) {
            val last = groups.lastOrNull()
            if (last == null) {
                groups.add(mutableListOf(s))
            } else {
                val lastEnd = last.maxOf { it.end }
                val gap = (s.start - lastEnd) / 60000.0
                if (gap > gapMinutes) groups.add(mutableListOf(s)) else last.add(s)
            }
        }
        return groups.map { g ->
            val inBed = unionMinutes(g.map { it.start to it.end })
            val awake = unionMinutes(g.flatMap { s -> s.awake })
            Night(
                start = g.minOf { it.start },
                end = g.maxOf { it.end },
                inBedMinutes = inBed,
                asleepMinutes = (inBed - awake).coerceAtLeast(0.0),
                sessions = g.size
            )
        }
    }
}
