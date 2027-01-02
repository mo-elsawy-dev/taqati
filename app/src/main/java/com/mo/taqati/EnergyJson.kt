package com.mo.taqati

import org.json.JSONArray
import org.json.JSONObject

/**
 * تحويل نتيجة المحرك لـJSON للصفحة والويدجيت.
 *
 * المحرك pure Kotlin من غير org.json عشان يتختبر على الـJVM، والتحويل هنا هو الحاجة الوحيدة اللي بتلمس أندرويد.
 */
object EnergyJson {

    fun json(o: EnergyEngine.Out, battery: JSONObject? = null, events: JSONArray? = null): String {
        val b = JSONObject()
        fun put(k: String, v: Any?) { b.put(k, v ?: JSONObject.NULL) }

        put("available", if (o.available < 0) null else o.available)
        put("recovery", o.recovery)
        put("sleepScore", if (o.sleepScore < 0) null else o.sleepScore)
        put("load", if (o.load < 0) null else o.load)
        put("wellness", if (o.wellness < 0) null else o.wellness)
        put("hooper", if (o.hooper < 0) null else o.hooper)
        put("acwr", if (o.acwr < 0) null else o.acwr)
        put("acuteUnits", o.acuteUnits)
        put("chronicUnits", o.chronicUnits)
        put("rec", o.rec)
        put("why", o.why)

        put("sleepHours", o.sleepHours)
        put("sleepDebt", o.sleepDebt)
        put("sleepSessions", o.sleepSessions)
        put("sleepInBed", o.sleepInBed)
        put("napHours", o.napHours)
        put("steps", o.steps)
        put("hrv", o.hrv)
        put("hrvBaseline", o.hrvBaseline)
        put("rhr", o.rhr)
        put("rhrBaseline", o.rhrBaseline)
        put("missing", JSONArray(o.missing))
        put("chart", JSONArray(o.chart))
        put("chartStartHour", o.chartStartHour)

        val inds = JSONArray()
        for (i in o.indicators) {
            val ins = JSONArray()
            for (it in i.inputs) {
                ins.put(JSONObject().put("l", it.label).put("v", it.value).put("s", it.source))
            }
            inds.put(
                JSONObject()
                    .put("k", i.key).put("title", i.title).put("q", i.question)
                    .put("v", i.value).put("display", i.display).put("unit", i.unit)
                    .put("formula", i.formula).put("ref", i.reference)
                    .put("inputs", ins).put("missing", JSONArray(i.missing))
            )
        }
        put("indicators", inds)

        val groups = JSONArray()
        for (g in o.groups) {
            groups.put(
                JSONObject().put("k", g.key).put("l", g.label)
                    .put("h", Math.round(g.hoursSince * 10) / 10.0)
                    .put("v", g.recovery).put("r", g.ready)
            )
        }
        put("groups", groups)

        val zones = JSONArray()
        for (z in o.zones) {
            zones.put(
                JSONObject().put("k", z.key).put("l", z.label)
                    .put("h", z.hoursSince?.let { Math.round(it * 10) / 10.0 } ?: JSONObject.NULL)
                    .put("v", z.recovery).put("s", z.state)
            )
        }
        put("zones", zones)

        b.put("battery", battery ?: JSONObject.NULL)
        b.put("events", events ?: JSONArray())
        return b.toString()
    }
}
