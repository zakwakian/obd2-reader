package com.obdreader.app.obd

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Boost on cars that leave out PID 0B, as many turbo diesels do. The PID 70 answers are ones real cars
 * gave (Mercedes-Benz and Ram diesels), from the OBDb project's recordings (github.com/OBDb, CC BY-SA 4.0).
 */
class BoostStandInTest {

    /** A CAN car that lists [pids], each with its data bytes in hex, and answers several in one request. */
    private class Car(private val pids: Map<Int, String>) : ObdTransport {
        override val name = "car"
        val asked = mutableListOf<String>()
        override fun open() {}
        override fun close() {}

        override fun exchange(command: String, timeoutMs: Long): String {
            asked += command
            return when {
                command == "ATI" -> "ELM327 v1.5"
                command == "ATDPN" -> "A6"
                command == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
                command.startsWith("AT") || command.startsWith("ST") -> "OK"
                command.startsWith("01") -> {
                    val wanted = command.drop(2).chunked(2).map { it.toInt(16) }
                    val data = wanted.mapNotNull { n -> (if (n % 0x20 == 0) listed(n) else pids[n])?.let { String.format("%02X", n) + it } }.joinToString("")
                    if (data.isEmpty()) "NO DATA" else framed("41$data")
                }
                else -> "NO DATA"
            } + "\r\r"
        }

        private fun listed(base: Int): String? {
            if (base > 0 && pids.keys.none { it > base }) return null
            var bits = 0L
            for (i in 1..32) if (base + i in pids || (i == 32 && pids.keys.any { it > base + 32 })) bits = bits or (1L shl (32 - i))
            return String.format("%08X", bits)
        }

        /** As the adapter shows it with headers off: one line, or a length and numbered lines. */
        private fun framed(hex: String): String {
            if (hex.length <= 14) return hex
            val rest = hex.drop(12).chunked(14)
            return (listOf(String.format("%03X", hex.length / 2), "0:" + hex.take(12)) +
                rest.mapIndexed { i, part -> String.format("%X:", (i + 1) % 16) + part.padEnd(14, 'A') }).joinToString("\r")
        }
    }

    private val basics = mapOf(0x04 to "40", 0x05 to "7B", 0x0C to "0BB8", 0x0D to "00", 0x11 to "D8", 0x33 to "63")
    private fun pressure(data: String) = data.chunked(2).map { it.toInt(16) }.toIntArray()
    private val boost = CarCoverage.STAND_INS.first { it.pid.number == 0x70 }
    private val manifold = CarCoverage.STAND_INS.first { it.pid.number == 0x87 }

    /** A car that leaves PID 0B out of its list but answers it all the same. */
    private fun unlisted(vararg more: Pair<Int, String>): List<Int> = runBlocking {
        val c = ElmClient(Car(basics + more))
        c.initialize()
        CarCoverage.chooseStandIns(c, c.supportedPids()!!, setOf(0x0B)).filter { it.forHex == "0B" }.map { it.pid.number }
    }

    /** Rounds of live reading with only [onScreen] graphed, as polled beside a slower job; how often the ignition looks off. */
    private fun falseOffs(car: Car, standIn: Pid, onScreen: String, extras: List<Pid> = emptyList()): Int = runBlocking {
        val c = ElmClient(car)
        c.initialize()
        val forHex = CarCoverage.STAND_INS.first { it.pid.hex == standIn.hex }.forHex
        val pids = Pids.dashboard.filter { it.number in basics && it.hex != forHex } + standIn
        val plan = LivePlan(pids, extras); val reads = LiveReads(startMulti = true); val watch = IgnitionWatch(); val check = ChargePressureCheck()
        val signs = IgnitionSigns(extras.map { it.hex }.toSet(), setOf(standIn.hex))
        var offs = 0
        repeat(60) {
            val round = plan.next(LivePlan.asked(setOf(onScreen), mapOf(standIn.hex to forHex)), emptySet(), reads.multi, busy = true)
            var answered = 0; val values = mutableMapOf<String, Double?>()
            reads.read(c, round.live, values) { part ->
                val usable = part.mapValues { (k, v) -> if (k == "70") check.check(v, 700.0) else v }
                if (check.relative) signs.useless("70")
                if (usable[standIn.hex] != null) signs.answered(standIn.hex)
                answered += usable.values.count { it != null }
            }
            if (signs.count(round.live) && watch.cycle(answered, values.size)) offs++
        }
        offs
    }

    @Test fun aStandInThatNeverAnswersIsNotTheIgnitionGoingOff() {
        // Listed and silent, or the boost alone: graphed by itself, it's all that's asked for.
        assertEquals(0, falseOffs(Car(basics), manifold.pid, "BOOST"))
        assertEquals(0, falseOffs(Car(basics + (0x70 to "02000000070000000000")), boost.pid, "BOOST"))
        val pedal = CarCoverage.STAND_INS.first { it.pid.number == 0x49 }
        assertEquals(0, falseOffs(Car(basics - 0x11), pedal.pid, "11"))
        // One that does answer, and one that isn't a stand-in, still count.
        val signs = IgnitionSigns(setOf("1F"), setOf("70", "49"))
        val rpm = Pids.byHex("0C")!!
        assertTrue(signs.count(listOf(boost.pid, rpm)))
        assertTrue(!signs.count(listOf(boost.pid, pedal.pid)))
        signs.answered("70")
        assertTrue(signs.count(listOf(boost.pid)))
        signs.useless("70")
        assertTrue(!signs.count(listOf(boost.pid)))
    }

    @Test fun manifoldPressureAnsweredUnlistedOnlyGivesWayToAReadingThatWorks() {
        assertEquals(listOf(0x70), unlisted(0x70 to "030B130B9F0000000000"))
        assertEquals(listOf(0x87), unlisted(0x87 to "010C600000"))
        assertEquals(emptyList<Int>(), unlisted(0x87 to "0000000000"))
        // 87 is listed here, but says nothing.
        val silent = object : ObdTransport {
            val car = Car(basics + (0x87 to "010C600000"))
            override val name = "car"
            override fun open() {}
            override fun close() {}
            override fun exchange(command: String, timeoutMs: Long) = if (command.startsWith("0187")) "NO DATA\r\r" else car.exchange(command, timeoutMs)
        }
        runBlocking {
            val c = ElmClient(silent); c.initialize()
            val supported = c.supportedPids()!!
            assertEquals(emptyList<CarCoverage.StandIn>(), CarCoverage.chooseStandIns(c, supported, setOf(0x0B)).filter { it.forHex == "0B" })
            assertEquals("the only one there is", listOf(0x87), CarCoverage.chooseStandIns(c, supported).filter { it.forHex == "0B" }.map { it.pid.number })
        }
        // And it comes back when the turbo's own pressure turns out to be the boost alone.
        assertEquals(listOf("0C", "0B"), CarCoverage.withoutTurboPressure(listOf(Pids.byHex("0C")!!, boost.pid)).map { it.hex })
    }

    /** A recording made with the readings grouped one way plays back with them grouped another. */
    @Test fun aRecordedTurbosPressurePlaysBackInAnyGroup() = runBlocking {
        fun exchange(c: String, r: String) = ReplyRecording.Exchange(c, r.split("\r"))
        val car = Car(basics + (0x70 to "030B130B9F0000000000"))
        fun recorded(vararg asked: String) = ReplyRecording.Recording(null, null, null, asked.map { exchange(it, car.exchange(it, 0).trim()) })
        for (r in listOf(recorded("010C", "010D", "0170"), recorded("010C0D70"), recorded("010D70", "010C"))) {
            val c = ElmClient(ReplayTransport(r, "test").also { it.open() })
            val got = c.readPids(listOf(Pids.byHex("0D")!!, Pids.byHex("0C")!!, boost.pid))
            assertEquals(92.96875, got[boost.pid]!!, 1e-9)
            assertEquals(750.0, got[Pids.byHex("0C")!!]!!, 1e-9)
        }
    }

    private fun chosen(vararg more: Pair<Int, String>): List<Int> = runBlocking {
        val c = ElmClient(Car(basics + more))
        c.initialize()
        CarCoverage.chooseStandIns(c, c.supportedPids()!!).filter { it.forHex == "0B" }.map { it.pid.number }
    }

    @Test fun aMercedesDieselsBoostFollowsItsTurbo() = runBlocking {
        for ((answer, kpa) in listOf("030B130B9F0000000000" to 92.96875, "031AAC1B3F0000000000" to 217.96875)) {
            val c = ElmClient(Car(basics + (0x70 to answer)))
            c.initialize()
            val supported = c.supportedPids()!!
            assertTrue(0x0B !in supported && 0x70 in supported)
            val pid = CarCoverage.chooseStandIns(c, supported).first { it.forHex == "0B" }.pid
            // On its own, and in one request with the other live readings.
            assertEquals(kpa, c.readPid(pid)!!, 1e-9)
            val together = c.readPids(Pids.dashboard.filter { it.hex in setOf("0C", "0D", "04") } + pid)
            assertEquals(4, together.size)
            assertEquals(kpa, together[pid]!!, 1e-9)
            assertEquals(kpa - 99, Boost.from(kpa, 99.0), 1e-9)
        }
    }

    @Test fun theDemoCarCanBeATurboDiesel() = runBlocking {
        DemoTestHooks.turboDiesel = true
        try {
            val c = ElmClient(DemoTransport().also { it.open() })
            c.initialize()
            val supported = c.supportedPids()!!
            assertTrue(0x0B !in supported && 0x70 in supported && 0xA6 in supported)
            val pid = CarCoverage.chooseStandIns(c, supported).first { it.forHex == "0B" }.pid
            assertTrue(c.readPid(pid)!! in 99.0..231.0)
            assertNull(c.readPid(Pids.byHex("0B")!!))
        } finally {
            DemoTestHooks.turboDiesel = false
        }
    }

    @Test fun theManifoldsOwnReadingComesFirst() {
        assertEquals(listOf(0x87), chosen(0x70 to "030B130B9F0000000000", 0x87 to "010C600000"))
        assertEquals(listOf(0x70), chosen(0x70 to "030B130B9F0000000000"))
        assertEquals(emptyList<Int>(), chosen(0x0B to "63", 0x70 to "030B130B9F0000000000"))
        assertEquals(emptyList<Int>(), chosen())
    }

    @Test fun oneListedWithoutItsSensorIsPassedOver() {
        // A Toyota's 70 has only the pressure asked for; its 87 has the one measured.
        assertEquals(listOf(0x87), chosen(0x70 to "010C4F00000000000000", 0x87 to "010C600000"))
        assertEquals(listOf(0x70), chosen(0x70 to "030B130B9F0000000000", 0x87 to "0000000000"))
        assertEquals(emptyList<Int>(), chosen(0x70 to "010C4F00000000000000"))
    }

    @Test fun eitherSensorCounts() {
        assertEquals(99.0, manifold.pid.decode(pressure("010C600000")), 1e-9)
        assertEquals(99.0, manifold.pid.decode(pressure("0200000C60")), 1e-9)
        assertTrue(manifold.pid.decode(pressure("0000000000")).isNaN())
        assertEquals(99.0, boost.pid.decode(pressure("1000000000" + "00000C6000")), 1e-9)
        assertTrue(boost.pid.decode(pressure("010C4F00000000000000")).isNaN())
    }

    @Test fun boostAloneIsNotShownAsManifoldPressure() {
        // A Ram diesel at idle and at 1,300 rpm: 0.2 and 19 kPa, which no absolute pressure can be.
        val check = ChargePressureCheck()
        for (answer in listOf("02000000070000000000", "020000025B0000000000", "02000000070000000000", "020000025B0000000000")) {
            assertNull(check.check(boost.pid.decode(pressure(answer)), 700.0))
        }
        assertTrue(!check.relative)
        assertNull(check.check(0.2, 700.0))
        assertTrue(check.relative)
        // And so not under load either, where it could pass for one.
        assertNull(check.check(150.0, 2500.0))
    }

    @Test fun aSensorNotAwakeYetIsWaitedFor() {
        val check = ChargePressureCheck()
        repeat(20) { assertNull(check.check(1.97, 0.0)) }
        repeat(3) { assertNull(check.check(1.97, 800.0)) }
        assertEquals(99.0, check.check(99.0, 800.0)!!, 0.0)
        assertNull(check.check(1.97, 800.0))
        assertEquals(212.0, check.check(212.0, 2500.0)!!, 0.0)
        assertTrue(!check.relative)
    }

    @Test fun whatIsOnScreenIsAskedForEveryTurn() {
        val standIns = mapOf("70" to "0B", "49" to "11")
        assertEquals(setOf("BOOST", "0B", "70"), LivePlan.asked(setOf("BOOST"), standIns))
        assertEquals(setOf("0C", "11", "49"), LivePlan.asked(setOf("0C", "11"), standIns))
        assertEquals(setOf("BOOST", "0B"), LivePlan.asked(setOf("BOOST"), emptyMap()))
        assertEquals(emptySet<String>(), LivePlan.asked(emptySet(), standIns))
        val plan = LivePlan(Pids.dashboard.filter { it.hex != "0B" } + boost.pid, emptyList())
        repeat(5) { assertEquals(listOf("70"), plan.next(LivePlan.asked(setOf("BOOST"), standIns), emptySet(), true).live.map { it.hex }) }
    }
}
