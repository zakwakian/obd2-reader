package com.obdreader.app.obd

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full screen dashboard's limits, the number pad they're typed on, and the lowest and highest readings. */
class FullLimitsTest {

    @After fun metricAgain() { Units.mph = false; Units.fahrenheit = false; Units.pressure = Units.Pressure.KPA }

    @Test fun limitsAreSavedAndComeBack() {
        val limits = mapOf("05" to 105.0, "VOLT" to 14.8, Boost.KEY to -20.5)
        assertEquals(limits, FullLimits.decode(FullLimits.encode(limits)))
        assertEquals(emptyMap<String, Double>(), FullLimits.decode(null))
        assertEquals(emptyMap<String, Double>(), FullLimits.decode(""))
    }

    @Test fun brokenLimitsAreSkipped() {
        assertEquals(mapOf("05" to 105.0), FullLimits.decode("05:105,0C,0D:,:9,5C:NaN,2F:Infinity,11:1e99,AT Z:5,x\ny:5,04:abc"))
        assertEquals("never an endless list", 100, FullLimits.decode((1..500).joinToString(",") { "k$it:$it" }).size)
    }

    @Test fun onlyAboveTheLimitCounts() {
        assertFalse(FullLimits.over(104.0, 105.0, 0))
        assertFalse("at the limit", FullLimits.over(105.0, 105.0, 0))
        assertFalse("reads 105 on screen", FullLimits.over(105.4, 105.0, 0))
        assertTrue(FullLimits.over(106.0, 105.0, 0))
        assertTrue(FullLimits.over(14.9, 14.8, 1))
        assertFalse(FullLimits.over(14.84, 14.8, 1))
        assertTrue("a limit below zero", FullLimits.over(-19.0, -20.0, 0))
        assertFalse(FullLimits.over(-20.0, -20.0, 0))
        assertFalse("no reading", FullLimits.over(null, 105.0, 0))
        assertFalse("no limit", FullLimits.over(500.0, null, 0))
    }

    @Test fun aLimitFollowsTheUnits() {
        Units.fahrenheit = true; Units.mph = true; Units.pressure = Units.Pressure.PSI
        for ((key, typed) in listOf("05" to 221.0, "05" to 220.0, "0D" to 65.0, Boost.KEY to 14.5, "A6" to 93.2, "11" to 80.0)) {
            val saved = FullLimits.saved(key, typed)
            assertEquals("$key typed as $typed", typed, FullLimits.shown(key, saved), 0.001)
        }
        val saved = FullLimits.saved("05", 221.0)
        assertEquals(105.0, saved, 0.001)
        Units.fahrenheit = false
        assertEquals("the same limit in °C", 105.0, FullLimits.shown("05", saved), 0.001)
    }

    @Test fun everyReadingHasASensibleStepAndStart() {
        assertEquals(1.0, FullLimits.step(40.0, 120.0, 0), 0.0)
        assertEquals(1.0, FullLimits.step(0.0, 100.0, 0), 0.0)
        assertEquals(100.0, FullLimits.step(0.0, 8000.0, 0), 0.0)
        assertEquals(0.1, FullLimits.step(11.0, 15.0, 1), 1e-9)
        assertEquals(0.01, FullLimits.step(-1.0, 1.0, 2), 1e-9)
        (Pids.dashboard + Pids.extraNumbers).forEach { p ->
            val step = FullLimits.step(p.min, p.max, p.decimals); val range = FullLimits.range(p.min, p.max, p.unit, p.decimals)
            assertTrue(p.label, step > 0 && (p.max - p.min) / step in 10.0..1000.0)
            for (highest in listOf(null, p.min, p.max, p.max * 2)) {
                val start = FullLimits.suggested(p.min, p.max, p.warnAbove, highest, step, p.decimals)
                assertTrue("${p.label}: $start", start in range)
            }
        }
    }

    @Test fun aLimitStartsAtTheWarningLevelOrAboveTheHighest() {
        assertEquals(108.0, FullLimits.suggested(40.0, 120.0, 108.0, 91.0, 1.0, 0), 0.0)
        assertEquals("a tenth of the scale over the highest", 78.0, FullLimits.suggested(0.0, 100.0, null, 68.0, 1.0, 0), 0.0)
        assertEquals(100.0, FullLimits.suggested(0.0, 100.0, null, 97.0, 1.0, 0), 0.0)
        assertEquals("no reading yet", 80.0, FullLimits.suggested(0.0, 100.0, null, null, 1.0, 0), 0.0)
    }

    @Test fun theButtonsMoveByWholeSteps() {
        val r = FullLimits.range(40.0, 120.0, "°C", 0)
        assertEquals(106.0, FullLimits.move(105.0, true, 1.0, r, 0), 0.0)
        assertEquals(104.0, FullLimits.move(105.0, false, 1.0, r, 0), 0.0)
        assertEquals("it stops at the ends", 40.0, FullLimits.move(40.0, false, 1.0, r, 0), 0.0)
        assertEquals(160.0, FullLimits.move(160.0, true, 1.0, r, 0), 0.0)
        val rpm = FullLimits.range(0.0, 8000.0, "rpm", 0)
        assertEquals("from a typed number to the next round one", 6300.0, FullLimits.move(6250.0, true, 100.0, rpm, 0), 0.0)
        assertEquals(6200.0, FullLimits.move(6250.0, false, 100.0, rpm, 0), 0.0)
        var v = 14.0
        repeat(10) { v = FullLimits.move(v, true, 0.1, FullLimits.range(11.0, 15.0, "V", 1), 1) }
        assertEquals("ten small steps don't drift", 15.0, v, 0.0)
        assertEquals("not over 100 %", 100.0, FullLimits.move(100.0, true, 1.0, FullLimits.range(0.0, 100.0, "%", 0), 0), 0.0)
    }

    @Test fun bothEndsCanBeTypedInEveryUnit() {
        val keys = (Pids.dashboard + Pids.extraNumbers).map { Triple(it.hex, it.unit, it.decimals) to (it.min to it.max) } + (Triple(Boost.KEY, "kPa", 0) to (Boost.MIN to Boost.MAX))
        for (us in listOf(false, true)) for (pressure in Units.Pressure.values()) {
            Units.fahrenheit = us; Units.mph = us; Units.pressure = pressure
            for ((r, scale) in keys) {
                val (key, metric, places) = r
                val decimals = Units.decimals(key, places)
                // The drawing keeps a scale's ends as Floats.
                val range = FullLimits.range(Units.value(key, scale.first).toFloat().toDouble(), Units.value(key, scale.second).toFloat().toDouble(), Units.unit(key, metric), decimals)
                for (end in listOf(range.start, range.endInclusive)) {
                    val typed = String.format(java.util.Locale.US, "%.${decimals}f", end.toFloat()).toDouble()
                    assertTrue("$key: $typed isn't in $range", typed in range)
                }
            }
        }
    }

    @Test fun theFirstDigitTakesTheOldLimitsPlace() {
        val p = NumberPad("105", 0, false)
        assertTrue(p.fresh); assertEquals(105.0, p.value!!, 0.0)
        p.digit(1); assertEquals("1", p.text)
        p.digit(1); p.digit(2); assertEquals(112.0, p.value!!, 0.0)
        p.delete(); assertEquals("11", p.text)
        p.point(); p.minus(); assertEquals("no point or minus for this one", "11", p.text)
        val again = NumberPad("105", 0, false)
        again.delete(); assertEquals("", again.text); assertNull(again.value)
        again.digit(0); again.digit(9); assertEquals("9", again.text)
    }

    @Test fun decimalsAndNegatives() {
        val p = NumberPad("", 1, true)
        assertFalse(p.fresh)
        p.point(); assertEquals("0.", p.text)
        p.digit(5); p.digit(7); assertEquals("one decimal at most", "0.5", p.text)
        p.point(); assertEquals("0.5", p.text)
        p.minus(); assertEquals(-0.5, p.value!!, 0.0)
        p.minus(); assertEquals(0.5, p.value!!, 0.0)
        val old = NumberPad("20", 0, true)
        old.minus(); assertEquals("minus keeps the number there is", "-20", old.text)
        val lone = NumberPad("", 0, true)
        lone.minus(); assertNull("only a minus isn't a number", lone.value)
        val long = NumberPad("", 0, false)
        repeat(30) { long.digit(9) }
        assertEquals("9999999", long.text)
    }

    @Test fun lowestAndHighestSinceConnecting() {
        val e = Extremes()
        assertNull(e.low("05")); assertNull(e.high("05"))
        listOf(24.0, 60.0, 91.0, 88.0).forEach { e.note("05", it) }
        e.note("BOOST", -60.0); e.note("BOOST", Double.NaN)
        assertEquals(24.0, e.low("05")!!, 0.0); assertEquals(91.0, e.high("05")!!, 0.0)
        assertEquals(-60.0, e.low("BOOST")!!, 0.0); assertEquals(-60.0, e.high("BOOST")!!, 0.0)
        e.clear()
        assertNull(e.high("05"))
        e.note("05", 88.0)
        assertEquals("starts again from here", 88.0, e.low("05")!!, 0.0)
        // The car's screen starts one reading again and leaves the rest.
        e.note("5C", 101.0); e.clear("05")
        assertNull(e.low("05")); assertEquals(101.0, e.high("5C")!!, 0.0)
    }

    @Test fun aNewLimitIsKeptWhenTheListIsFull() {
        val full = (1..100).associate { "X$it" to 1.0 }
        val saved = FullLimits.decode(FullLimits.encode(FullLimits.with(full, "05", 105.0)))
        assertEquals(105.0, saved["05"]!!, 0.0); assertEquals(100, saved.size)
        assertEquals(emptyMap<String, Double>(), FullLimits.with(mapOf("05" to 105.0), "05", null))
    }
}
