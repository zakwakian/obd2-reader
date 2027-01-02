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

    @Test fun anythingElseIsNoScale() {
        for (bad in listOf(null, "", ":", "1", "200.0:0.0", "0.0:5.0", "NaN:100.0", "0.0:Infinity", "0.0:9999.0", "0.0:100.0:1")) assertNull(bad, BoostScale.decode(bad))
        assertEquals(BoostScale.Range(0.0, 206.8), BoostScale.decode("0.0:206.8"))
    }
}
