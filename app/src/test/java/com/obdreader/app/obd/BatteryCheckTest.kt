package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryCheckTest {
    /** Ignition on for [offS] seconds at [rest] V, a 1 s crank dipping to [dip] V, then running at 14.2 V. */
    private fun start(w: BatteryCheck.Watch, rest: Double, dip: Double, offS: Int = 8): BatteryCheck.Result? {
        var t = 0L; var r: BatteryCheck.Result? = null
        repeat(offS * 4) { w.update(t, rest, 0.0); t += 250 }
        listOf(dip + 0.4, dip, dip + 0.2, dip + 0.6).forEach { v -> w.update(t, v, 220.0); t += 250 }
        repeat(8) { r = r ?: w.update(t, 14.2, 900.0); t += 250 }
        return r
    }

    @Test
    fun aHealthyStart() {
        val r = start(BatteryCheck.Watch(), 12.6, 10.4)!!
        assertEquals(12.6, r.restingV, 0.01)
        assertEquals(10.4, r.crankingV, 0.01)
        assertEquals(BatteryCheck.Rating.GOOD, r.rating)
    }

    @Test
    fun aWeakBattery() {
        assertEquals(BatteryCheck.Rating.WEAK, start(BatteryCheck.Watch(), 12.3, 9.1)!!.rating)
        assertEquals(BatteryCheck.Rating.FAIR, start(BatteryCheck.Watch(), 12.4, 9.8)!!.rating)
    }

    @Test
    fun connectingToARunningEngineGivesNothing() {
        val w = BatteryCheck.Watch()
        var t = 0L
        repeat(20) { assertNull(w.update(t, 14.1, 850.0)); t += 250 }
    }

    @Test
    fun keepsAHistory() {
        val a = BatteryCheck.Result(1, 12.6, 10.4); val b = BatteryCheck.Result(2, 12.5, 10.1)
        val h = BatteryCheck.addToHistory(BatteryCheck.addToHistory(null, a), b)
        assertEquals(listOf(2L, 1L), BatteryCheck.parseHistory(h).map { it.atMs })
        assertNotNull(BatteryCheck.decode(a.encode()))
    }

    @Test fun `the demo car's start is measured, however long connecting takes`() {
        for (connectingMs in listOf(0L, 3_000L, 60_000L)) {
            var now = 1_000_000L
            val demo = DemoTransport(clock = { now }).apply { open() }
            demo.exchange("ATZ", 1_000)
            now += connectingMs
            demo.exchange("0100", 1_000) // which readings it has: asked while connecting
            now += connectingMs
            val watch = BatteryCheck.Watch()
            var result: BatteryCheck.Result? = null
            var turns = 0
            while (result == null && turns++ < 40) {
                val rpm = demo.exchange("010C", 1_000).trim().removePrefix("410C").toInt(16) / 4.0
                val volts = demo.exchange("ATRV", 1_000).trim().removeSuffix("V").toDouble()
                result = watch.update(now, volts, rpm)
                now += 400
            }
            assertEquals("connecting took $connectingMs ms", 12.6, result?.restingV ?: 0.0, 0.01)
            assertTrue(result!!.crankingV in 10.0..10.8)
        }
    }
}
