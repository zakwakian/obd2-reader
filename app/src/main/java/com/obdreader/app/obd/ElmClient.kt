package com.obdreader.app.obd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * High-level ELM327 client. One command is in flight at a time (the adapter is
 * strictly request/response), so live polling and diagnostic requests can be
 * issued from different coroutines safely.
 */
class ElmClient(
    private val transport: ObdTransport,
    /** Told how long each command took, for the shared log. */
    private val timing: LiveTiming? = null,
    private val logger: (String) -> Unit = {},
) {
    private val mutex = Mutex()

    var isCan: Boolean = false
        private set

    /**
     * "Faster live data" (off unless the user turns it on). On CAN cars, live readings then tell the
     * adapter how many answers to wait for (a digit after the request, ELM327 v1.3 and newer), so it
     * hands them over as soon as they're in instead of waiting to see whether more modules answer.
     * Read before each live request, so switching it applies straight away.
     */
    var fasterLiveData: () -> Boolean = { false }

    /** What a live request got the normal way: how many frames came back and how many readings they held. */
    private data class Learned(val frames: Int, val readings: Int)

    /** Per live request, what it got the normal way, or [NOT_COUNTED] if counting doesn't suit it. */
    private val learned = java.util.concurrent.ConcurrentHashMap<String, Learned>()

    /** Live requests whose counted reply came back short (an adapter that doesn't count properly). */
    @Volatile private var countMisses = 0

    suspend fun command(cmd: String, timeoutMs: Long = 3000): List<String> = mutex.withLock { send(cmd, timeoutMs) }

    /**
     * Sends [commands] in turn with nothing else in between, so live polling from another
     * coroutine can't slip a request in while the adapter is pointed at another module. Each
     * reply comes back in order; a command that doesn't answer gives an empty list. [after]
     * always runs (to point the adapter back at the engine computer), even when one fails.
     */
    suspend fun sequence(commands: List<Pair<String, Long>>, after: List<String> = emptyList()): List<List<String>> = mutex.withLock {
        // Nothing is sent unless the adapter is known to be in step: half a sequence could ask the wrong module.
        try { catchUp() } catch (e: AdapterTimeoutException) { return@withLock commands.map { emptyList() } }
        try {
            commands.map { (cmd, timeout) -> try { send(cmd, timeout) } catch (e: AdapterTimeoutException) { emptyList() } }
        } finally {
            // Puts the adapter back (header, protocol) even when the read was cancelled part way,
            // say by closing its sheet; otherwise it could stay on another protocol until reconnecting.
            withContext(NonCancellable) { for (cmd in after) try { send(cmd, 2000) } catch (ignored: Exception) {} }
        }
    }

    private suspend fun send(cmd: String, timeoutMs: Long, live: Boolean = false): List<String> {
        if (!ReadOnlyGuard.isAllowed(cmd)) {
            logger("= Blocked '$cmd': OBD2 Reader only reads from the car")
            throw ReadOnlyException(cmd)
        }
        catchUp()
        return withContext(Dispatchers.IO) {
            val sentAt = System.nanoTime()
            fun tookMs() = (System.nanoTime() - sentAt) / 1_000_000
            val raw = try {
                transport.exchange(cmd, timeoutMs).also {
                    timing?.asked(cmd, tookMs(), noReply = false)
                    // The slowest of the recent ones, forgotten bit by bit.
                    if (live) liveReplyMs = maxOf(tookMs(), liveReplyMs * 9 / 10)
                }
            } catch (e: AdapterTimeoutException) {
                if (live) replyOwed = true
                timing?.asked(cmd, tookMs(), noReply = true)
                logger("> $cmd  < (no reply)")
                logger("= The adapter didn't reply in time")
                throw e
            }
            val lines = ElmParser.cleanLines(raw, cmd)
            logger("> $cmd  < " + lines.joinToString(" | ").ifEmpty { "(empty)" })
            LogTranslator.describe(cmd, lines)?.let { logger("= $it") }
            lines
        }
    }

    /**
     * After a live request that was given up on, its reply can still come, and mustn't be taken for the
     * answer to the next command: engine speed would be read as trouble codes. So before anything else is
     * sent, the adapter is asked something about itself whose answer is already known, and every reply
     * before that answer is dropped. Without it, the command isn't sent. Call with [mutex] held.
     */
    private suspend fun catchUp() {
        if (!replyOwed || known.isEmpty()) return
        // Another question each time, so the late answer to the last one isn't taken for this one's.
        if (catchUps >= known.size) throw IOException("The adapter stopped responding.")
        val (question, answer) = known[catchUps]
        // All of it noted in here, so a caller that's cancelled meanwhile (a closed sheet) can't skip it.
        val inStep = withContext(Dispatchers.IO) {
            catchUps++
            val matched = try {
                transport.catchUp(question, CATCH_UP_MS) { ElmParser.cleanLines(it, question) == answer }
            } catch (e: AdapterTimeoutException) {
                false
            }
            if (matched) { replyOwed = false; catchUps = 0 }
            matched
        }
        if (!inStep) throw AdapterTimeoutException("No reply to '$question'")
        logger("= A reply went missing, so the app checked it's back in step with the adapter")
    }

    /** Whether a live request was given up on and nothing since has shown the adapter is back in step. */
    @Volatile private var replyOwed = false
    @Volatile private var catchUps = 0
    /** Questions the adapter answers about itself, with the answers it gave while connecting. */
    @Volatile private var known: List<Pair<String, List<String>>> = emptyList()

    data class SessionInfo(
        /** "ELM327 v1.5 · ISO 9141-2" style status line. */
        val summary: String,
        /** The protocol the car answered on (an [ObdProtocols] code), if known. */
        val protocolCode: String?,
    )

    /**
     * Resets and configures the adapter, then finds a protocol the car answers on.
     *
     * [protocol] is the user's choice: [ObdProtocols.AUTO] or one fixed protocol.
     * On Automatic, [lastWorking] (the protocol that worked last time) is tried first
     * for a quick reconnect, then the adapter's own search, then every protocol in turn,
     * because cheap adapters often miss J1850 and ISO 9141 cars in their auto-search.
     *
     * [carOrder] comes from the user's chosen car ([VehicleCatalog.recommend]). Its first
     * protocol is tried early and given a longer wait, since that's the likeliest one.
     */
    /** True once the adapter has answered ATI like an ELM327 or STN chip (so a later failure is the car, not the adapter). */
    var identified = false
        private set

    suspend fun initialize(
        protocol: String = ObdProtocols.AUTO,
        lastWorking: String? = null,
        carOrder: List<String>? = null,
        onProgress: (String) -> Unit = {},
    ): SessionInfo {
        command("ATZ", 6000)
        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")) {
            command(cmd)
        }
        val ati = command("ATI")
        val version = ati.firstOrNull() ?: "ELM327"
        identified = ati.any { line -> listOf("ELM", "STN", "OBD", "VLINK").any { line.uppercase().contains(it) } }

        val forced = protocol != ObdProtocols.AUTO
        val attempts: List<String> = if (forced) {
            listOf(protocol)
        } else {
            buildList {
                if (lastWorking != null && ObdProtocols.byCode(lastWorking) != null) add(lastWorking)
                carOrder?.firstOrNull()?.let { add(it) }
                add(ObdProtocols.AUTO)
                addAll(carOrder ?: ObdProtocols.ALL.map { it.code })
            }.distinct()
        }
        val expected = carOrder?.firstOrNull()

        var lastError: String? = null
        var found = false
        for (p in attempts) {
            val proto = ObdProtocols.byCode(p)
            onProgress(if (proto == null) "Searching for the car's protocol…" else "Trying ${proto.name}…")
            // A busy adapter can miss this (an STN chip still finishing the last protocol's search):
            // that's one protocol not tried, not the end of the search.
            try {
                command("ATSP$p")
            } catch (e: AdapterTimeoutException) {
                continue
            }
            val probe = try {
                // The first request wakes the car's ECU; K-line protocols take several seconds.
                val wait = when {
                    proto == null -> 15000L
                    p == expected -> maxOf(proto.timeoutMs * 2, 10000L)
                    else -> proto.timeoutMs
                }
                command("0100", wait)
            } catch (e: AdapterTimeoutException) {
                emptyList()
            }
            if (ElmParser.extractData(probe, "4100") != null) {
                found = true
                break
            }
            lastError = ElmParser.errorIn(probe) ?: lastError
            try {
                command("ATPC") // close the failed protocol before trying the next one
            } catch (ignored: AdapterTimeoutException) {
            }
        }

        if (!found) {
            val name = ObdProtocols.byCode(protocol)?.name
            throw ObdException(
                when {
                    forced -> "The car didn't answer on $name. Set the protocol back to Automatic on the Diagnostics tab and try again."
                    lastError?.uppercase(Locale.US)?.contains("UNABLE") == true ->
                        "The adapter is working, but the car didn't answer on any OBD2 protocol. Turn the ignition on. Older cars may not support standard OBD2: it became required from 1996 in the US, 2001 in Europe and about 2006 in Australia, and later in many other countries."
                    else -> "The car didn't respond. Turn the ignition on and try again."
                }
            )
        }

        val protocolAnswer = command("ATDPN")
        val code = protocolAnswer.firstOrNull().orEmpty()
        isCan = ElmParser.isCanProtocol(code)
        val inWords = command("ATDP")
        val described = ObdProtocols.byCode(code)?.name ?: inWords.firstOrNull().orEmpty()
        known = listOf("ATI" to ati, "ATDPN" to protocolAnswer, "ATDP" to inWords)
            .filter { (_, answer) -> answer.isNotEmpty() && ElmParser.errorIn(answer) == null }.distinctBy { it.second }
        return SessionInfo(
            // The same protocol name the Diagnostics tab shows: "ELM327 v1.5 · ISO 15765-4 CAN (11-bit, 500 kbaud)".
            summary = listOf(version, described.trim()).filter { it.isNotBlank() }.joinToString(" · "),
            protocolCode = ObdProtocols.byCode(code)?.code,
        )
    }

    /** Set of supported mode-01 PIDs, or null if the car won't say. */
    suspend fun supportedPids(): Set<Int>? {
        val result = mutableSetOf<Int>()
        var base = 0
        while (base <= 0xC0) {
            val code = String.format(Locale.US, "%02X", base)
            // Several modules can answer (engine, gearbox…), each with its own list. Use them all:
            // the first to answer isn't always the engine, and only the engine may go on to 0120.
            val answers = ElmParser.extractAll(command("01$code", 5000), "41$code").filter { it.size >= 4 }
            if (answers.isEmpty()) break
            answers.forEach { result += ElmParser.supportedFromBitmask(it, base) }
            if ((base + 0x20) !in result) break
            base += 0x20
        }
        return result.ifEmpty { null }
    }

    suspend fun readPid(pid: Pid): Double? {
        val header = "41" + pid.hex
        val lines = live("01" + pid.hex) { got ->
            if ((ElmParser.extractData(got, header)?.size ?: 0) >= pid.bytes) 1 else 0
        }
        val bytes = ElmParser.extractData(lines, header) ?: return null
        if (bytes.size < pid.bytes) return null
        return pid.decode(bytes).takeIf { !it.isNaN() }
    }

    /**
     * Reads up to six PIDs in one request, which CAN cars support. This is much faster than
     * asking for each PID in turn. Returns the values found; PIDs the car didn't include are missing.
     */
    suspend fun readPids(pids: List<Pid>): Map<Pid, Double> {
        require(pids.size in 1..MAX_MULTI_PIDS)
        val lengths = pids.associate { it.number to it.bytes }
        val lines = live("01" + pids.joinToString("") { it.hex }) { ElmParser.parseMultiPid(it, lengths).size }
        val raw = ElmParser.parseMultiPid(lines, lengths)
        // NaN means the answer says the reading isn't there (an exhaust bank with no sensor fitted).
        return pids.mapNotNull { p -> raw[p.number]?.let { p to p.decode(it) }?.takeIf { !it.second.isNaN() } }.toMap()
    }

    suspend fun readVoltage(): Double? =
        command("ATRV").firstOrNull()
            ?.uppercase(Locale.US)
            ?.removeSuffix("V")
            ?.trim()
            ?.toDoubleOrNull()

    /**
     * The stored (service 03) or [pending] (07) codes of every module that answers. [retry] asks once
     * more when nobody answered or the adapter reported an error, before that's taken as the result.
     */
    suspend fun readDtcs(pending: Boolean, retry: Boolean = false): DtcRead {
        val (cmd, header) = if (pending) "07" to "47" else "03" to "43"
        val first = askDtcs(cmd, header)
        return if (retry && first.outcome != DtcRead.Outcome.ANSWERED) askDtcs(cmd, header) else first
    }

    /**
     * One code request. If the modules' answers came mixed together, one is short of the number of codes
     * it announced, or the adapter reported an error beside them, it's asked again with headers on, so each line says which module sent it.
     */
    private suspend fun askDtcs(cmd: String, header: String): DtcRead {
        val read = ElmParser.readDtcs(command(cmd, 6000), header, isCan)
        if (!isCan || read.outcome != DtcRead.Outcome.ANSWERED || read.complete) return read
        logger("= Part of the answer was missing or mixed up, so the app asks again with each module's address on")
        val again = ElmParser.readDtcsByAddress(sequence(listOf("ATH1" to 1500L, cmd to 6000L), listOf("ATH0")).last(), header)
        if (again.outcome == DtcRead.Outcome.ANSWERED && again.complete) return again
        return read.copy(codes = (read.codes + again.codes).distinct())
    }

    /**
     * Permanent codes (service 0A): codes the engine computer keeps until its own test confirms the
     * fault is fixed; no scan tool can clear them. Null when the car doesn't answer (cars before
     * about 2010 don't have them), so "none" and "not reported" aren't mixed up.
     */
    suspend fun readPermanentDtcs(): List<String>? = askDtcs("0A", "4A").takeIf { it.outcome == DtcRead.Outcome.ANSWERED && (it.complete || it.codes.isNotEmpty()) }?.codes

    /** The readiness monitors and check-engine light (service 01 PID 01) from every module that answers; null if none does. */
    suspend fun readReadiness(): Readiness? = Readiness.combine(ElmParser.extractAll(command("0101", 3000), "4101").mapNotNull { Readiness.decode(it) })

    suspend fun readVin(): String? = ElmParser.parseVin(command("0902", 6000))

    /**
     * Reads the freeze frame (service 02, frame 0): the code that stored it, then each reading in
     * [FreezeFrame.ITEMS]. Null when the car keeps none (no code stored one, or it doesn't support it).
     * Gives up after three readings in a row that don't answer, so older cars aren't kept waiting.
     */
    suspend fun readFreezeFrame(): FreezeFrame? {
        val codeBytes = try { ElmParser.extractData(command("020200", 3000), "420200") } catch (e: AdapterTimeoutException) { null }
        val code = FreezeFrame.code(codeBytes)
        if (codeBytes == null || code == null) return null
        val fuel = try { FreezeFrame.fuelSystem(ElmParser.extractData(command("020300", 2000), "420300")) } catch (e: AdapterTimeoutException) { null }
        val readings = mutableListOf<Pair<FreezeFrame.Item, Double>>()
        var misses = 0
        for (item in FreezeFrame.ITEMS) {
            if (misses >= 3) break
            val bytes = try { ElmParser.extractData(command("02${item.pid}00", 2000), "42${item.pid}00") } catch (e: AdapterTimeoutException) { null }
            if (bytes == null || bytes.size < item.bytes) { misses++; continue }
            misses = 0
            readings += item to item.decode(bytes)
        }
        return FreezeFrame(code, readings, fuel)
    }

    /**
     * Sends a live-data [request]. With [fasterLiveData] on, on a CAN car, the first time a request
     * is sent it goes the normal way, and the app notes how many frames came back and how many
     * readings they held ([readings] counts them). After that it goes with the frame count added,
     * so the adapter can hand the answer over as soon as it's in. If a counted answer ever holds
     * fewer readings, the request is sent again the normal way at once: if that one has more, the
     * request stops being counted (and after [MAX_COUNT_MISSES] such requests, none are). So a
     * reading is never lost to the count; at worst one request takes twice as long.
     */
    private suspend fun live(request: String, readings: (List<String>) -> Int): List<String> {
        if (!isCan || countMisses >= MAX_COUNT_MISSES || !fasterLiveData()) return ask(request)
        val known = learned[request]
        if (known == null) {
            val lines = ask(request)
            val frames = ElmParser.frameCount(lines)
            val found = readings(lines)
            // Only learnt from a full answer; a single hex digit can count up to 15 frames.
            if (found > 0) learned[request] = if (frames in 1..15) Learned(frames, found) else NOT_COUNTED
            return lines
        }
        if (known === NOT_COUNTED) return ask(request)
        val counted = try {
            ask(request + Integer.toHexString(known.frames).uppercase(Locale.US))
        } catch (e: AdapterTimeoutException) {
            emptyList()
        }
        val countedReadings = readings(counted)
        if (countedReadings >= known.readings) return counted
        val normal = ask(request)
        if (readings(normal) > countedReadings) {
            learned[request] = NOT_COUNTED
            countMisses++
            logger("= Faster live data doesn't suit this request on this adapter, so it's sent the normal way")
        }
        return normal
    }

    /**
     * One live request. On CAN the adapter answers within a few tenths of a second, even to say there's
     * no data, so a reply that takes several times longer than the recent ones is given up on: waiting the
     * usual three seconds for it would freeze every reading that long. The next command then makes sure
     * the reply can't turn up in place of its own ([catchUp]).
     */
    private suspend fun ask(request: String): List<String> {
        val quick = isCan && known.isNotEmpty()
        val wait = if (quick) (liveReplyMs * 4).coerceIn(LIVE_WAIT_MS, LIVE_WAIT_MAX_MS) else LIVE_WAIT_MAX_MS
        return mutex.withLock { send(request, wait, live = true) }
    }

    /** How long live replies have been taking. */
    @Volatile private var liveReplyMs = 0L

    /** Asks the car whether it's awake (used while waiting for the ignition). */
    suspend fun probe(): Boolean = ElmParser.extractData(command("0100", 2000), "4100") != null

    companion object {
        /** The most PIDs a CAN car answers in one mode 01 request. */
        const val MAX_MULTI_PIDS = 6

        /** The shortest a live request waits for its reply, on CAN, and the longest (always, on other cars). */
        const val LIVE_WAIT_MS = 700L
        const val LIVE_WAIT_MAX_MS = 3000L

        /** How long the adapter has to show it's back in step, on top of the wait for a late reply. */
        const val CATCH_UP_MS = 2000L

        /** After this many live requests come back short when counted, counting stops for the connection. */
        const val MAX_COUNT_MISSES = 3

        private val NOT_COUNTED = Learned(0, 0)
    }

    /** "ISO 15765-4 CAN (11-bit, 500 kbaud)" becomes "CAN 11-bit, 500 kbaud"; other names are already short. */
    internal fun shortProtocol(name: String): String =
        name.replace("ISO 15765-4 CAN", "CAN").replace(" (", " ").replace(")", "").trim()
}
