package io.github.mathiashuber.gymsuite.analysis

import io.github.mathiashuber.gymsuite.data.exerciseKey
import io.github.mathiashuber.gymsuite.garmin.GarminParsing
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDateTime
import java.time.ZoneOffset

/** One block on the workout's time line: a working set or a rest. */
@Serializable
data class TimedBlock(
    val rest: Boolean,
    /** Seconds since the start of the workout. */
    val startSec: Double,
    val durationSec: Double,
    /** Working sets only: 1-based number of the set within the workout. */
    val setNumber: Int? = null,
    val category: String? = null,
    val name: String? = null,
    val reps: Int? = null,
    val weightKg: Double? = null,
) {
    val endSec: Double get() = startSec + durationSec
    val exerciseKey: String? get() = category?.let { exerciseKey(it, name) }
}

@Serializable
data class HrSample(val tSec: Double, val bpm: Int)

/** Everything the analysis page shows, as downloaded once and cached on the phone. */
@Serializable
data class WorkoutDetail(
    val activityId: Long,
    /** Workout start in epoch milliseconds (UTC). */
    val startEpochMs: Long,
    val blocks: List<TimedBlock>,
    val hr: List<HrSample>,
    val averageHr: Int? = null,
    val maxHr: Int? = null,
    val calories: Double? = null,
    val durationSec: Double? = null,
) {
    val sets: List<TimedBlock> get() = blocks.filter { !it.rest }
    val rests: List<TimedBlock> get() = blocks.filter { it.rest }
    val workSec: Double get() = sets.sumOf { it.durationSec }
    val restSec: Double get() = rests.sumOf { it.durationSec }
    val totalSec: Double get() = maxOf(durationSec ?: 0.0, blocks.maxOfOrNull { it.endSec } ?: 0.0, hr.lastOrNull()?.tSec ?: 0.0)
}

data class HrStats(val avg: Int, val max: Int, val min: Int, val first: Int, val last: Int)

object WorkoutTimeline {

    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    /** Garmin set start times are UTC without a zone, e.g. "2024-03-01T17:13:02.0". */
    fun parseUtc(s: String?): Long? = s?.let {
        runCatching { LocalDateTime.parse(it.trim().removeSuffix("Z").replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    /** (epoch ms, bpm) pairs from /activity-service/activity/{id}/details. */
    fun parseHr(detailsJson: String): List<Pair<Long, Int>> {
        val root = GarminParsing.json.parseToJsonElement(detailsJson) as? JsonObject ?: return emptyList()
        val descriptors = (root["metricDescriptors"] as? JsonArray)?.mapNotNull { d ->
            val o = d as? JsonObject ?: return@mapNotNull null
            val key = o["key"].str() ?: return@mapNotNull null
            val idx = (o["metricsIndex"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            key to idx
        }?.toMap() ?: return emptyList()
        val tIdx = descriptors["directTimestamp"] ?: return emptyList()
        val hrIdx = descriptors["directHeartRate"] ?: return emptyList()
        val rows = root["activityDetailMetrics"] as? JsonArray ?: return emptyList()
        return rows.mapNotNull { r ->
            val m = (r as? JsonObject)?.get("metrics") as? JsonArray ?: return@mapNotNull null
            val t = m.getOrNull(tIdx).num()?.toLong() ?: return@mapNotNull null
            val bpm = m.getOrNull(hrIdx).num()?.toInt()?.takeIf { it in 25..250 } ?: return@mapNotNull null
            t to bpm
        }.sortedBy { it.first }
    }

    /**
     * Build the time line from the raw exerciseSets response (which, unlike the
     * synced data, keeps rest sets), the details time series and the summary.
     * Rests Garmin didn't record are filled in from gaps between sets.
     */
    fun build(activityId: Long, exerciseSetsJson: String, detailsJson: String?, summaryJson: String?): WorkoutDetail {
        data class Raw(val rest: Boolean, val startMs: Long?, val durationSec: Double, val category: String?, val name: String?, val reps: Int?, val weightKg: Double?)

        val root = GarminParsing.json.parseToJsonElement(exerciseSetsJson) as? JsonObject
        val raws = (root?.get("exerciseSets") as? JsonArray).orEmpty().mapNotNull { el ->
            val s = el as? JsonObject ?: return@mapNotNull null
            val rest = s["setType"].str() == "REST"
            val ex = (s["exercises"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.maxByOrNull { it["probability"].num() ?: 0.0 }
            Raw(
                rest = rest,
                startMs = parseUtc(s["startTime"].str()),
                durationSec = s["duration"].num() ?: 0.0,
                category = if (rest) null else ex?.get("category").str()?.takeIf { it.isNotBlank() } ?: "UNKNOWN",
                name = if (rest) null else ex?.get("name").str()?.takeIf { it.isNotBlank() },
                reps = s["repetitionCount"].num()?.toInt(),
                weightKg = s["weight"].num()?.let { it / 1000.0 },
            )
        }
        val hrAbs = detailsJson?.let { runCatching { parseHr(it) }.getOrDefault(emptyList()) }.orEmpty()

        val summary = summaryJson?.let { GarminParsing.jsonObjectOrNull(it) }
        val summaryDto = summary?.get("summaryDTO") as? JsonObject ?: summary
        val summaryStart = parseUtc(summaryDto?.get("startTimeGMT").str())

        val start = listOfNotNull(raws.firstNotNullOfOrNull { it.startMs }, hrAbs.firstOrNull()?.first, summaryStart).minOrNull() ?: 0L

        // Place every block in time: use its own start, else continue from the previous block.
        val blocks = ArrayList<TimedBlock>()
        var cursor = 0.0
        var setNumber = 0
        for (r in raws) {
            val s = r.startMs?.let { (it - start) / 1000.0 } ?: cursor
            val prevEnd = blocks.lastOrNull()?.endSec
            if (!r.rest && prevEnd != null && blocks.last().let { !it.rest } && s - prevEnd >= 1.0) {
                blocks += TimedBlock(rest = true, startSec = prevEnd, durationSec = s - prevEnd)
            }
            if (r.rest) {
                if (r.durationSec > 0) blocks += TimedBlock(rest = true, startSec = s, durationSec = r.durationSec)
            } else {
                setNumber++
                blocks += TimedBlock(false, s, r.durationSec, setNumber, r.category, r.name, r.reps, r.weightKg)
            }
            cursor = s + r.durationSec
        }
        // Rests before the first or after the last set aren't rests between sets.
        while (blocks.lastOrNull()?.rest == true) blocks.removeAt(blocks.lastIndex)
        while (blocks.firstOrNull()?.rest == true) blocks.removeAt(0)

        return WorkoutDetail(
            activityId = activityId,
            startEpochMs = start,
            blocks = blocks,
            hr = hrAbs.map { (t, bpm) -> HrSample((t - start) / 1000.0, bpm) },
            averageHr = summaryDto?.get("averageHR").num()?.toInt(),
            maxHr = summaryDto?.get("maxHR").num()?.toInt(),
            calories = summaryDto?.get("calories").num(),
            durationSec = summaryDto?.get("duration").num(),
        )
    }

    /** Heart rate within [from, to] seconds; null when no sample falls inside. */
    fun stats(hr: List<HrSample>, from: Double, to: Double): HrStats? {
        val inside = hr.filter { it.tSec in from..to }
        if (inside.isEmpty()) return null
        return HrStats(
            avg = inside.map { it.bpm }.average().toInt(),
            max = inside.maxOf { it.bpm },
            min = inside.minOf { it.bpm },
            first = inside.first().bpm,
            last = inside.last().bpm,
        )
    }

    /** Heart rate at [t] by nearest sample. */
    fun hrAt(hr: List<HrSample>, t: Double): HrSample? = hr.minByOrNull { kotlin.math.abs(it.tSec - t) }
}
