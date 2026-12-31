package com.obdreader.app.obd

/**
 * Notices when a Bluetooth LE link has gone slow. The phone asks for a fast link when it connects,
 * but the adapter can ask for a slower, battery-saving one at any time after that, and the phone may
 * agree; every request then takes several times as long. The adapter's own battery reading (ATRV)
 * doesn't involve the car, so the time it takes shows the speed of the link alone.
 */
class LinkPace {
    private var slowInARow = 0
    private var askedAt: Long? = null

    /** [command] took [tookMs], ending at [nowMs]. True when the fast link should be asked for again. */
    fun slowed(command: String, tookMs: Long, nowMs: Long): Boolean {
        if (command != LINK_ONLY) return false
        slowInARow = if (tookMs >= SLOW_MS) slowInARow + 1 else 0
        if (slowInARow < 2 || askedAt?.let { nowMs - it < ASK_AGAIN_MS } == true) return false
        askedAt = nowMs
        slowInARow = 0
        return true
    }

    companion object {
        const val LINK_ONLY = "ATRV"
        /** A fast link answers in about 50 ms. */
        const val SLOW_MS = 150L
        /** Never asked for more often than this: an adapter that insists on a slow link keeps it. */
        const val ASK_AGAIN_MS = 15_000L
    }
}
