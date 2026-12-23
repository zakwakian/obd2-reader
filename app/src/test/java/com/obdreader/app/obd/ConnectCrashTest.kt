package com.obdreader.app.obd

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #59: an OBDLink LX on a 2017 Mercedes-Benz E 43 AMG, Samsung phone. The app closed during
 * the protocol search. These check the connection never takes the app down with it, and that the
 * crash report it keeps has no VIN in it.
 */
class ConnectCrashTest {

    /**
     * An OBDLink LX (STN chip, says "ELM327 v1.4b") on a W213 E-Class: ISO 15765-4 CAN 11-bit
     * 500 kbaud, with the engine and gearbox computers both answering, echo and spaces on until
     * told otherwise, as the real adapter does after ATZ.
     */
    private class ObdLinkLxOnE43(val vin: String = "WDDZF6EB1HA000000") : ObdTransport {
        override val name = "OBDLink LX"
        var echo = true
        var spaces = true
        val sent = mutableListOf<String>()
        /** Commands the adapter is too busy to answer (an STN still finishing the last protocol's search). */
        var busy: (String) -> Boolean = { false }
        override fun open() {}
        override fun close() {}
        override fun exchange(command: String, timeoutMs: Long): String {
            val cmd = command.replace(" ", "").uppercase()
            sent += cmd
            if (busy(cmd)) throw AdapterTimeoutException("No reply to '$command'")
            fun sp(s: String) = if (spaces) s.chunked(2).joinToString(" ") else s
            val vinHex = vin.map { String.format("%02X", it.code) }.joinToString("")
            val body = when {
                cmd == "ATZ" -> { echo = true; spaces = true; "\r\rELM327 v1.4b" }
                cmd == "ATE0" -> { echo = false; "OK" }
                cmd == "ATS0" -> { spaces = false; "OK" }
                cmd == "ATI" -> "ELM327 v1.4b"
                cmd == "ATDPN" -> "A6"
                cmd == "ATRV" -> "12.6V"
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> sp("4100BE3FA813") + "\r" + sp("410098180001")
                cmd == "0120" -> sp("4120A007B011") + "\r" + sp("412080000000")
                cmd == "0140" -> sp("4140FED08400")
                cmd == "0902" -> "014\r0:" + sp("490201" + vinHex.take(6)) + "\r1:" + sp(vinHex.substring(6, 20)) + "\r2:" + sp(vinHex.substring(20))
                cmd == "03" -> sp("43010300")
                cmd == "07" -> sp("4700") + "\r" + sp("4700")
                cmd == "0A" -> sp("4A00")
                cmd == "010C" -> sp("410C0FA0")
                cmd == "010D" -> sp("410D00")
                cmd.startsWith("01") -> "NO DATA"
                else -> "?"
            }
            return (if (echo) "$command\r" else "") + body + "\r\r"
        }
    }

    private val e43 = VehicleCatalog.Car("Mercedes-Benz", 2017, "E-Class", "3.0 V6 turbo")

    @Test
    fun obdLinkLxFindsTheE43OnCan() = runBlocking {
        val lx = ObdLinkLxOnE43()
        val c = ElmClient(lx)
        val info = c.initialize(carOrder = VehicleCatalog.recommend(e43).order)
        assertEquals("6", info.protocolCode)
        assertTrue(info.summary, info.summary.startsWith("ELM327 v1.4b"))
        assertTrue(c.isCan)
        assertTrue(c.identified)
        // Both computers' supported lists count, and the VIN comes through the STN's framed reply.
        assertTrue(0x0C in c.supportedPids()!!)
        assertEquals(lx.vin, c.readVin())
        assertEquals(listOf("P0300"), c.readDtcs(pending = false).codes)
        assertEquals(1000.0, c.readPid(Pids.dashboard.first { it.number == Pids.RPM })!!, 0.1)
        // Read-only: nothing but adapter settings and read services went to the car.
        assertTrue(lx.sent.all { ReadOnlyGuard.isAllowed(it) })
    }

    @Test
    fun aProtocolTheBusyAdapterMissesIsSkippedNotTheEndOfTheSearch() = runBlocking {
        val lx = ObdLinkLxOnE43()
        // The first protocol change gets no reply in time: the search goes on to the next one.
        var first = true
        lx.busy = { cmd -> cmd.startsWith("ATSP") && first.also { first = false } }
        val info = ElmClient(lx).initialize(carOrder = VehicleCatalog.recommend(e43).order)
        assertEquals("6", info.protocolCode)
    }

    @Test
    fun anErrorInsideAConnectionEndsItWithAMessageInsteadOfClosingTheApp() = runTest {
        val loop = ReconnectLoop<Int>(
            now = { testScheduler.currentTime },
            mayRetry = { false },
            startedByApp = false,
            neverWorks = { false },
            freshLink = { null },
            waiting = {},
        )
        val closed = mutableListOf<Int>()
        val end = loop.run(1, { _, _ -> throw StackOverflowError() }, { closed += it })
        assertTrue(end is ReconnectLoop.End.Stopped)
        val error = (end as ReconnectLoop.End.Stopped).error
        assertTrue(error is UnexpectedError)
        assertTrue(error!!.message!!, error.message!!.contains("Tap Connect to try again"))
        assertEquals(listOf(1), closed) // the link is still closed
    }

    @Test
    fun crashReportHasNoVin() {
        val vin = "WDDZF6EB1HA000000"
        val log = listOf(
            "> ATZ  < ELM327 v1.4b",
            "> 0902  < 014 | 0:490201574444 | 1:5A463645423148 | 2:41303030303030",
            "= VIN: $vin",
            "> 0100  < 4100BE3FA813",
        )
        val facts = CrashReport.Facts("2.5.21 (build 1)", "16 (API 36)", "samsung SM-S947B", "Talking to the car…. Trying ISO 15765-4 CAN (11-bit, 500 kbaud)…", "OBDLink LX", "2017 Mercedes-Benz E-Class", "29 Nov 2026")
        val trace = "java.lang.IllegalStateException: bad VIN $vin\n\tat com.obdreader.app.Foo.bar(Foo.kt:1)"
        val text = CrashReport.build(facts, trace, log, listOf(vin))
        assertFalse(text, text.contains(vin))
        assertFalse(text, text.contains("WDDZF6"))
        assertFalse(text, text.contains("5A463645423148")) // the raw VIN reply
        assertTrue(text.contains("OBDLink LX"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("> 0100  < 4100BE3FA813"))
        assertNotNull(text.lines().firstOrNull { it.startsWith("Connection: Talking to the car") })
        // The connection line and the car line are scrubbed too.
        val other = "1M8GDM9AXKP042788"
        val leaky = CrashReport.build(facts.copy(state = "Couldn't connect. VIN $other didn't match", car = "Car $other"), "x", emptyList(), emptyList())
        assertFalse(leaky, leaky.contains(other))
    }

    @Test
    fun crashReportKeepsOnlyTheLogsLastLines() {
        val log = (1..1000).map { "> 010C  < 410C0FA$it" }
        val facts = CrashReport.Facts("v", "a", "p", null, null, null, "t")
        val text = CrashReport.build(facts, "x".repeat(50_000), log, emptyList())
        assertFalse(text.contains("410C0FA700\n"))
        assertTrue(text.contains("410C0FA1000"))
        assertTrue(text.length < 50_000)
    }

    @Test
    fun crashReportScrubsTheConnectionLineAndCapsLongLines() {
        val vin = "WDDZF6EB1HA000000"
        val state = "Talking to the car…. Adapter said: VIN $vin " + "x".repeat(2_000)
        val facts = CrashReport.Facts("v", "a", "p", state, "OBDLink LX", null, "t")
        // A trace whose VIN sits right at the trim edge must still be hidden.
        val trace = "at Foo.bar ".repeat(CrashReport.MAX_TRACE_CHARS / 10) + "bad VIN " + vin
        val log = listOf("> ATI  < " + "z".repeat(64_000))
        val text = CrashReport.build(facts, trace, log, emptyList())
        assertFalse(text, text.contains(vin))
        assertFalse(text, text.contains("WDDZF6EB"))
        val conn = text.lines().first { it.startsWith("Connection: ") }
        assertTrue(conn.length <= "Connection: ".length + CrashReport.MAX_STATE_CHARS)
        assertTrue(text.lines().all { it.length <= CrashReport.MAX_TRACE_CHARS })
        assertTrue(text.lines().filter { it.startsWith("> ATI") }.all { it.length <= CrashReport.MAX_LINE_CHARS })
    }
}
