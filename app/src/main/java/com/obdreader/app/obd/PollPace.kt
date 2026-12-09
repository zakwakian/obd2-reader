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
