package com.obdreader.app.obd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The engine speed on screen must never wait long behind anything else the app asks the car: the
 * slower readings, the regular code check, a reply that never comes. Uses an adapter that takes as
 * long as a real Bluetooth LE one would, on a clock of its own, so the test itself is quick.
 */
class LiveLagTest {

    /** The demo car behind a slow adapter. Times are in ms of [clock], which only moves when it answers. */
    private class SlowAdapter(private val multi: Boolean = true, private val refuse: Set<String> = emptySet()) : ObdTransport {
        override val name = "slow"
        @Volatile var clock = 0L
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        /** The requests (by number, from 0) whose reply never comes. */
        var lose: (Int, String) -> Boolean = { _, _ -> false }
        var live = 0
        private val demo = DemoTransport(clock = { 60_000 + clock }).also { it.open() }

        override fun open() {}
        override fun close() = demo.close()

        override fun exchange(command: String, timeoutMs: Long): String {
            asked += command
            val several = command.startsWith("01") && command.length > 5
            if (command.startsWith("01") && lose(live++, command)) {
                clock += timeoutMs + LATE_REPLY_WAIT_MS
                throw AdapterTimeoutException("lost")
            }
            if (several && (!multi || command in refuse)) { clock += 250; return "NO DATA\r\r" }
            clock += when {
                command.startsWith("AT") -> 46L
                several -> 160L
                command.startsWith("01") -> 100L
                else -> 450L // codes: the adapter waits to see whether more modules answer
            }
            return demo.exchange(command, timeoutMs)
        }
    }

    private val focus = setOf("0C", "0D", "11", "04", "0B", "10")
    private val extras = Pids.extra.take(18)

    /** Polls as the app does for [rounds] rounds with a code check beside it, and gives the waits between engine speeds. */
    private fun waits(adapter: SlowAdapter, rounds: Int = 50, focused: Set<String> = focus): List<Long> = runBlocking {
        val c = ElmClient(adapter)
        c.initialize()
        val reads = LiveReads(startMulti = true)
        val plan = LivePlan(Pids.dashboard, extras)
        val at = mutableListOf<Long>()
        var check: Job? = null
        repeat(rounds) { n ->
            if (n % 20 == 10 && check?.isActive != true) check = launch {
                c.readDtcs(pending = false); c.readReadiness(); c.readDtcs(pending = true)
            }
            val busy = check?.isActive == true
            val round = plan.next(focused, emptySet(), reads.multi, busy)
            val show = { part: Map<String, Double?> -> if (part["0C"] != null) at += adapter.clock }
            val values = mutableMapOf<String, Double?>()
            try {
                reads.read(c, round.live, values, show)
                reads.read(c, round.others, values, show)
            } catch (ignored: AdapterTimeoutException) {
            }
            if (n % 5 == 0 && !busy) c.readVoltage()
        }
        at.zipWithNext { a, b -> b - a }
    }

    @Test fun nothingHoldsTheEngineSpeedUpForLong() {
        val waits = waits(SlowAdapter())
        assertTrue("longest ${waits.max()} ms", waits.max() < 700)
        assertTrue("typical ${waits.average()} ms", waits.average() < 300)
    }

    @Test fun orOnACarThatAnswersOneReadingAtATime() {
        val waits = waits(SlowAdapter(multi = false)).drop(1)
        // Six live readings, one of the others, and at most a few code requests in turn with them.
        assertTrue("longest ${waits.max()} ms", waits.max() < 2100)
        assertTrue("typical ${waits.average()} ms", waits.average() < 850)
    }

    @Test fun aLostReplyIsGivenUpOnQuickly() {
        val adapter = SlowAdapter()
        adapter.lose = { n, _ -> n == 40 }
        val waits = waits(adapter)
        assertTrue("longest ${waits.max()} ms", waits.max() < 700 + LATE_REPLY_WAIT_MS + 600)
    }

    @Test fun aSlowLinkGetsLongerBeforeAReplyCountsAsLost() = runBlocking {
        val waits = mutableListOf<Long>()
        val demo = DemoTransport().also { it.open() }
        val slow = object : ObdTransport by demo {
            override fun exchange(command: String, timeoutMs: Long): String {
                if (command == "010C") { waits += timeoutMs; Thread.sleep(300) }
                return demo.exchange(command, timeoutMs)
            }
        }
        val c = ElmClient(slow).also { it.initialize() }
        repeat(2) { c.readPid(Pids.byHex("0C")!!) }
        assertEquals(700L, waits[0])
        assertTrue("${waits[1]}", waits[1] in 1200L..3000L)
    }

    @Test fun aLostReplyDoesntSlowTheRestOfTheDrive() = runBlocking {
        val adapter = SlowAdapter()
        val c = ElmClient(adapter).also { it.initialize() }
        val reads = LiveReads(startMulti = true)
        val live = Pids.dashboard.take(6)
        reads.read(c, live)
        // One reply comes back as NO DATA; asked alone, the car answers.
        val once = object : ObdTransport by adapter {
            var first = true
            override fun exchange(command: String, timeoutMs: Long) =
                if (first) { first = false; "NO DATA\r\r" } else adapter.exchange(command, timeoutMs)
        }
        reads.read(ElmClient(once), live)
        assertTrue(reads.multi)
        adapter.asked.clear()
        assertEquals(6, reads.read(c, live).values.count { it != null })
        assertEquals(1, adapter.asked.size)
    }

    @Test fun aGroupTheCarWontAnswerTogetherIsAskedOneAtATime() = runBlocking {
        val live = Pids.dashboard.take(6)
        val group = Pids.dashboard.drop(6)
        val adapter = SlowAdapter(refuse = setOf("01" + group.joinToString("") { it.hex }))
        val c = ElmClient(adapter)
        val reads = LiveReads(startMulti = true)
        repeat(3) { reads.read(c, live); reads.read(c, group) }
        val values = reads.read(c, group)
        assertEquals(group.map { it.hex }.toSet(), values.filterValues { it != null }.keys)
        assertTrue(reads.multi)
        adapter.asked.clear()
        reads.read(c, live)
        assertEquals(1, adapter.asked.size)
    }

    @Test fun eachAnswerIsShownBeforeTheNextRequest() = runBlocking {
        val adapter = SlowAdapter()
        val seen = mutableListOf<Int>()
        LiveReads(startMulti = true).read(ElmClient(adapter), Pids.dashboard) { seen += adapter.asked.size }
        assertEquals(listOf(1, 2), seen)
    }

    @Test fun onlyCanCarsGetTheShortWait() = runBlocking {
        val waits = mutableListOf<Long>()
        class Quiet(val code: String) : ObdTransport {
            override val name = "quiet"
            private val demo = DemoTransport().also { it.open() }
            override fun open() {}
            override fun close() {}
            override fun exchange(command: String, timeoutMs: Long): String = when (command) {
                "ATDPN" -> code
                "010C" -> { waits += timeoutMs; throw AdapterTimeoutException("lost") }
                else -> demo.exchange(command, timeoutMs)
            }
        }
        val rpm = Pids.byHex("0C")!!
        for (code in listOf("A6", "A3")) {
            val c = ElmClient(Quiet(code)).also { it.initialize() }
            repeat(2) { try { c.readPid(rpm) } catch (ignored: AdapterTimeoutException) {} }
        }
        assertEquals(listOf(700L, 700L, 3000L, 3000L), waits)
    }

    // ---------- A reply that comes after the app gave up on it ----------

    /**
     * An adapter on a link that delivers everything in order, through the app's own [PromptBuffer], and
     * once holds back the reply to the live request [stallAt] (and whatever follows it) for [stallMs].
     */
    private class StallingLink(private val stallAt: String, private val stallMs: Long, private val lateReply: String) : ObdTransport {
        override val name = "stalling"
        private val replies = PromptBuffer()
        private val link = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
        private val demo = DemoTransport().also { it.open() }
        @Volatile var stalls = false
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())

        override fun open() {}
        override fun close() { link.shutdownNow() }

        private fun send(command: String) {
            replies.prepare { null }
            sent += command
            val stall = stalls && command == stallAt
            if (stall) stalls = false
            val reply = when {
                stall -> "$lateReply\r\r"
                command == "03" -> "43010420\r\r"
                else -> demo.exchange(command, 1000)
            }
            link.execute {
                if (stall) Thread.sleep(stallMs)
                replies.append("$reply>".toByteArray())
            }
        }

        override fun exchange(command: String, timeoutMs: Long): String {
            send(command)
            return replies.awaitReply(command, timeoutMs) { null }
        }

        override fun catchUp(command: String, timeoutMs: Long, isItsAnswer: (String) -> Boolean): Boolean {
            send(command)
            return replies.awaitAnswer(command, timeoutMs, { null }, isItsAnswer)
        }
    }

    /** What each command after the stalled one got, asking again while the adapter is still catching up. */
    private suspend fun afterAStall(stallMs: Long, lateReply: String): Pair<DtcRead, List<String>> {
        val link = StallingLink("010C0D", stallMs, lateReply)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val c = ElmClient(link) { log += it }
        c.initialize()
        val live = listOf(Pids.byHex("0C")!!, Pids.byHex("0D")!!)
        assertEquals(2, c.readPids(live).size)
        link.stalls = true
        assertNull(try { c.readPids(live) } catch (e: AdapterTimeoutException) { null })
        suspend fun <T> soon(ask: suspend () -> T): T {
            repeat(3) { try { return ask() } catch (ignored: AdapterTimeoutException) {} }
            return ask()
        }
        val codes = soon { c.readDtcs(pending = false) }
        assertNotNull(soon { c.readReadiness() })
        assertEquals(DtcRead.Outcome.ANSWERED, soon { c.readDtcs(pending = true) }.outcome)
        assertEquals(2, soon { c.readPids(live) }.size)
        link.close()
        return codes to log.toList()
    }

    @Test fun aLateLiveReplyIsNeverReadAsTheNextAnswer() = runBlocking {
        val checks = listOf(1_400L, 2_200L, 2_900L, 4_500L).flatMap { stall ->
            // Read as a code answer these would be a false code, no codes at all, and the odometer unmasked in the log.
            listOf("410C43010D32057B", "410C43000D32057B", "4142370EA60001E240").map { late ->
                async(Dispatchers.IO) {
                    val (codes, log) = afterAStall(stall, late)
                    assertEquals("$stall ms, $late", listOf("P0420"), codes.codes)
                    assertTrue(codes.complete)
                    assertTrue("$stall ms: $log", log.none { late in it })
                }
            }
        }
        checks.forEach { it.await() }
    }

    @Test fun aSequenceIsntStartedOutOfStep() = runBlocking {
        val link = StallingLink("010C", 5_000, "410C0FA0")
        val c = ElmClient(link)
        c.initialize()
        link.stalls = true
        assertNull(try { c.readPid(Pids.byHex("0C")!!) } catch (e: AdapterTimeoutException) { null })
        link.sent.clear()
        assertEquals(listOf(emptyList<String>(), emptyList()), c.sequence(listOf("ATSH 7E1" to 1000L, "221E1C" to 1000L), listOf("ATSH 7DF")))
        assertEquals(listOf("ATI"), link.sent.toList())
        link.close()
    }

    @Test fun closingASheetWhileCatchingUpDoesntAskTheSameQuestionAgain() = runBlocking {
        val link = StallingLink("010C", 5_000, "410C0FA0")
        val c = ElmClient(link)
        c.initialize()
        link.stalls = true
        assertNull(try { c.readPid(Pids.byHex("0C")!!) } catch (e: AdapterTimeoutException) { null })
        link.sent.clear()
        val sheet = launch(Dispatchers.Default) { c.sequence(listOf("221E1C" to 1000L)) }
        while ("ATI" !in link.sent) Thread.sleep(10)
        sheet.cancel(); sheet.join()
        try { c.readReadiness() } catch (ignored: AdapterTimeoutException) {}
        assertEquals(listOf("ATI", "ATDPN"), link.sent.take(2))
        link.close()
    }

    @Test fun anAdapterThatNeverStopsSendingIsGivenUpOn() {
        val buffer = PromptBuffer()
        repeat(20_000) { buffer.append("?>".toByteArray()) }
        val started = System.currentTimeMillis()
        val flood = Thread { while (!Thread.currentThread().isInterrupted) buffer.append("?>?>?>".toByteArray()) }.apply { isDaemon = true; start() }
        val inStep = try { buffer.awaitAnswer("ATI", 300, { null }) { false } } catch (e: java.io.IOException) { false }
        flood.interrupt()
        assertFalse(inStep)
        assertTrue(System.currentTimeMillis() - started < 5_000)
    }

    // ---------- Whose turn it is ----------

    @Test fun everyReadingStillGetsItsTurn() {
        for (multi in listOf(true, false)) for (focused in listOf(focus, emptySet(), setOf("06"), setOf("VOLT"))) {
            val plan = LivePlan(Pids.dashboard, extras)
            val rounds = (0 until 400).map { plan.next(focused, emptySet(), multi) }
            assertEquals((Pids.dashboard + extras).toSet(), rounds.flatMap { it.live + it.others }.toSet())
            // Never more than one request's worth beside the live ones, and none asked twice.
            assertTrue(rounds.all { it.others.size <= if (multi) 6 else 1 })
            assertTrue(rounds.all { r -> (r.live + r.others).let { it.size == it.toSet().size } })
        }
    }

    @Test fun theDashboardsOtherReadingsComeRoundAsOftenAsBefore() {
        // Up to 2.8 they were all read together every tenth round.
        for (multi in listOf(true, false)) {
            val plan = LivePlan(Pids.dashboard, extras)
            val coolant = (0 until 100).filter { plan.next(focus, emptySet(), multi).others.any { p -> p.hex == "05" } }
            assertTrue(coolant.zipWithNext { a, b -> b - a }.max() <= 10)
        }
    }

    @Test fun extraReadingsOnTheCarsScreenAreReadWithoutBeingAFocus() {
        val several = LivePlan(Pids.dashboard, extras).next(emptySet(), setOf("0D", "07", "SCVT"), multi = true)
        assertEquals(Pids.dashboard.filter { it.fast }.map { it.hex } + "07", several.live.map { it.hex })
        // A car that answers one at a time gets them in turn with the Dashboard's slower ones.
        val plan = LivePlan(Pids.dashboard, extras)
        val rounds = (0 until 8).map { plan.next(emptySet(), setOf("07"), multi = false) }
        assertTrue(rounds.none { r -> r.live.any { it.hex == "07" } })
        assertEquals(1, rounds.take(7).count { r -> r.others.any { it.hex == "07" } })
    }

    // ---------- The link, and the line in the log ----------

    @Test fun aSlowLinkIsAskedToSpeedUpNowAndThen() {
        val pace = LinkPace()
        assertFalse(pace.slowed("ATRV", 300, 1_000))
        assertFalse("the car's own slowness doesn't count", pace.slowed("010C", 900, 1_500))
        assertTrue(pace.slowed("ATRV", 300, 2_000))
        assertFalse(pace.slowed("ATRV", 300, 3_000))
        assertFalse(pace.slowed("ATRV", 300, 4_000))
        assertTrue(pace.slowed("ATRV", 300, 18_000))
        assertFalse(pace.slowed("ATRV", 50, 40_000))
        assertFalse(pace.slowed("ATRV", 300, 41_000))
    }

    @Test fun theLogSaysHowLongReadingsWaitedAndForWhat() {
        var t = 1_000L
        val timing = LiveTiming { t }
        assertNull(timing.summary(true))
        timing.asked("0902", 5_000, false) // before live data: not a lag
        timing.reading()
        timing.asked("ATRV", 50, false); t += 200; timing.reading()
        timing.asked("03", 1_500, false); timing.asked("010C", 100, true); t += 1_800; timing.reading()
        timing.pause(); t += 60_000; timing.reading()
        assertEquals(
            "Live data: every 1.00 s on average, longest wait 1.80 s (slowest request then: 03), several readings at a time, replies that never came: 1, adapter link 50 ms",
            timing.summary(true),
        )
        assertNotNull(timing.summary(false))
    }

    @Test fun aSlowMakerReadingIsAskedLessOften() {
        assertEquals(MakerLive.EVERY_MS, MakerLive.restMs(100))
        assertEquals(5_400L, MakerLive.restMs(600))
    }

    @Test fun anOldRecordingOfSeveralAtOnceStillReplaysInOtherGroups() = runBlocking {
        val rec = ReplyRecording.Recording("2.8", null, null, listOf(
            ReplyRecording.Exchange("010C0D05", listOf("410C1AF80D32057B")),
        ))
        val t = ReplayTransport(rec, "old").also { withContext(Dispatchers.IO) { it.open() } }
        val got = ElmClient(t).readPids(listOf(Pids.byHex("05")!!, Pids.byHex("0F")!!))
        assertEquals(mapOf(Pids.byHex("05")!! to 83.0), got)
    }
}
