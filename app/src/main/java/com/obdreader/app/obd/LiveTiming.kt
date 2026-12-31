package com.obdreader.app.obd

import java.util.Locale

/**
 * How promptly live readings came through on this connection, for the shared adapter log: how long
 * apart they were, the longest wait and which request was the slowest during it. The log itself only
 * goes back a few seconds, so without this a lag that comes and goes leaves no trace. Times and
 * request names only: no readings, no VIN. Call it from any thread.
 */
class LiveTiming(private val now: () -> Long) {
    private var last = 0L
    private var count = 0
    private var total = 0L
    private var longest = 0L
    private var longestAsked = ""
    private var slowest = 0L
    private var slowestAsked = ""
    private var lost = 0
    private var links = 0
    private var linkTotal = 0L

    /** The adapter took [tookMs] over [command]; [noReply] when it never answered. */
    @Synchronized
    fun asked(command: String, tookMs: Long, noReply: Boolean) {
        if (last == 0L) return
        if (noReply) lost++
        // The adapter measures the battery itself, so this one shows the link's own speed, without the car.
        else if (command == "ATRV") { links++; linkTotal += tookMs }
        if (tookMs > slowest) { slowest = tookMs; slowestAsked = command }
    }

    /** A live reading (the first request of a round) has just come in. */
    @Synchronized
    fun reading() {
        val t = now()
        if (last != 0L) {
            val gap = t - last
            count++
            total += gap
            if (gap > longest) { longest = gap; longestAsked = slowestAsked }
        }
        last = t
        slowest = 0L
        slowestAsked = ""
    }

    /** The car went quiet (ignition off): that wait isn't a lag. */
    @Synchronized
    fun pause() { last = 0L }

    /** For the top of the adapter log, or null before there's anything to say. [several]: how the car is asked. */
    @Synchronized
    fun summary(several: Boolean): String? {
        if (count == 0) return null
        fun s(ms: Long) = String.format(Locale.US, "%.2f s", ms / 1000.0)
        return buildString {
            append("Live data: every ${s(total / count)} on average, longest wait ${s(longest)}")
            if (longestAsked.isNotEmpty()) append(" (slowest request then: $longestAsked)")
            append(", ").append(if (several) "several readings at a time" else "one reading at a time")
            append(", replies that never came: $lost")
            if (links > 0) append(", adapter link ${linkTotal / links} ms")
        }
    }
}
