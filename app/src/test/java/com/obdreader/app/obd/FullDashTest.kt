package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full screen dashboard's layouts and the readings they show. */
class FullDashTest {

    private val any: (String) -> Boolean = { true }

    @Test fun everyLayoutStartsWithReadingsTheAppHas() {
        FullDash.Layout.values().forEach { l ->
            assertEquals("${l.id}: no reading twice", l.count, l.defaults.toSet().size)
            l.defaults.forEach { k -> assertTrue("${l.id}: $k", k == "VOLT" || k == Boost.KEY || Pids.dashboard.any { it.hex == k }) }
        }
        assertEquals(listOf(6, 8, 5, 4, 4), FullDash.Layout.values().map { it.count })
    }

    @Test fun theFirstLayoutUntilOneIsChosen() {
        assertEquals(FullDash.Layout.DIAL, FullDash.layout(null))
        assertEquals(FullDash.Layout.DIAL, FullDash.layout("graphs"))
        FullDash.Layout.values().forEach { assertEquals(it, FullDash.layout(it.id)) }
    }

    @Test fun savedReadingsComeBack() {
        val l = FullDash.Layout.ROUND
        assertEquals(l.defaults, FullDash.readings(l, null, any))
        assertEquals(listOf("0C", "0D", "VOLT", "05"), FullDash.readings(l, "0C,0D,VOLT,05", any))
    }

    @Test fun readingsTheCarDoesntOfferMakeWay() {
        val l = FullDash.Layout.ROUND
        // Gearbox temp was chosen on another make: one of the layout's own that isn't shown yet takes its place.
        assertEquals(listOf("5C", "05", "0D", "VOLT"), FullDash.readings(l, "5C,SCVT,0D,VOLT", { it != "SCVT" }))
        // Repeats and a list cut short are filled the same way, always with as many as the layout holds.
        for (saved in listOf("", ",,,", "05", "05,05,05,05", "VOLT,5C", "x,y,z,w,05,0C")) {
            val out = FullDash.readings(l, saved) { it in setOf("05", "5C", "VOLT", Boost.KEY, "0C") }
            assertEquals(saved, l.count, out.toSet().size)
        }
    }

    @Test fun pickingAReadingAlreadyShownSwapsThem() {
        val list = listOf("05", "2F", "VOLT", "5C")
        assertEquals(listOf("05", "0D", "VOLT", "5C"), FullDash.pick(list, 1, "0D"))
        assertEquals(listOf("5C", "2F", "VOLT", "05"), FullDash.pick(list, 0, "5C"))
        assertEquals(list, FullDash.pick(list, 2, "VOLT"))
        assertEquals(list, FullDash.pick(list, 9, "0D"))
    }

    @Test fun longNamesAreShortenedButNeverMixedUp() {
        fun short(key: String) = FullDash.shortName(key, Pids.byHex(key)!!.label)
        assertEquals("Battery", FullDash.shortName("VOLT", "Battery"))
        assertEquals("Catalyst temp B1S2", short("3E"))
        assertEquals("Short-term trim B2", short("08"))
        assertEquals("Fuel rail (abs.)", short("59"))
        assertEquals("O2 voltage B4S1", FullDash.shortName("1A", "O2 sensor, bank 4 sensor 1 voltage"))
        val all = (Pids.dashboard + Pids.extraNumbers).map { it.hex to short(it.hex) }
        all.forEach { (k, s) -> assertTrue("$k: $s", s.length in 2..21) }
        assertEquals("no two alike", all.size, all.map { it.second }.toSet().size)
    }

    @Test fun thePreviewsDriveStaysOnEveryScale() {
        val keys = Pids.dashboard.map { it.hex } + "VOLT" + Boost.KEY + Pids.extraNumbers.map { it.hex }
        for (i in 0..600) for (k in keys) {
            val v = FullDash.sample(k, i / 5.0)
            assertTrue("$k at ${i / 5.0} s: $v", v in 0.0..1.0)
        }
        // It moves, and engine speed stays under a usual redline.
        assertTrue((0..60).map { FullDash.sample(FullDash.SPEED, it.toDouble()) }.let { it.max() - it.min() } > 0.2)
        assertTrue((0..600).all { FullDash.sample(FullDash.RPM, it / 5.0) * 8000 < 6000 })
    }
}
