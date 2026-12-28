package com.mo.taqati

import org.json.JSONArray
import org.json.JSONObject

/**
 * تحويل نتيجة المحرك لـJSON للصفحة والويدجيت.
 *
 * المحرك نفسه pure Kotlin من غير org.json عشان يتختبر على الـJVM،
 * والتحويل هنا هو الحاجة الوحيدة اللي بتلمس أندرويد.
 */
object EnergyJson {

    fun json(o: EnergyEngine.Out, battery: JSONObject? = null, events: JSONArray? = null): String {
        val b = JSONObject()
        fun put(k: String, v: Any?) { b.put(k, v ?: JSONObject.NULL) }

        put("available", if (o.available < 0) null else o.available)
        put("recovery", o.recovery)
        put("fuel", o.fuel)
        put("load", o.load)
        put("strain", o.strain)
        put("overall", o.overall)
        put("readiness", if (o.readiness < 0) null else o.readiness)
        put("rec", o.rec)
        put("why", o.why)

        put("measured", o.measured)
        put("manual", o.manual)
        put("estimate", o.estimate)
        put("missing", o.missing)
        put("confidence", o.confidence)

        val parts = JSONArray()
        for (p in o.parts) {
            parts.put(JSONObject().put("k", p.key).put("l", p.label).put("s", p.source).put("v", p.value))
        }
        put("parts", parts)

        val rparts = JSONArray()
        for (p in o.readinessParts) {
            rparts.put(JSONObject().put("k", p.key).put("l", p.label).put("s", p.source).put("v", p.value))
        }
        put("readinessParts", rparts)

        val groups = JSONArray()
        for (g in o.groups) {
            groups.put(
                JSONObject().put("k", g.key).put("l", g.label)
                    .put("h", Math.round(g.hoursSince * 10) / 10.0)
                    .put("v", g.recovery).put("r", g.ready)
            )
        }
        put("groups", groups)
        put("predict", JSONArray(o.predict))
        put("predictStartHour", o.predictStartHour)
        put("sleepScore", if (o.sleepScore < 0) null else o.sleepScore)
        put("exertion", if (o.exertion < 0) null else o.exertion)
        put("exertionCeiling", o.exertionCeiling)

        val zones = JSONArray()
        for (z in o.zones) {
            zones.put(
                JSONObject().put("k", z.key).put("l", z.label)
                    .put("h", z.hoursSince?.let { Math.round(it * 10) / 10.0 } ?: JSONObject.NULL)
                    .put("v", z.recovery).put("s", z.state)
            )
        }
        put("zones", zones)
        put("missingKeys", JSONArray(o.missingKeys))
        put("chart", JSONArray(o.chart))
        put("chartStartHour", o.chartStartHour)

        put("sleepHours", o.sleepHours)
        put("hrv", o.hrv)
        put("hrvBaseline", o.hrvBaseline)
        put("rhr", o.rhr)
        put("rhrBaseline", o.rhrBaseline)
        put("steps", o.steps)
        put("distanceKm", o.distanceKm)
        put("activeKcal", o.activeKcal)
        put("kcalOut", o.kcalOut)
        put("kcalOutSource", o.kcalOutSource)
        put("kcalIn", o.kcalIn)
        put("proteinG", o.proteinG)
        put("waterL", o.waterL)
        put("loadPoints", if (o.loadPoints < 0) null else o.loadPoints)
        put("activityClass", o.activityClass)

        // رصيد الطاقة حاجة لوحدها، مش بديل للطاقة المتاحة
        b.put("battery", battery ?: JSONObject.NULL)
        // علامات المشي والتمرين والوجبات على منحنى النهارده
        b.put("events", events ?: JSONArray())
        return b.toString()
    }
}
