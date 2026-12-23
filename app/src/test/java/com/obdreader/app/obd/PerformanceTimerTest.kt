package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceTimerTest {
    /** A steady launch at [accel] km/h per second, read every [stepMs]. */
    private fun launch(p: PerformanceTimer, accel: Double, stepMs: Long = 200, from: Double = 0.0, holdMs: Long = 1500, until: Double = 300.0): PerformanceTimer.State {
        var t = 1000L
        if (from == 0.0) { while (t < 1000 + holdMs) { p.update(t, 0.0); t += stepMs } }
        else { p.update(t, 70.0); t += stepMs }
        var v: Double
        val start = t - stepMs
        while (p.state !is PerformanceTimer.State.Done && p.state !is PerformanceTimer.State.Aborted && (t - start) < 70_000) {
            v = from + accel * (t - start) / 1000.0
            p.update(t, minOf(v, until)); t += stepMs
        }
        return p.state
    }

    @Test fun zeroTo100() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        val s = launch(p, accel = 10.0) as PerformanceTimer.State.Done
        assertEquals(10.0, s.result.seconds, 0.05)   // 100 km/h at 10 km/h per second
    }

    @Test fun eightyTo120() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.MID_80_120) }
        val s = launch(p, accel = 8.0, from = 70.0) as PerformanceTimer.State.Done
        assertEquals(5.0, s.result.seconds, 0.05)    // 40 km/h at 8 km/h per second
    }

    @Test fun quarterMile() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.QUARTER) }
        val s = launch(p, accel = 10.0) as PerformanceTimer.State.Done
        // d = a t² / 2 with a = 10/3.6 m/s²: 402.336 m takes about 17.0 s, at about 170 km/h.
        assertEquals(17.02, s.result.seconds, 0.1)
        assertEquals(170.2, s.result.trapSpeed!!, 1.0)
    }

    @Test fun mustBeStillFirst() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        p.update(0, 30.0)
        assertTrue(p.state is PerformanceTimer.State.Staging)
        p.update(200, 0.0); p.update(600, 0.0)
        assertTrue(p.state is PerformanceTimer.State.Staging)   // not for a second yet
        p.update(1300, 0.0)
        assertEquals(PerformanceTimer.State.Ready, p.state)
    }

    @Test fun stoppingAbortsTheRun() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        var t = 0L
        repeat(8) { p.update(t, 0.0); t += 200 }
        p.update(t, 10.0); t += 200
        p.update(t, 20.0); t += 200
        p.update(t, 0.0)
        assertTrue(p.state is PerformanceTimer.State.Aborted)
    }

    @Test fun savesHistory() {
        val r = listOf(PerformanceTimer.Result(PerformanceTimer.Mode.QUARTER, 15.2, 140.5, 99L), PerformanceTimer.Result(PerformanceTimer.Mode.ZERO_100, 8.4, null, 100L))
        assertEquals(r, PerformanceTimer.decode(PerformanceTimer.encode(r)))
        assertEquals(emptyList<PerformanceTimer.Result>(), PerformanceTimer.decode(null))
    }

    @Test fun zeroTo60Mph() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_60) }
        val s = launch(p, accel = 10.0) as PerformanceTimer.State.Done
        assertEquals(9.656, s.result.seconds, 0.05)   // 96.56 km/h at 10 km/h per second
    }

    @Test fun offeredRunsFollowTheUnits() {
        assertEquals(listOf("ZERO_100", "MID_80_120", "QUARTER"), PerformanceTimer.Mode.offered(false).map { it.name })
        assertEquals(listOf("ZERO_60", "MID_50_70", "QUARTER"), PerformanceTimer.Mode.offered(true).map { it.name })
    }

    @Test fun aPauseInTheReadingsDoesNotCount() {
        // At the start: still until 2.0 s, then nothing until the car is already at 24 km/h.
        val start = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        var t = 0L
        while (t <= 2000) { start.update(t, 0.0); t += 200 }
        assertEquals(PerformanceTimer.State.Ready, start.state)
        start.update(4400, 24.0)
        assertTrue(start.state is PerformanceTimer.State.Aborted)

        // Part way through.
        val middle = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        t = 0L
        while (t <= 2000) { middle.update(t, 0.0); t += 200 }
        middle.update(2200, 2.0); middle.update(2400, 4.0)
        assertTrue(middle.state is PerformanceTimer.State.Running)
        middle.update(4800, 120.0)
        assertTrue(middle.state is PerformanceTimer.State.Aborted)

        // As it passes 80 km/h.
        val rolling = PerformanceTimer().apply { arm(PerformanceTimer.Mode.MID_80_120) }
        rolling.update(0, 70.0); rolling.update(200, 72.0)
        assertEquals(PerformanceTimer.State.Ready, rolling.state)
        rolling.update(2600, 90.0)
        assertTrue(rolling.state is PerformanceTimer.State.Aborted)
    }

    @Test fun readingsThatStopEndTheRun() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        var t = 0L
        while (t <= 2000) { p.update(t, 0.0); t += 200 }
        assertEquals(PerformanceTimer.State.Ready, p.check(60_000)) // waiting for the car isn't a run
        p.update(2200, 2.0)
        assertTrue(p.check(3700) is PerformanceTimer.State.Running)
        assertTrue(p.check(4300) is PerformanceTimer.State.Aborted)
    }

    @Test fun aSlowButSteadyCarStillCounts() {
        val p = PerformanceTimer().apply { arm(PerformanceTimer.Mode.ZERO_100) }
        assertTrue(launch(p, accel = 10.0, stepMs = 700, holdMs = 2800) is PerformanceTimer.State.Done)
    }
}
