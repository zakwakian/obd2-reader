package com.obdreader.app.obd

/**
 * Which rounds of live polling say anything about the ignition. A car can list a reading it never
 * answers, and a stand-in ([CarCoverage.STAND_INS]) can turn out to be one: asked for alone, as when
 * it's the only graph on screen, that silence mustn't look like the ignition going off. So the further
 * readings ([extras]) never count, and a stand-in ([standIns]) counts once it has given a value.
 */
class IgnitionSigns(private val extras: Set<String>, standIns: Set<String>) {
    private val silent = standIns.toMutableSet()

    /** The reading [hex] gave a value that can be used. */
    fun answered(hex: String) { silent -= hex }

    /** The reading [hex] turned out to be no use on this car, whatever it answers. */
    fun useless(hex: String) { silent += hex }

    /** Whether a round that asked for [round] counts. */
    fun count(round: List<Pid>): Boolean = round.any { it.hex !in extras && it.hex !in silent }
}
