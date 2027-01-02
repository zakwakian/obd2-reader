package com.obdreader.app.obd

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Where the boost gauge starts and ends, which the user can set: a diesel's turbo gives about 0 to
 * 30 psi and a petrol engine's about -15 to 15, so one scale can't suit both. It's only the gauge's
 * scale; the limit ([FullLimits]) and the lowest and highest are something else. Each car keeps its
 * own ([CarProfiles.KEYS]), saved in kPa like every other pressure.
 */
object BoostScale {

    /** The setting that holds it: "0.0:206.8". Missing for the app's own scale. */
    const val PREF = "boost_scale"

    /** The gauge's two ends, in kPa. */
    data class Range(val start: Double, val end: Double)

    val STANDARD = Range(Boost.MIN, Boost.MAX)

    /** The chosen car's, read with the units (AppPrefs.applyUnits). */
    @Volatile var now: Range = STANDARD

    private const val LOWEST_KPA = -104.0
    private const val HIGHEST_KPA = 560.0
    private const val LEAST_KPA = 25.0

    fun encode(r: Range): String = "${r.start}:${r.end}"

    /** The saved scale back, or null if it isn't one. */
    fun decode(text: String?): Range? {
        val p = text.orEmpty().split(":")
        val start = p[0].toDoubleOrNull() ?: return null
        val end = p.getOrNull(1)?.toDoubleOrNull() ?: return null
        return Range(start, end).takeIf { p.size == 2 && start >= LOWEST_KPA && end <= HIGHEST_KPA && end - start >= LEAST_KPA }
    }

    /** What it can be set to in the units chosen: round numbers, [step] apart, [gap] at least between its ends. */
    private class Grid(val step: Double, val lowest: Double, val highest: Double, val gap: Double, val petrol: Shown, val diesel: Shown)

    /** The two ends in the units chosen. */
    data class Shown(val start: Double, val end: Double)

    private val grid: Grid get() = when (Units.pressure) {
        Units.Pressure.KPA -> Grid(5.0, -100.0, 550.0, 30.0, Shown(-100.0, 100.0), Shown(0.0, 200.0))
        Units.Pressure.PSI -> Grid(1.0, -15.0, 80.0, 5.0, Shown(-15.0, 15.0), Shown(0.0, 30.0))
        Units.Pressure.BAR -> Grid(0.1, -1.0, 5.5, 0.3, Shown(-1.0, 1.0), Shown(0.0, 2.0))
    }

    /** What a petrol engine's turbo usually gives, with the vacuum it pulls below zero. */
    val petrol: Shown get() = grid.petrol
    /** What a diesel's turbo usually gives. */
    val diesel: Shown get() = grid.diesel
    val step: Double get() = grid.step
    /** Decimals the ends are written with: whole numbers, except in bar. */
    val decimals: Int get() = if (Units.pressure == Units.Pressure.BAR) 1 else 0

    /** [r] in the units chosen, within what the sheet can set, so either end can always be moved from there. */
    fun shown(r: Range): Shown = grid.let { g ->
        val start = round(r.start * Units.pressure.perKpa).coerceIn(g.lowest, round(g.highest - g.gap))
        Shown(start, round(r.end * Units.pressure.perKpa).coerceIn(round(start + g.gap), g.highest))
    }

    /** [s] as it's saved; the app's own scale when it's written the same. */
    fun saved(s: Shown): Range = if (s == shown(STANDARD)) STANDARD else Range(kpa(s.start), kpa(s.end))

    /** As far as either end can go: what boost's limit can be too, whatever the gauge is set to. */
    val most: ClosedFloatingPointRange<Double> get() = grid.lowest..grid.highest

    /** How far the start can go, with the end at [end]; and the end, with the start at [start]. */
    fun startRange(end: Double): ClosedFloatingPointRange<Double> = grid.lowest..round(end - grid.gap)
    fun endRange(start: Double): ClosedFloatingPointRange<Double> = round(start + grid.gap)..grid.highest

    /** One end as it's written: "-15", "2.1". */
    fun text(v: Double): String = String.format(java.util.Locale.US, "%.${decimals}f", if (v == 0.0) 0.0 else v).replace('-', '\u2212')

    /** "-15 to 22 psi". */
    fun text(s: Shown): String = "${text(s.start)} to ${text(s.end)} ${Units.pressure.unit}"

    private fun kpa(v: Double) = 1000.0.let { floor(v / Units.pressure.perKpa * it + 0.5) / it }
    private fun round(v: Double): Double = 10.0.pow(decimals).let { t -> (floor(abs(v) * t + 0.5) / t).let { if (v < 0) -it else it } }.let { if (it == 0.0) 0.0 else it }
}
