package com.obdreader.app.obd

import java.util.Locale

/**
 * Pure parsing helpers for ELM327 responses. Assumes the adapter has been
 * configured with ATE0 (no echo), ATS0 (no spaces) and ATH0 (no headers),
 * but tolerates spaces and echo in case a clone ignores those settings.
 */
object ElmParser {

    private val ERRORS = listOf(
        "NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY",
        "DATA ERROR", "STOPPED", "BUFFER FULL", "FB ERROR", "LV RESET", "ACT ALERT", "ERROR",
    )

    /** "0:" .. "F:" prefixes on ISO-TP multi-frame lines. */
    private val FRAME = Regex("^[0-9A-Fa-f]:")
    /** More answers in progress at once than any car sends (up to eight modules answer a request). */
    private const val MAX_OPEN = 16

    /** The line in front of a multi-frame answer: how many bytes it has ("00A"). */
    private val LENGTH = Regex("^[0-9A-F]{3}$")

    /** A module asking for more time before it answers (response pending). */
    private val WAIT = Regex("^7F[0-9A-F]{2}78$")

    fun cleanLines(raw: String, command: String): List<String> {
        val cmd = command.replace(" ", "").uppercase(Locale.US)
        return raw.replace(">", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.replace(" ", "").uppercase(Locale.US) == cmd }
            .filterNot {
                val u = it.uppercase(Locale.US)
                u.startsWith("SEARCHING") || u.startsWith("BUS INIT")
            }
    }

    fun errorIn(lines: List<String>): String? = lines.firstOrNull { line ->
        val u = line.trim().uppercase(Locale.US)
        u == "?" || ERRORS.any { u.contains(it) }
    }

    private fun hexOnly(line: String): String? {
        var s = line.replace(" ", "").uppercase(Locale.US)
        if (FRAME.containsMatchIn(s)) s = s.substring(2)
        return if (s.isNotEmpty() && s.all { it in '0'..'9' || it in 'A'..'F' }) s else null
    }

    /**
     * One module's answer. [framed]: it came in numbered frames ("0:", "1:"…); [cut]: some of its
     * frames couldn't be told apart from another module's, so [hex] stops where that started.
     */
    internal class Message(start: String, val framed: Boolean, private val length: Int? = null) {
        private val text = StringBuilder(start)
        val hex: String get() = text.toString()
        var cut = false
        private var frames = 1
        /** The number the next frame carries: one hex digit, so it starts again at 0 after F. */
        val next: Int get() = frames % 16
        val open: Boolean get() = framed && !cut && (length == null || text.length < length * 2)
        val wraps: Boolean get() = open && frames >= 16 && next == 0
        fun add(part: String) { text.append(part); frames++ }
    }

    /**
     * Splits a reply into the answers of the modules that sent it (engine, gearbox…). A CAN answer
     * too long for one frame comes as its length ("00A") and numbered lines; every other line is an
     * answer of its own. With headers off nothing says who sent a line, so when two modules' numbered
     * lines are mixed together in a way that fits either, both are marked [Message.cut] rather than guessed.
     */
    internal fun messages(lines: List<String>): List<Message> {
        val compact = lines.map { it.replace(" ", "").uppercase(Locale.US) }
        val out = mutableListOf<Message>()
        val lengths = ArrayDeque<Int>()
        // The answers still waiting for lines. More at once than a car has modules answering is a broken
        // reply; giving up on those keeps a long one quick to read.
        val open = mutableListOf<Message>()
        fun cutOpen() { open.forEach { it.cut = true }; open.clear() }
        for (line in compact) {
            val hex = hexOnly(line) ?: continue
            if (!FRAME.containsMatchIn(line)) {
                if (LENGTH.matches(line)) lengths.addLast(line.toInt(16)) else out += Message(hex, framed = false)
                continue
            }
            val number = line[0].digitToInt(16)
            // A very long answer counts past F, back to 0; a new answer has its length in front of it.
            if (number == 0 && (lengths.isNotEmpty() || open.none { it.wraps })) {
                if (open.size >= MAX_OPEN) cutOpen()
                val message = Message(hex, framed = true, length = lengths.removeFirstOrNull())
                out += message
                if (message.open) open += message
                continue
            }
            val fits = open.filter { it.next == number }
            if (fits.size == 1) {
                fits[0].add(hex)
                if (!fits[0].open) open -= fits[0]
            } else cutOpen()
        }
        // Frames with no first one (it was lost): what's there, joined, so nothing that was read before is lost.
        if (out.none { it.framed }) {
            compact.filter { FRAME.containsMatchIn(it) }.mapNotNull { hexOnly(it) }.takeIf { it.isNotEmpty() }
                ?.let { out += Message(it.joinToString(""), framed = true).apply { cut = true } }
        }
        // "Wait, still working on it" (7F .. 78) comes before the real answer, so it isn't one itself.
        val answers = out.filterNot { WAIT.matches(it.hex) }
        return answers.ifEmpty { out }
    }

    /** Every module's answer as hex, the ones that came in numbered frames first. */
    private fun payloads(lines: List<String>): List<String> = messages(lines).sortedBy { !it.framed }.map { it.hex }

    /**
     * A live request with "how many answers to expect" added (Faster live data: "010C1",
     * "010C0DA62"), without that last digit; any other command as it is. Live requests are "01"
     * and whole bytes, so only the count makes one an odd length. Takes a compact, upper-case command.
     */
    fun withoutAnswerCount(cmd: String): String =
        if (cmd.startsWith("01") && cmd.length >= 5 && cmd.length % 2 == 1 && cmd.all { it in '0'..'9' || it in 'A'..'F' }) cmd.dropLast(1) else cmd

    /**
     * How many CAN frames a reply came in (headers off): each "N:" line of a multi-frame answer is
     * one, and so is each single-frame answer line. The length line before a multi-frame answer
     * ("00E") and messages such as NO DATA aren't frames.
     */
    fun frameCount(lines: List<String>): Int = lines.count { line ->
        val compact = line.replace(" ", "")
        FRAME.containsMatchIn(compact) || (hexOnly(compact)?.let { it.length % 2 == 0 } ?: false)
    }

    private fun dataAfter(payload: String, header: String): String? {
        var idx = payload.indexOf(header)
        while (idx >= 0 && idx % 2 != 0) idx = payload.indexOf(header, idx + 1)
        return if (idx >= 0) payload.substring(idx + header.length) else null
    }

    fun toBytes(hex: String): IntArray =
        hex.chunked(2).filter { it.length == 2 }.map { it.toInt(16) }.toIntArray()

    /** Returns the data bytes following [header] (e.g. "410C"), or null if absent. */
    /** Like [extractData], but every module's answer, for requests several modules reply to (such as 0100). */
    fun extractAll(lines: List<String>, header: String): List<IntArray> =
        payloads(lines).mapNotNull { p -> dataAfter(p, header)?.let { toBytes(it) } }

    fun extractData(lines: List<String>, header: String): IntArray? {
        for (p in payloads(lines)) {
            dataAfter(p, header)?.let { return toBytes(it) }
        }
        return null
    }

    /**
     * Parses a reply to a multi-PID request such as "010C0D11" (CAN cars answer up to six PIDs
     * in one message). [lengths] gives each PID's data length in bytes, so the reply can be split
     * into "PID, data" pairs. Returns the data bytes for every PID found.
     */
    fun parseMultiPid(lines: List<String>, lengths: Map<Int, Int>): Map<Int, IntArray> {
        val result = mutableMapOf<Int, IntArray>()
        // The last one read wins: single lines in the order they came, then a longer (multi-frame) answer, the first of them last.
        val (long, short) = messages(lines).partition { it.framed }
        for (p in (short + long.reversed()).map { it.hex }) {
            val bytes = toBytes(dataAfter(p, "41") ?: continue)
            var i = 0
            while (i < bytes.size) {
                val pid = bytes[i]
                val len = lengths[pid] ?: break
                if (i + 1 + len > bytes.size) break
                result[pid] = bytes.copyOfRange(i + 1, i + 1 + len)
                i += 1 + len
            }
        }
        return result
    }

    /** Decodes a PID-support bitmask (reply to 0100 / 0120 / 0140...). */
    fun supportedFromBitmask(bytes: IntArray, base: Int): Set<Int> {
        val result = mutableSetOf<Int>()
        for (i in 0 until 32) {
            if (i / 8 >= bytes.size) break
            val bit = (bytes[i / 8] shr (7 - i % 8)) and 1
            if (bit == 1) result += base + i + 1
        }
        return result
    }

    /**
     * Parses a mode 03 / 07 / 0A reply, every module's part of it. [header] is "43", "47" or "4A".
     * On CAN the first data byte is the number of codes.
     */
    fun parseDtcs(lines: List<String>, header: String, isCan: Boolean): List<String> = readDtcs(lines, header, isCan).codes

    /** Like [parseDtcs], but also says whether the car answered and whether every code came through. */
    fun readDtcs(lines: List<String>, header: String, isCan: Boolean): DtcRead =
        dtcsOf(messages(lines).map { it.hex to it.cut }, header, isCan, damaged = errorIn(lines) != null) ?: DtcRead.unanswered(lines)

    /**
     * Parses a mode 03 / 07 / 0A reply asked for with headers on (CAN only): each line then starts
     * with the address of the module that sent it (3 or 8 hex digits), so modules answering at the
     * same time can't be mixed up.
     */
    fun readDtcsByAddress(lines: List<String>, header: String): DtcRead {
        class Part(val length: Int, var hex: String, var next: Int = 1, var cut: Boolean = false)
        val modules = LinkedHashMap<String, Part>()
        for (raw in lines) {
            val line = raw.replace(" ", "").uppercase(Locale.US)
            // A 3-digit address in front of whole bytes makes an odd number of digits, an 8-digit one an even number.
            val address = line.take(if (line.length % 2 == 1) 3 else 8)
            val data = line.drop(address.length)
            if (data.length < 4 || !line.all { it in '0'..'9' || it in 'A'..'F' }) continue
            val low = data[1].digitToInt(16)
            when (data[0]) {
                '0' -> if (!data.startsWith("037F") || !WAIT.matches(data.substring(2).take(6))) modules[address] = Part(low, data.substring(2))
                '1' -> modules[address] = Part(data.substring(1, 4).toInt(16), data.substring(4))
                '2' -> modules[address]?.let { m ->
                    if (m.hex.length >= m.length * 2) return@let // all there already
                    if (m.cut || low != m.next % 16) m.cut = true else { m.hex += data.substring(2); m.next++ }
                }
            }
        }
        val answers = modules.values.map { m -> m.hex.take(m.length * 2) to (m.cut || m.hex.length < m.length * 2) }
        return dtcsOf(answers, header, isCan = true, damaged = errorIn(lines) != null) ?: DtcRead.unanswered(lines)
    }

    /**
     * The codes in [answers] (each one's hex, and whether it was cut short), or null if none is an
     * answer to [header]. [damaged]: the adapter reported an error as well, so an answer may be missing.
     */
    private fun dtcsOf(answers: List<Pair<String, Boolean>>, header: String, isCan: Boolean, damaged: Boolean): DtcRead? {
        val codes = LinkedHashSet<String>()
        var answered = false
        var complete = !damaged
        for ((hex, cut) in answers) {
            var data = dataAfter(hex, header) ?: continue
            answered = true
            var limit = Int.MAX_VALUE
            if (isCan) {
                // The number of codes comes first; without it the answer stopped before saying anything.
                val count = data.take(2).takeIf { it.length == 2 }?.toInt(16)
                data = data.drop(2)
                if (count == null || data.length / 4 < count) complete = false
                limit = count ?: 0
            }
            if (cut) complete = false
            data.chunked(4)
                .filter { it.length == 4 }
                .take(limit)
                .filter { it != "0000" }
                .forEach { codes += decodeDtc(it) }
        }
        return if (answered) DtcRead(codes.toList(), DtcRead.Outcome.ANSWERED, complete) else null
    }

    fun decodeDtc(hex: String): String {
        val v = hex.toInt(16)
        val letter = "PCBU"[(v shr 14) and 0x3]
        val digit = (v shr 12) and 0x3
        val rest = String.format(Locale.US, "%03X", v and 0xFFF)
        return "$letter$digit$rest"
    }

    /** Parses a mode 09 PID 02 reply into a 17-character VIN. */
    fun parseVin(lines: List<String>): String? {
        val candidates = vinMessages(lines).map { vinChars(it) }.filter { it.isNotEmpty() }
        // Prefer a full VIN that passes its check digit, then any full VIN, then whatever came back.
        return candidates.firstOrNull { it.length == 17 && VinDecoder.isValid(it) }
            ?: candidates.firstOrNull { it.length == 17 }
            ?: candidates.maxByOrNull { it.length }
    }

    /**
     * Calibration IDs (service 09 PID 04): the engine computer's software versions, up to 16
     * characters each, one or more per module. Empty when the car doesn't report them.
     */
    fun parseCalibrationIds(lines: List<String>): List<String> =
        vinMessages(lines, "4904").flatMap { bytes ->
            bytes.toList().chunked(16).map { chunk -> chunk.map { Char(it) }.filter { it.code in 0x21..0x7E }.joinToString("") }
        }.filter { it.isNotEmpty() }.distinct()

    /** ECU names (service 09 PID 0A), such as "ECM-EngineControl": one per module that answers. */
    fun parseEcuNames(lines: List<String>): List<String> =
        vinMessages(lines, "490A").map { bytes -> bytes.map { Char(it) }.filter { it.code in 0x20..0x7E }.joinToString("").trim() }
            .filter { it.isNotEmpty() }.distinct()

    /** VIN characters only. I, O and Q are never used in a VIN, so they mark padding or noise. */
    private fun vinChars(bytes: IntArray): String {
        val s = bytes.map { Char(it) }.filter { (it in 'A'..'Z' || it in '0'..'9') && it !in "IOQ" }.joinToString("")
        return if (s.length > 17) s.takeLast(17) else s
    }

    /**
     * The VIN bytes from each module that answered 0902. CAN replies come as numbered frames
     * ("0:", "1:", …); a new "0:" means a second module is answering, so it starts a new message.
     * Older protocols send one line per part with a part number; the parts are put back in order
     * and a repeated part number means a second module.
     */
    private fun vinMessages(lines: List<String>, header: String = "4902"): List<IntArray> {
        val compact = lines.map { it.replace(" ", "").uppercase(Locale.US) }
        if (compact.any { FRAME.containsMatchIn(it) }) {
            val messages = mutableListOf<StringBuilder>()
            for (line in compact) {
                if (!FRAME.containsMatchIn(line)) continue
                val hex = hexOnly(line) ?: continue
                if (line[0] == '0' || messages.isEmpty()) messages.add(StringBuilder())
                messages.last().append(hex)
            }
            return messages.mapNotNull { m -> dataAfter(m.toString(), header)?.let { toBytes(it).drop(1).toIntArray() } }
        }
        val parts = compact.mapNotNull { hexOnly(it) }.mapNotNull { p ->
            val data = dataAfter(p, header) ?: return@mapNotNull null
            val b = toBytes(data)
            if (b.isEmpty()) null else b[0] to b.drop(1)
        }
        if (parts.isEmpty()) return emptyList()
        // Single-line replies (one line holding the whole VIN) have no part numbers to sort by.
        if (parts.size == 1) return listOf(parts[0].second.toIntArray())
        val modules = mutableListOf<MutableMap<Int, List<Int>>>()
        for ((seq, bytes) in parts) {
            val m = modules.firstOrNull { seq !in it } ?: mutableMapOf<Int, List<Int>>().also { modules.add(it) }
            m[seq] = bytes
        }
        return modules.map { m -> m.toSortedMap().values.flatten().toIntArray() }
    }

    /** ATDPN returns e.g. "A6" or "6"; protocols 6-9 and A-C are CAN. */
    fun isCanProtocol(dpn: String): Boolean {
        val code = dpn.trim().uppercase(Locale.US).removePrefix("A")
        return code in setOf("6", "7", "8", "9", "A", "B", "C")
    }
}
