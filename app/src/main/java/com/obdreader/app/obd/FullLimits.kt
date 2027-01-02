package com.obdreader.app.obd

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

/**
 * The limits: above its limit a reading flashes red (on the car's own screen, where nothing may flash,
 * it stays red), until it's at the limit or below again. A limit belongs to the reading, so it's the same
 * on the Dashboard, full screen and in Android Auto, and each car keeps its own ([CarProfiles.KEYS]).
 *
 * They're saved in the car's own units (°C, km/h, kPa), like everything else, and shown in the units chosen.
 */
object FullLimits {

    /** The setting that holds them: "05:105.0,5C:130.0". */
    const val PREF = "full_limits"

    private val KEY = Regex("[A-Za-z0-9_]{1,20}")
    private const val MAX = 100
    private const val MOST = 1e7

    fun encode(limits: Map<String, Double>): String = limits.entries.take(MAX).joinToString(",") { (k, v) -> "$k:$v" }

    /** The saved limits back, skipping anything malformed. */
    fun decode(text: String?): Map<String, Double> = text.orEmpty().split(",").mapNotNull { one ->
        val key = one.substringBefore(":"); val v = one.substringAfter(":", "").toDoubleOrNull()
        if (KEY.matches(key) && v != null && abs(v) <= MOST) key to v else null // NaN fails the comparison
    }.take(MAX).toMap()

    /** A reading as the full screen dashboard shows it: in the units chosen, and in thousands where it is (the odometer). */
    fun shown(key: String, value: Double): Double = Units.value(key, value).let { if (Units.inThousands(key)) it / 1000 else it }
    fun shown(key: String, value: Double?): Double? = value?.let { shown(key, it) }

    /** The other way round: a number typed in the units chosen, as it's saved. */
    fun saved(key: String, shown: Double): Double {
        val zero = shown(key, 0.0)
        return round((shown - zero) / (shown(key, 1.0) - zero), 6)
    }

    /** [limits] with [key]'s set to [shown], or without it (null). First in the list, so a full one drops an old limit, not this. */
    fun with(limits: Map<String, Double>, key: String, shown: Double?): Map<String, Double> =
        if (shown == null) limits - key else mapOf(key to saved(key, shown)) + (limits - key)

    /** Whether [value] is over [limit], as they're written: at "105" with a limit of 105 it isn't. */
    fun over(value: Double?, limit: Double?, decimals: Int): Boolean = value != null && limit != null && round(value, decimals) > round(limit, decimals)

    private fun round(v: Double, decimals: Int): Double = 10.0.pow(decimals).let { floor(v * it + 0.5) / it }

    /** What a limit can be set to, for a reading whose scale runs from [min] to [max]: past the end of the scale too, except for a share of a whole. As it's written, so both ends can be typed. */
    fun range(min: Double, max: Double, unit: String, decimals: Int): ClosedFloatingPointRange<Double> =
        round(min, decimals)..round(if (unit == "%" && min == 0.0 && max == 100.0) max else max + (max - min) / 2, decimals)

    /** How far − and + move a limit: about a hundredth of the scale, in a round number (1, 5, 10, 50…). */
    fun step(min: Double, max: Double, decimals: Int): Double {
        val least = 10.0.pow(-decimals)
        var step = least
        while (true) {
            val five = step * 5; val ten = step * 10
            if (ten <= (max - min) / 80) step = ten else return if (five <= (max - min) / 80) round(five, decimals) else round(step, decimals)
        }
    }

    /** The next limit up or down from [from]: always a whole number of steps, within [range]. */
    fun move(from: Double, up: Boolean, step: Double, range: ClosedFloatingPointRange<Double>, decimals: Int): Double {
        val at = from / step
        val next = if (up) floor(at + 1e-6) + 1 else ceil(at - 1e-6) - 1
        return round(next * step, decimals).coerceIn(range.start, range.endInclusive)
    }

    /**
     * Where a limit starts when it's turned on: the reading's own warning level [warn], else a little
     * over the highest it has been ([highest]), so it doesn't flash straight away; else high on its scale.
     * Never over [top].
     */
    fun suggested(min: Double, max: Double, warn: Double?, highest: Double?, step: Double, decimals: Int, top: Double = max): Double {
        val v = warn ?: highest?.let { minOf(top, it + (max - min) * 0.1) } ?: (min + (max - min) * 0.8)
        return round(ceil(v / step - 1e-6) * step, decimals).coerceIn(min, top)
    }
}

/**
 * How the limit of the reading [key] can be set, in the units shown: [min] and [max] are its scale's ends.
 * Boost's gauge can be given other ends ([BoostScale]), which leaves its limit alone, so that goes by
 * the app's own scale and by the most any gauge can be set to.
 */
class LimitScale(key: String, min: Double, max: Double, unit: String, private val decimals: Int) {
    private val boost = key == Boost.KEY
    private val min = if (boost) FullLimits.shown(key, Boost.MIN) else min
    private val max = if (boost) FullLimits.shown(key, Boost.MAX) else max
    val range = if (boost) BoostScale.most else FullLimits.range(min, max, unit, decimals)
    val step = FullLimits.step(this.min, this.max, decimals)

    /** Where it starts when it's turned on ([FullLimits.suggested]). */
    fun suggested(warn: Double?, highest: Double?): Double =
        FullLimits.suggested(min, max, warn, highest, step, decimals, top = if (boost) range.endInclusive else max)

    fun move(from: Double, up: Boolean): Double = FullLimits.move(from, up, step, range, decimals)
}

/** The lowest and highest each reading has been since the app connected, in the car's own units. */
class Extremes {
    private val low = HashMap<String, Double>()
    private val high = HashMap<String, Double>()

    fun note(key: String, value: Double) {
        if (value.isNaN()) return
        if (value < (low[key] ?: Double.MAX_VALUE)) low[key] = value
        if (value > (high[key] ?: -Double.MAX_VALUE)) high[key] = value
    }

    fun low(key: String): Double? = low[key]
    fun high(key: String): Double? = high[key]
    fun clear() { low.clear(); high.clear() }
    /** Starts one reading afresh. */
    fun clear(key: String) { low.remove(key); high.remove(key) }
}

/**
 * What's typed on the number pad for a limit. It opens with the limit there is ([text]), and the
 * first digit typed takes that one's place ([fresh]); the delete key clears it instead.
 */
class NumberPad(start: String, private val decimals: Int, private val negative: Boolean) {
    var text: String = start
        private set
    var fresh: Boolean = start.isNotEmpty()
        private set

    /** The keys beside the 0: a minus and a point, where the reading has them. */
    val hasPoint get() = decimals > 0
    val hasMinus get() = negative

    fun digit(d: Int) {
        if (fresh) text = ""
        fresh = false
        val point = text.indexOf('.')
        if (text.count { it.isDigit() } >= MOST || (point >= 0 && text.length - point > decimals)) return
        text = when (text) { "0" -> "$d"; "-0" -> "-$d"; else -> text + d }
    }

    fun point() {
        if (!hasPoint) return
        if (fresh) text = ""
        fresh = false
        if ('.' in text) return
        text += if (text.isEmpty() || text == "-") "0." else "."
    }

    /** Turns the number negative, or back. */
    fun minus() {
        if (!negative) return
        fresh = false
        text = if (text.startsWith("-")) text.drop(1) else "-$text"
    }

    fun delete() {
        text = if (fresh) "" else text.dropLast(1)
        fresh = false
    }

    /** The number typed, or null while there isn't one. */
    val value: Double? get() = text.toDoubleOrNull()

    private companion object { const val MOST = 7 }
}
