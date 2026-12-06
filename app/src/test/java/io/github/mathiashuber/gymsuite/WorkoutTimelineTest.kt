package io.github.mathiashuber.gymsuite

import io.github.mathiashuber.gymsuite.analysis.HrSample
import io.github.mathiashuber.gymsuite.analysis.WorkoutTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutTimelineTest {

    private fun set(start: String, dur: Double, reps: Int = 8, grams: Double = 100000.0, cat: String = "BENCH_PRESS") =
        """{"setType":"ACTIVE","startTime":"$start","duration":$dur,"repetitionCount":$reps,"weight":$grams,
           "exercises":[{"category":"$cat","name":null,"probability":100.0}]}"""

    private fun rest(start: String, dur: Double) =
        """{"setType":"REST","startTime":"$start","duration":$dur,"repetitionCount":null,"weight":null,"exercises":[]}"""

    private fun sets(vararg s: String) = """{"activityId":1,"exerciseSets":[${s.joinToString(",")}]}"""

    // 2024-03-01T17:00:00Z
    private val t0 = 1709312400000L

    private val details = """{"metricDescriptors":[
        {"metricsIndex":0,"key":"directHeartRate","unit":{"key":"bpm"}},
        {"metricsIndex":1,"key":"directTimestamp","unit":{"key":"gmt"}}],
      "activityDetailMetrics":[
        {"metrics":[90.0,${t0}.0]},
        {"metrics":[120.0,${t0 + 30_000}.0]},
        {"metrics":[140.0,${t0 + 60_000}.0]},
        {"metrics":[null,${t0 + 90_000}.0]},
        {"metrics":[110.0,${t0 + 120_000}.0]}]}"""

    private val summary = """{"activityId":1,"summaryDTO":{"startTimeGMT":"2024-03-01T17:00:00.0",
        "duration":300.0,"averageHR":118.0,"maxHR":145.0,"calories":210.0}}"""

    @Test
    fun recordedRestsAndTimesAreRelativeToStart() {
        val d = WorkoutTimeline.build(
            1,
            sets(
                rest("2024-03-01T17:00:00.0", 10.0), // leading rest: dropped
                set("2024-03-01T17:00:10.0", 30.0),
                rest("2024-03-01T17:00:40.0", 90.0),
                set("2024-03-01T17:02:10.0", 25.0, grams = 105000.0),
                rest("2024-03-01T17:02:35.0", 60.0), // trailing rest: dropped
            ),
            details, summary,
        )
        assertEquals(t0, d.startEpochMs)
        assertEquals(3, d.blocks.size)
        assertEquals(listOf(false, true, false), d.blocks.map { it.rest })
        assertEquals(10.0, d.blocks[0].startSec, 1e-6)
        assertEquals(90.0, d.blocks[1].durationSec, 1e-6)
        assertEquals(130.0, d.blocks[2].startSec, 1e-6)
        assertEquals(listOf(1, 2), d.sets.map { it.setNumber })
        assertEquals(105.0, d.sets[1].weightKg!!, 1e-6)
        assertEquals(55.0, d.workSec, 1e-6)
        assertEquals(90.0, d.restSec, 1e-6)
        assertEquals(118, d.averageHr)
        assertEquals(145, d.maxHr)
        assertEquals(300.0, d.totalSec, 1e-6)
    }

    @Test
    fun gapsBetweenSetsBecomeRests() {
        val d = WorkoutTimeline.build(
            1,
            sets(set("2024-03-01T17:00:00.0", 30.0), set("2024-03-01T17:02:00.0", 30.0, cat = "SQUAT")),
            null, null,
        )
        assertEquals(3, d.blocks.size)
        assertTrue(d.blocks[1].rest)
        assertEquals(30.0, d.blocks[1].startSec, 1e-6)
        assertEquals(90.0, d.blocks[1].durationSec, 1e-6)
        assertTrue(d.hr.isEmpty())
        assertEquals(150.0, d.totalSec, 1e-6)
    }

    @Test
    fun heartRateParsedAndNullsSkipped() {
        val hr = WorkoutTimeline.parseHr(details)
        assertEquals(listOf(90, 120, 140, 110), hr.map { it.second })
        val d = WorkoutTimeline.build(1, sets(set("2024-03-01T17:00:30.0", 30.0)), details, null)
        // HR started before the first set, so it defines time zero.
        assertEquals(t0, d.startEpochMs)
        assertEquals(30.0, d.sets.single().startSec, 1e-6)
        assertEquals(listOf(0.0, 30.0, 60.0, 120.0), d.hr.map { it.tSec })
    }

    @Test
    fun statsWithinWindow() {
        val hr = listOf(HrSample(0.0, 80), HrSample(10.0, 120), HrSample(20.0, 150), HrSample(30.0, 100))
        val s = WorkoutTimeline.stats(hr, 10.0, 30.0)!!
        assertEquals(123, s.avg)
        assertEquals(150, s.max)
        assertEquals(100, s.min)
        assertEquals(120, s.first)
        assertEquals(100, s.last)
        assertNull(WorkoutTimeline.stats(hr, 40.0, 50.0))
        assertEquals(150, WorkoutTimeline.hrAt(hr, 22.0)!!.bpm)
    }

    @Test
    fun parsesSpaceSeparatedTimes() {
        assertEquals(t0, WorkoutTimeline.parseUtc("2024-03-01 17:00:00"))
        assertNull(WorkoutTimeline.parseUtc("garbage"))
    }
}
