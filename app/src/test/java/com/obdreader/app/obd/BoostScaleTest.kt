package com.obdreader.app.obd

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the boost gauge starts and ends, as the user sets it. */
class BoostScaleTest {
    private val units = Units.pressure
    @After fun putBack() { Units.pressure = units }

    private fun inEveryUnit(check: (Units.Pressure) -> Unit) = Units.Pressure.values().forEach { Units.pressure = it; check(it) }

    @Test fun theUsualScalesInTheUnitsChosen() {
        val words = mutableListOf<String>()
        inEveryUnit { words += listOf(BoostScale.shown(BoostScale.STANDARD), BoostScale.petrol, BoostScale.diesel).map { BoostScale.text(it) } }
        assertEquals(listOf(
            "\u2212100 to 150 kPa", "\u2212100 to 100 kPa", "0 to 200 kPa",
            "\u221215 to 22 psi", "\u221215 to 15 psi", "0 to 30 psi",
            "\u22121.0 to 1.5 bar", "\u22121.0 to 1.0 bar", "0.0 to 2.0 bar",
        ), words)
    }

    /** What's set comes back the same, also after a restart, and keeps the gauge's own numbers round. */
    @Test fun whatIsSetComesBack() = inEveryUnit { u ->
        for (s in listOf(BoostScale.petrol, BoostScale.diesel, BoostScale.Shown(BoostScale.startRange(5.0).start, BoostScale.endRange(0.0).endInclusive), BoostScale.Shown(0.0, BoostScale.endRange(0.0).start))) {
            val back = BoostScale.decode(BoostScale.encode(BoostScale.saved(s)))
            assertEquals("$u $s", s, back?.let { BoostScale.shown(it) })
            assertEquals(s.end, Units.value(Boost.KEY, back!!.end), 0.001)
        }
    }

    @Test fun anotherUnitShowsTheSameScale() {
        Units.pressure = Units.Pressure.PSI
        val diesel = BoostScale.saved(BoostScale.diesel)
        Units.pressure = Units.Pressure.KPA
        assertEquals("0 to 207 kPa", BoostScale.text(BoostScale.shown(diesel)))
        Units.pressure = Units.Pressure.BAR
        assertEquals("0.0 to 2.1 bar", BoostScale.text(BoostScale.shown(diesel)))
    }

    @Test fun theStandardScaleIsNotRounded() {
        Units.pressure = Units.Pressure.PSI
        assertEquals(BoostScale.STANDARD, BoostScale.saved(BoostScale.Shown(-15.0, 22.0)))
        assertEquals(BoostScale.Range(Boost.MIN, Boost.MAX), BoostScale.STANDARD)
    }

    /** Stepping either end as far as it goes stays within what can be saved, and the ends never meet. */
    @Test fun theEndsNeverMeetOrLeaveTheScale() = inEveryUnit { u ->
        var s = BoostScale.shown(BoostScale.STANDARD)
        repeat(700) {
            s = s.copy(start = FullLimits.move(s.start, true, BoostScale.step, BoostScale.startRange(s.end), BoostScale.decimals))
            assertTrue("$u $s", BoostScale.decode(BoostScale.encode(BoostScale.saved(s))) != null)
        }
        repeat(700) { s = s.copy(end = FullLimits.move(s.end, true, BoostScale.step, BoostScale.endRange(s.start), BoostScale.decimals)) }
        repeat(700) { s = s.copy(start = FullLimits.move(s.start, false, BoostScale.step, BoostScale.startRange(s.end), BoostScale.decimals)) }
        assertEquals("$u", s, BoostScale.decode(BoostScale.encode(BoostScale.saved(s)))?.let { BoostScale.shown(it) })
        assertEquals(BoostScale.Shown(BoostScale.startRange(5.0).start, BoostScale.endRange(0.0).endInclusive), s)
    }

    /** Boost's limit goes by its own range, whatever the gauge is set to, and a new one starts over the highest so far. */
    @Test fun theLimitDoesNotFollowTheGauge() {
        Units.pressure = Units.Pressure.PSI
        for (gauge in listOf(BoostScale.petrol, BoostScale.diesel, BoostScale.shown(BoostScale.STANDARD))) {
            val scale = LimitScale(Boost.KEY, gauge.start, gauge.end, "psi", 1)
            assertEquals(-15.0..80.0, scale.range)
            assertEquals(33.1, scale.move(33.0, true), 1e-9)
            assertTrue("$gauge", scale.suggested(null, 32.0) > 32.0)
            assertEquals(80.0, scale.suggested(null, 79.9), 0.0)
            assertEquals("no reading yet", 14.6, scale.suggested(null, null), 0.11)
        }
        // Every other reading's goes by its scale, as it did.
        val coolant = LimitScale("05", 40.0, 120.0, "\u00b0C", 0)
        assertEquals(FullLimits.range(40.0, 120.0, "\u00b0C", 0), coolant.range)
        assertEquals(120.0, coolant.suggested(null, 119.0), 0.0)
        assertEquals(106.0, coolant.move(105.0, true), 0.0)
    }

    /** Ends only a hand-edited backup could hold still open in the sheet, where both can be moved. */
    @Test fun anyScaleKeptCanBeMoved() = inEveryUnit { u ->
        for (kept in listOf("535.0:560.0", "-104.0:-79.0", "-104.0:560.0", "100.0:125.0")) {
            val s = BoostScale.shown(BoostScale.decode(kept)!!)
            val from = BoostScale.startRange(s.end); val to = BoostScale.endRange(s.start)
            assertTrue("$u $kept $s", s.start in from && s.end in to)
            for (up in listOf(true, false)) { FullLimits.move(s.start, up, BoostScale.step, from, BoostScale.decimals); FullLimits.move(s.end, up, BoostScale.step, to, BoostScale.decimals) }
        }
    }

    @Test fun anythingElseIsNoScale() {
        for (bad in listOf(null, "", ":", "1", "200.0:0.0", "0.0:5.0", "NaN:100.0", "0.0:Infinity", "0.0:9999.0", "0.0:100.0:1")) assertNull(bad, BoostScale.decode(bad))
        assertEquals(BoostScale.Range(0.0, 206.8), BoostScale.decode("0.0:206.8"))
    }
}
