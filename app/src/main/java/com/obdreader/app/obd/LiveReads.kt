package com.obdreader.app.obd

/**
 * One round of live readings. On CAN cars it asks for several readings in one request, which is
 * several times faster; if the car doesn't support that, it switches to one at a time for the rest
 * of the connection.
 *
 * Only a car that has never answered several at once is taken for one that doesn't support it. On one
 * that has, a request without an answer is a reply that got lost, or a group this car won't answer
 * together: that group alone is then asked one at a time, and the rest stay fast.
 */
class LiveReads(startMulti: Boolean) {
    /** Whether readings are asked for several at a time. */
    var multi: Boolean = startMulti
        private set

    /** Whether the car has answered several at once on this connection. */
    private var works = false
    /** How often each group got no answer in a row while its first reading alone did. */
    private val refused = mutableMapOf<List<Int>, Int>()

    /**
     * Reads [wanted] into [values], each one's value by hex (null for one the car didn't answer).
     * Throws [AdapterTimeoutException] if the adapter stops replying; [values] then keeps the
     * readings that came before. [onAnswer] gets the readings of each request as soon as it's answered,
     * so the first ones aren't held back until the last has come.
     */
    suspend fun read(
        c: ElmClient,
        wanted: List<Pid>,
        values: MutableMap<String, Double?> = mutableMapOf(),
        onAnswer: (Map<String, Double?>) -> Unit = {},
    ): MutableMap<String, Double?> {
        fun answered(part: Map<String, Double?>) { values.putAll(part); onAnswer(part) }
        if (multi) {
            for (chunk in wanted.chunked(ElmClient.MAX_MULTI_PIDS)) {
                val group = chunk.map { it.number }
                if ((refused[group] ?: 0) >= MAX_REFUSALS) {
                    for (p in chunk) answered(mapOf(p.hex to c.readPid(p)))
                    continue
                }
                var got = c.readPids(chunk)
                if (got.isEmpty() && chunk.size > 1) {
                    // The car is quiet (ignition off), the reply got lost, or it doesn't answer these
                    // together. If a single request works, it isn't quiet.
                    val single = c.readPid(chunk.first())
                    if (single != null) {
                        answered(mapOf(chunk.first().hex to single))
                        if (works) {
                            refused.merge(group, 1, Int::plus)
                            continue // the others keep their last values until the next turn
                        }
                        // Once more before giving up on asking for several for good.
                        got = c.readPids(chunk)
                        if (got.isEmpty()) {
                            multi = false
                            break
                        }
                    }
                }
                if (got.isNotEmpty()) {
                    refused.remove(group)
                    if (chunk.size > 1) works = true
                }
                answered(chunk.associate { it.hex to got[it] })
            }
        }
        if (!multi) {
            for (p in wanted) if (p.hex !in values || values[p.hex] == null) answered(mapOf(p.hex to c.readPid(p)))
        }
        return values
    }

    private companion object {
        /** A group that goes unanswered this many times in a row is asked one at a time from then on. */
        const val MAX_REFUSALS = 3
    }
}
