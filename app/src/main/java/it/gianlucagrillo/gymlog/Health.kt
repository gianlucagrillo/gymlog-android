package it.gianlucagrillo.gymlog

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import kotlin.math.roundToLong

/**
 * Health Connect, read only: steps (Garmin, phone), morning weight and body fat (FitDays, Garmin) and sleep
 * (Garmin). The page asks for a range of days and gets one JSON object per day back.
 */
object Health {
    val PERMS: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
        HealthPermission.getReadPermission(BodyFatRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class)
    )
    private val P_STEPS = HealthPermission.getReadPermission(StepsRecord::class)
    private val P_WEIGHT = HealthPermission.getReadPermission(WeightRecord::class)
    private val P_FAT = HealthPermission.getReadPermission(BodyFatRecord::class)
    private val P_SLEEP = HealthPermission.getReadPermission(SleepSessionRecord::class)

    /** "ok", "update" (Health Connect needs installing or updating) or "none" (not on this phone). */
    fun status(ctx: Context): String = when (HealthConnectClient.getSdkStatus(ctx)) {
        HealthConnectClient.SDK_AVAILABLE -> "ok"
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "update"
        else -> "none"
    }

    suspend fun granted(ctx: Context): Set<String> =
        HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()

    fun grantedJson(g: Set<String>): JSONArray {
        val a = JSONArray()
        if (P_STEPS in g) a.put("steps")
        if (P_WEIGHT in g) a.put("weight")
        if (P_FAT in g) a.put("fat")
        if (P_SLEEP in g) a.put("sleep")
        return a
    }

    private fun r2(x: Double) = (x * 100).roundToLong() / 100.0

    suspend fun read(ctx: Context, from: LocalDate, to: LocalDate): JSONObject {
        val c = HealthConnectClient.getOrCreate(ctx)
        val g = c.permissionController.getGrantedPermissions()
        val zone = ZoneId.systemDefault()
        val days = JSONObject()
        fun day(d: LocalDate): JSONObject {
            val k = d.toString()
            if (!days.has(k)) days.put(k, JSONObject())
            return days.getJSONObject(k)
        }
        val start = from.atStartOfDay()
        val end = to.plusDays(1).atStartOfDay()
        val sI = start.atZone(zone).toInstant()
        val eI = end.atZone(zone).toInstant()

        // steps (build 17): Health Connect's own daily total takes, minute by minute, the app first in its priority
        // list, so a phone left on the desk can hide what the watch counted. Each app's own total is read too and
        // the day gets the highest one; "stBy" lists them ({package: steps}) so the page can show where they came from
        if (P_STEPS in g) {
            val res = c.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(start, end), Period.ofDays(1))
            )
            val per = HashMap<LocalDate, JSONObject>()
            for (o in res.flatMap { it.result.dataOrigins }.toSet()) {
                val one = c.aggregateGroupByPeriod(
                    AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(start, end), Period.ofDays(1), setOf(DataOrigin(o.packageName)))
                )
                for (r in one) {
                    val n = r.result[StepsRecord.COUNT_TOTAL]
                    if (n != null && n > 0) per.getOrPut(r.startTime.toLocalDate()) { JSONObject() }.put(o.packageName, n)
                }
            }
            for (r in res) {
                val d = r.startTime.toLocalDate()
                var best = r.result[StepsRecord.COUNT_TOTAL] ?: 0L
                val by = per[d]
                by?.keys()?.forEach { k -> best = maxOf(best, by.optLong(k)) }
                if (best > 0) {
                    day(d).put("st", best)
                    if (by != null && by.length() > 0) day(d).put("stBy", by)
                }
            }
        }
        // weight and body fat: the first reading of each day (the morning weigh-in)
        if (P_WEIGHT in g) {
            c.readRecords(ReadRecordsRequest(WeightRecord::class, TimeRangeFilter.between(sI, eI))).records
                .sortedBy { it.time }
                .forEach { r ->
                    val o = day(r.time.atZone(zone).toLocalDate())
                    if (!o.has("w")) { o.put("w", r2(r.weight.inKilograms)); o.put("wSrc", r.metadata.dataOrigin.packageName) }
                }
        }
        if (P_FAT in g) {
            c.readRecords(ReadRecordsRequest(BodyFatRecord::class, TimeRangeFilter.between(sI, eI))).records
                .sortedBy { it.time }
                .forEach { r ->
                    val o = day(r.time.atZone(zone).toLocalDate())
                    if (!o.has("bf")) o.put("bf", (r.percentage.value * 10).roundToLong() / 10.0)
                }
        }
        // sleep: counted on the day you wake up; awake time inside the session is left out. The longest
        // session of the night also gives the bedtime and wake-up time ("bd", "wk" as HH:mm)
        if (P_SLEEP in g) {
            val minutes = HashMap<LocalDate, Long>()
            val main = HashMap<LocalDate, SleepSessionRecord>()
            c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, TimeRangeFilter.between(sI.minus(Duration.ofHours(18)), eI))).records
                .forEach { s ->
                    val wake = s.endTime.atZone(zone).toLocalDate()
                    if (wake.isBefore(from) || wake.isAfter(to)) return@forEach
                    val asleep = s.stages.filter {
                        it.stage != SleepSessionRecord.STAGE_TYPE_AWAKE && it.stage != SleepSessionRecord.STAGE_TYPE_OUT_OF_BED
                    }
                    val m = if (asleep.isNotEmpty()) asleep.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                            else Duration.between(s.startTime, s.endTime).toMinutes()
                    minutes[wake] = (minutes[wake] ?: 0L) + m
                    val cur = main[wake]
                    if (cur == null || Duration.between(s.startTime, s.endTime) > Duration.between(cur.startTime, cur.endTime)) main[wake] = s
                }
            val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            minutes.forEach { (d, m) -> if (m >= 60) day(d).put("sl", (m / 6.0).roundToLong() / 10.0) }
            main.forEach { (d, s) ->
                if (Duration.between(s.startTime, s.endTime).toMinutes() < 180) return@forEach
                day(d).put("bd", s.startTime.atZone(zone).format(hm)).put("wk", s.endTime.atZone(zone).format(hm))
                // night awakenings: awake stages between the first and the last sleep stage (awake 1,
                // out of bed 3, awake in bed 7), back-to-back ones merged into one ("aw" minutes, "wn" count)
                val st = s.stages.sortedBy { it.startTime }
                val awake = setOf(1, 3, 7)
                val first = st.indexOfFirst { it.stage !in awake && it.stage != 0 }
                val last = st.indexOfLast { it.stage !in awake && it.stage != 0 }
                if (first >= 0 && last > first) {
                    var mins = 0L; var n = 0; var inAwake = false
                    for (i in first..last) {
                        val g = st[i]
                        if (g.stage in awake) {
                            mins += Duration.between(g.startTime, g.endTime).toMinutes()
                            if (!inAwake) { n++; inAwake = true }
                        } else inAwake = false
                    }
                    day(d).put("aw", mins).put("wn", n)
                }
            }
        }
        return JSONObject().put("days", days).put("granted", grantedJson(g))
    }
}
