package com.obdreader.app.obd

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading codes when several modules answer, or when none does. */
class CodeReadTest {

    // The engine has P0133, P0420, U0123 and P0171 (4 codes, 10 bytes); the gearbox P0700, P0741, P0730 and P0A00.
    private val engine = listOf("00A", "0:430401330420", "1:C1230171AAAAAA")
    private val gearbox = listOf("00A", "0:430407000741", "1:07300A00AAAAAA")
    private val engineCodes = listOf("P0133", "P0420", "U0123", "P0171")
    private val gearboxCodes = listOf("P0700", "P0741", "P0730", "P0A00")
    private val mixed = listOf("00A", engine[1], "00A", gearbox[1], engine[2], gearbox[2])

    @After fun usualDemo() { DemoTestHooks.codes = null }

    /** The demo car, with some answers replaced. A list gives one answer per time it's asked, the last from then on. */
    private class Car(private val answers: Map<String, List<String>>, private val can: Boolean = true) : ObdTransport {
        override val name = "fake"
        val asked = mutableListOf<String>()
        private val demo = DemoTransport().also { it.open() }
        override fun open() {}
        override fun close() = demo.close()
        override fun exchange(command: String, timeoutMs: Long): String {
            asked += command
            if (!can && command == "ATDPN") return "A3\r\r"
            val list = answers[command] ?: return demo.exchange(command, timeoutMs)
            return list[minOf(asked.count { it == command } - 1, list.size - 1)] + "\r\r"
        }
    }

    private suspend fun connected(car: Car) = ElmClient(car).also { it.initialize(); car.asked.clear() }

    @Test fun aSecondModulesShortAnswerIsKept() {
        for (lines in listOf(engine + "43010700", listOf("43010700") + engine)) {
            val r = ElmParser.readDtcs(lines, "43", isCan = true)
            assertEquals((engineCodes + "P0700").toSet(), r.codes.toSet())
            assertTrue(r.complete)
        }
    }

    @Test fun twoLongAnswersOneAfterTheOther() {
        val r = ElmParser.readDtcs(engine + gearbox, "43", isCan = true)
        assertEquals(engineCodes + gearboxCodes, r.codes)
        assertTrue(r.complete)
    }

    @Test fun mixedAnswersNeverMakeUpACode() {
        val r = ElmParser.readDtcs(mixed, "43", isCan = true)
        assertFalse(r.complete)
        // Only what's certain: the codes in each module's first line.
        assertEquals(listOf("P0133", "P0420", "P0700", "P0741"), r.codes)
    }

    @Test fun differentLengthsAreToldApart() {
        // The gearbox starts while the engine is still going: each line number fits only one of them.
        val lines = listOf("010", "0:430701330420", "1:C1230171030003", "00A", "0:430407000741", "2:01030203030000")
        val r = ElmParser.readDtcs(lines + "1:07300A00AAAAAA", "43", isCan = true)
        assertEquals(listOf("P0133", "P0420", "U0123", "P0171", "P0300", "P0301", "P0302") + gearboxCodes, r.codes)
        assertTrue(r.complete)
    }

    @Test fun aLostLineIsNoticed() {
        val r = ElmParser.readDtcs(listOf("010", "0:430701330420", "2:02030300000000"), "43", isCan = true)
        assertEquals(listOf("P0133", "P0420"), r.codes)
        assertFalse(r.complete)
    }

    @Test fun aVeryLongAnswerCountsPastF() {
        // 60 codes are 122 bytes: line numbers run 0 to F, then start again at 0.
        val hex = "433C" + (1..60).joinToString("") { "%04X".format(it) }
        val lines = listOf("07A", "0:" + hex.take(12)) + hex.drop(12).chunked(14).mapIndexed { i, p -> "%X:%s".format((i + 1) % 16, p) }
        val r = ElmParser.readDtcs(lines, "43", isCan = true)
        assertEquals(60, r.codes.size); assertEquals("P0001", r.codes.first()); assertEquals("P003C", r.codes.last())
        assertTrue(r.complete)
    }

    @Test fun withAddressesOnEachLineGoesToItsModule() {
        fun check(a: String, b: String) {
            val lines = listOf("${a}100A430401330420", "${b}100A430407000741", "${a}21C1230171AAAAAA", "${b}2107300A00AAAAAA")
            val r = ElmParser.readDtcsByAddress(lines, "43")
            assertEquals(engineCodes + gearboxCodes, r.codes)
            assertTrue(r.complete)
        }
        check("7E8", "7E9")
        check("18DAF110", "18DAF118")
        // One module short, one long, and one with none.
        val r = ElmParser.readDtcsByAddress(listOf("7E8100A430401330420", "7E90443010700", "7EA024300", "7E821C1230171AAAAAA"), "43")
        assertEquals(engineCodes + "P0700", r.codes)
        assertFalse(ElmParser.readDtcsByAddress(listOf("7E8100A430401330420"), "43").complete)
        assertEquals(DtcRead.Outcome.SILENT, ElmParser.readDtcsByAddress(listOf("NO DATA"), "43").outcome)
    }

    @Test fun mixedAnswersAreAskedAgainWithAddressesOn() = runBlocking {
        DemoTestHooks.codes = DemoTestHooks.CODES_TWO_MODULES
        val car = Car(emptyMap())
        val c = connected(car)
        val r = c.readDtcs(pending = false)
        assertEquals(listOf("P0133", "P0420", "P0171", "P0700", "P0741", "P0730"), r.codes)
        assertTrue(r.complete)
        // Addresses are off again afterwards, for the live readings.
        assertEquals(listOf("03", "ATH1", "03", "ATH0"), car.asked)
    }

    @Test fun anAdapterThatCantHelpGivesTheCertainCodesOnly() = runBlocking {
        val car = Car(mapOf("03" to listOf(mixed.joinToString("\r"), "BUFFER FULL")))
        val r = connected(car).readDtcs(pending = false)
        assertEquals(listOf("P0133", "P0420", "P0700", "P0741"), r.codes)
        assertFalse(r.complete)
        assertEquals("ATH0", car.asked.last())
    }

    @Test fun anErrorIsNeverNoCodes() = runBlocking {
        for (error in listOf("CAN ERROR", "BUS BUSY", "STOPPED", "?", "UNABLE TO CONNECT", "DATA ERROR", "BUFFER FULL", "7F0311", "")) {
            val r = connected(Car(mapOf("03" to listOf(error)))).readDtcs(pending = false)
            assertEquals(error, DtcRead.Outcome.FAILED, r.outcome)
            assertEquals(CodeStatus.Told.NO, CodeStatus.told(r, null, isCan = false))
        }
        assertNull(connected(Car(mapOf("0A" to listOf("NO DATA")))).readPermanentDtcs())
        assertEquals(DtcRead.Outcome.ANSWERED, connected(Car(mapOf("03" to listOf("4300")))).readDtcs(pending = false).outcome)
    }

    @Test fun aDamagedAnswerIsNeverAllClear() {
        for (reply in listOf("43", "4300|CAN ERROR", "4300|BUFFER FULL", "4300|<DATA ERROR", "4300|4302013304<RX ERROR")) {
            val r = ElmParser.readDtcs(reply.split("|"), "43", isCan = true)
            assertFalse(reply, r.complete)
            assertTrue(reply, CodeStatus(r.codes.size, 0, lightOn = false, complete = r.complete).look != CodeStatus.Look.ALL_CLEAR)
        }
        for (reply in listOf("7E80143", "7E8024300|CAN ERROR", "7E8024300|7E90643020133<RX ERROR")) {
            assertFalse(reply, ElmParser.readDtcsByAddress(reply.split("|"), "43").complete)
        }
        assertFalse(ElmParser.readDtcs(listOf("43013300000000", "DATA ERROR"), "43", isCan = false).complete)
        // Undamaged ones still are.
        assertTrue(ElmParser.readDtcs(listOf("4300", "4300"), "43", isCan = true).complete)
        assertTrue(ElmParser.readDtcs(listOf("43000000000000"), "43", isCan = false).complete)
    }

    @Test fun aDamagedAnswerIsAskedForAgain() = runBlocking {
        // Asked again, the second module's code comes through.
        val car = Car(mapOf("03" to listOf("4300\r4302013304<RX ERROR", "7E8024300\r7E9064302013304200000")))
        val r = connected(car).readDtcs(pending = false)
        assertEquals(listOf("P0133", "P0420"), r.codes)
        assertTrue(r.complete)
        assertEquals(listOf("03", "ATH1", "03", "ATH0"), car.asked)
        // Still damaged: said so.
        assertFalse(connected(Car(mapOf("03" to listOf("4300\rCAN ERROR", "CAN ERROR")))).readDtcs(pending = false).complete)
    }

    @Test fun aHugeBrokenReplyIsReadQuickly() {
        val size = 64 * 1024
        for (line in listOf("0:4", "0:43", "1:43", "00A", "0:430401330420")) {
            val lines = List(size / (line.length + 1)) { line }
            val start = System.nanoTime()
            repeat(5) { ElmParser.readDtcs(lines, "43", isCan = true) }
            val ms = (System.nanoTime() - start) / 5_000_000
            assertTrue("$line took $ms ms", ms < 200)
        }
    }

    @Test fun aFailedReadIsTriedOnceMoreWhenAsked() = runBlocking {
        val answers = mapOf("03" to listOf("BUS BUSY", "430201330420"))
        assertEquals(listOf("P0133", "P0420"), connected(Car(answers)).readDtcs(pending = false, retry = true).codes)
        assertEquals(DtcRead.Outcome.FAILED, connected(Car(answers)).readDtcs(pending = false).outcome)
    }

    @Test fun silenceMeansNoCodesOnlyWhenTheCarBacksItUp() {
        val silent = DtcRead.unanswered(listOf("NO DATA"))
        fun counts(a: Int) = Readiness.decode(intArrayOf(a, 0x07, 0x65, 0x04))
        assertEquals(CodeStatus.Told.YES, CodeStatus.told(silent, counts(0), isCan = true))
        assertEquals(CodeStatus.Told.NO, CodeStatus.told(silent, counts(0x82), isCan = false))
        assertEquals(CodeStatus.Told.NO, CodeStatus.told(silent, null, isCan = true))
        assertEquals(CodeStatus.Told.SILENT, CodeStatus.told(silent, null, isCan = false))
    }

    @Test fun theWordsMatchWhatTheCarSaid() {
        assertEquals("Stored codes are keeping the check-engine light on.", CodeStatus(2, 0, lightOn = true).detail)
        assertEquals("A stored code is keeping the check-engine light on.", CodeStatus(1, 1, lightOn = true).detail)
        assertTrue(CodeStatus(2, 0, lightOn = false).detail.startsWith("The check-engine light is off."))
        assertFalse(CodeStatus(2, 0, lightOn = null).detail.contains("light"))
        assertFalse(CodeStatus(2, 0, lightOn = false).lightShown)
        assertTrue(CodeStatus(2, 0, lightOn = null).lightShown)
        assertFalse(CodeStatus(0, 1, lightOn = null).lightShown)
        assertEquals("Stored", CodeStatus.label(pending = false, lightOn = null))

        assertEquals(CodeStatus.Look.ALL_CLEAR, CodeStatus(0, 0, lightOn = false).look)
        assertEquals("No trouble codes", CodeStatus(0, 0, lightOn = null).title)
        // Never the green all-clear unless the car really said "none" and its light is off.
        for (s in listOf(
            CodeStatus(0, 0, lightOn = true), CodeStatus(0, 0, null, told = CodeStatus.Told.SILENT), CodeStatus(0, 0, false, complete = false),
            CodeStatus(0, 0, false, pendingRead = false),
        )) {
            assertTrue(s.look != CodeStatus.Look.ALL_CLEAR); assertTrue(s.title != "No trouble codes")
        }
        assertEquals("No stored codes", CodeStatus(0, 0, false, pendingRead = false).title)
        // On its own, where there's no line under it to say so.
        assertEquals("Check-engine light on, but no codes came back", CodeStatus(0, 0, lightOn = true).titleAlone)
        assertEquals("Some codes didn't come through", CodeStatus(0, 0, lightOn = true, complete = false).titleAlone)
        assertEquals("No trouble codes", CodeStatus(0, 0, lightOn = false).titleAlone)
    }

    @Test fun anyModulesLightCounts() {
        val gearbox = Readiness.decode(intArrayOf(0x81, 0, 0, 0))!!
        val engine = Readiness.decode(intArrayOf(0x02, 0x07, 0x65, 0x04))!!
        val r = Readiness.combine(listOf(gearbox, engine))!!
        assertTrue(r.milOn); assertEquals(3, r.codeCount); assertEquals(engine.monitors, r.monitors)
        assertNull(Readiness.combine(emptyList()))
    }

    @Test fun codesDontGoFromTheHistoryOnAPartRead() {
        val stored = CodeHistory.Kind.STORED
        val h = CodeHistory.record(emptyList(), "car", mapOf(stored to listOf("P0420", "P0133")), 1000)
        assertTrue(CodeHistory.record(h, "car", mapOf(stored to listOf("P0133")), 2000, complete = false).all { it.active })
        assertFalse(CodeHistory.record(h, "car", mapOf(stored to listOf("P0133")), 2000).all { it.active })
    }

    @Test fun waitingAnswersAreSkipped() {
        // A module asks for more time, then answers.
        val lines = listOf("7F1978", "00B", "0:5902FF511C1C", "1:0BAAAAAAAAAAAA")
        assertNull(ElmParser.extractData(lines, "7F19"))
        assertEquals(0xFF, ElmParser.extractData(lines, "5902")!![0])
        assertEquals(0x19, ElmParser.extractData(listOf("7F1911"), "7F")!![0])
    }

    @Test fun mixedLiveAnswersKeepOnlyCertainReadings() {
        val lengths = mapOf(0x0C to 2, 0x0D to 1, 0x05 to 1, 0x04 to 1)
        val lines = listOf("00A", "0:410C1AF80D40", "00A", "0:410C1AF80D41", "1:05700440AAAAAA", "1:05200410AAAAAA")
        val got = ElmParser.parseMultiPid(lines, lengths)
        assertEquals(setOf(0x0C, 0x0D), got.keys)
        assertEquals(0x40, got[0x0D]!![0])
    }
}
