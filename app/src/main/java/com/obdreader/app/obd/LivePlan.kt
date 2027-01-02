package com.obdreader.app.obd

/**
 * What live polling asks for in each round, so the readings on screen never wait behind the rest.
 *
 * Every round asks for the live readings (the ones on screen, or the fast ones with nothing chosen)
 * and then for at most one request's worth of the others, which take turns. Asking for all the others
 * together every few rounds, as the app did up to 2.8, held the live ones up for as long as that took:
 * a second or more on a Bluetooth LE adapter, and longer on a car that answers one reading at a time.
 *
 * [pids] are the readings every car is asked for, [extras] the further standard ones this car lists.
 */
class LivePlan(private val pids: List<Pid>, private val extras: List<Pid>) {

    /** One round: [live] first, then [others]. */
    data class Round(val live: List<Pid>, val others: List<Pid>)

    private var round = 0
    private var turn = 0
    private var nextMore = 0

    /**
     * The next round. [focused]: the readings on the phone's screen; [onCar]: those on the Android
     * Auto tiles, which are no focus, so everything else keeps its pace; [multi]: the car answers
     * several readings in one request; [busy]: a slower job is running beside the live readings, so the
     * others wait until it's done.
     */
    fun next(focused: Set<String>, onCar: Set<String>, multi: Boolean, busy: Boolean = false): Round {
        val live = if (focused.isNotEmpty()) (pids + extras).filter { it.hex in focused } else pids.filter { it.fast }
        // An extra reading on the car's screen is live too when it costs next to nothing; on a car that
        // answers one at a time it takes turns with the Dashboard's slower ones, so the speed keeps up.
        val shown = extras.filter { it.hex in onCar && it !in live }
        val now = if (multi) live + shown else live
        val rest = pids.filter { it !in now } + (if (multi) emptyList() else shown)
        val more = extras.filter { it !in now && it !in rest }

        if (busy) return Round(now, emptyList())
        val due = now.isEmpty() || round % (if (multi) OTHERS_EVERY else 1) == 0
        round++
        return Round(now, if (due) others(rest, more, if (multi) ElmClient.MAX_MULTI_PIDS else 1) else emptyList())
    }

    /**
     * The next request's worth ([n] readings at most) of the others: all of [rest] in turn, then one
     * request of [more], and again. Always split in the same places, so the requests stay the same ones.
     */
    private fun others(rest: List<Pid>, more: List<Pid>, n: Int): List<Pid> {
        val restParts = rest.chunked(n)
        val moreParts = more.chunked(n)
        val turns = restParts.size + (if (moreParts.isEmpty()) 0 else 1)
        if (turns == 0) return emptyList()
        val t = turn++ % turns
        return if (t < restParts.size) restParts[t] else moreParts[nextMore++ % moreParts.size]
    }

    companion object {
        /** On a car that answers several readings at once, the others get a request every this many rounds. */
        const val OTHERS_EVERY = 3

        /**
         * The readings to ask the car for, for the ones on screen ([focused]): boost is worked out from
         * manifold pressure, and a stand-in is asked for in place of the reading it stands in for
         * ([standInFor]: by the one asked for). Otherwise those would wait their turn among the slower ones.
         */
        fun asked(focused: Set<String>, standInFor: Map<String, String>): Set<String> {
            val needed = if (Boost.KEY in focused) focused + "0B" else focused
            return needed + standInFor.filterValues { it in needed }.keys
        }
    }
}
