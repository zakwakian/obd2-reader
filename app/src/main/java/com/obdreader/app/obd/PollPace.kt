package com.obdreader.app.obd

/**
 * How long live polling rests between rounds. Readings are rushed while someone is looking at them
 * (the Dashboard or Graphs tab, the Android Auto screen, the floating window), and eased off when
 * nobody is and no drive is being recorded, so the phone and the adapter aren't talking flat out
 * for nothing with the screen off. Eased off still means a round about every [UNWATCHED_ROUND_MS],
 * which keeps the drive's score, distance, top speed, g-force and alerts working as before.
 */
object PollPace {
    /** The rest while a tab is showing chosen readings: as fast as the adapter allows. */
    const val FOCUSED_REST_MS = 10L
    /** The usual rest between rounds. */
    const val REST_MS = 40L
    /** With nobody watching and nothing recording: about five rounds a second. */
    const val UNWATCHED_ROUND_MS = 200L

    /** What a performance timer is doing: nothing, ready for the car to move, or timing a run. */
    enum class TimedRun { OFF, READY, RUNNING }

    /**
     * What to ask for in one round while a run is timed on a car that answers one reading at a time:
     * the speed, plus one other in turn. A full round takes such a car seconds, which would leave a
     * hole in the run, and this way the other readings still come round. Null when [pids] has no speed.
     */
    fun timedRound(pids: List<Pid>, round: Int): List<Pid>? {
        val speed = pids.firstOrNull { it.number == Pids.SPEED } ?: return null
        val others = pids.filter { it != speed }
        return listOf(speed) + listOfNotNull(if (others.isEmpty()) null else others[Math.floorMod(round, others.size)])
    }

    /**
     * The extra standard readings (each a request the Dashboard doesn't need) to ask for this round:
     * those in [focused] (the phone's tab) every round, those in [onCar] (the Android Auto tiles) when
     * [everyRound] (a car that answers several at once; on others only on the slow turns, so the speed
     * keeps up), and then [turnTaking], the ones whose turn it is.
     */
    fun extrasNow(extras: List<Pid>, turnTaking: List<Pid>, focused: Set<String>, onCar: Set<String>, everyRound: Boolean): List<Pid> =
        (extras.filter { it.hex in focused || (everyRound && it.hex in onCar) } + turnTaking).distinctBy { it.hex }

    /**
     * The rest after a round that took [roundMs]. [focused]: a tab is showing chosen readings.
     * [watched]: something is on screen (phone, car or floating window). [recording]: a drive is
     * being recorded to a file, which wants every reading.
     */
    fun restMs(focused: Boolean, watched: Boolean, recording: Boolean, roundMs: Long): Long = when {
        watched && focused -> FOCUSED_REST_MS
        watched || recording -> REST_MS
        else -> maxOf(REST_MS, UNWATCHED_ROUND_MS - roundMs.coerceAtLeast(0L))
    }
}
