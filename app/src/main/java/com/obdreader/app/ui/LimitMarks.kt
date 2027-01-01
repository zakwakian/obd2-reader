package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.obd.FullLimits
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A piece of the Dashboard that shows one reading, and turns red while it's over its limit. */
interface LimitReadout { val marks: LimitMarks }

/** A main display with both speed and engine speed: each has its own limit, and the number over it gets a red plate. */
interface LimitMain {
    val speedMarks: LimitMarks?
    val rpmMarks: LimitMarks?

    /** [words] for a screen reader, with which of the two is over its limit. */
    fun limitWords(words: String): String = words +
        (if (speedMarks?.over == true) ". Speed over its limit" else "") + if (rpmMarks?.over == true) ". Engine speed over its limit" else ""
}

/** The space round a small number on its red plate, as a share of its size. */
internal const val ROOM = 0.34f

/**
 * One reading's limit, lowest and highest on the normal Dashboard and on the car's screen, for the view
 * that draws the reading. The view asks for its colours here ([ground], [ink], [track]): over the limit
 * they fade to white on red and back, in step with the full screen dashboard ([AlarmFlash]), or stay
 * that way in the car ([steady]), where nothing may flash.
 *
 * Values are in the units shown, like the reading itself.
 */
class LimitMarks(private val view: View, private val decimals: Int, private val redraw: () -> Unit = { view.invalidate() }) {
    private val light = view.context.themeInt(R.attr.obdIsLight, 0) != 0
    private val danger = view.context.themeColor(R.attr.obdDanger)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Above this the reading is over its limit; null for no limit. */
    var limit: Double? = null
        set(v) { if (field != v) { field = v; check(); redraw() } }

    /** Solid red instead of fading: on the car's screen. */
    var steady = false

    /** Whether the lowest and highest have a line of their own under the reading. */
    var rangeLine = false
        set(v) { if (field != v) { field = v; view.requestLayout(); redraw() } }

    private var value: Double? = null
    private var low: Double? = null
    private var high: Double? = null

    /** Whether the reading is above its limit now. */
    var over = false
        private set

    /** How red it is at the moment, 0 to 1. */
    var level = 0f
        private set

    /** The reading as it arrives; null while there's none. */
    fun note(v: Double?) { value = v; check() }

    /** Draws the reading again, which also starts a fade that stopped while the screen was off. */
    fun wake() = redraw()

    private fun check() { over = FullLimits.over(value, limit, decimals) }

    fun setRange(low: Double?, high: Double?) {
        if (this.low == low && this.high == high) return
        this.low = low; this.high = high
        if (rangeLine) redraw()
    }

    /** At the start of each drawing. True while it's fading, so the view has to draw again for the next frame. */
    fun begin(): Boolean {
        level = if (!over) 0f else if (steady) 1f else AlarmFlash.level()
        return over && !steady && AlarmFlash.moves
    }

    /** A panel's colour: red over the limit. */
    fun ground(c: Int): Int = if (level <= 0f) c else ColorUtils.blendARGB(c, RED, level)

    /**
     * Lettering on the panel: white over the limit. Dark letters change at once, where white starts to
     * read well on the red: fading them would lose them halfway.
     */
    fun ink(c: Int): Int = when {
        level <= 0f -> c
        light || ColorUtils.calculateLuminance(c) < DARK -> if (level < WHITE_FROM) c else Color.WHITE
        else -> ColorUtils.blendARGB(c, Color.WHITE, level)
    }

    /** The unlit part of a bar or of a digital display's segments. */
    fun track(c: Int): Int = if (level <= 0f) c else ColorUtils.blendARGB(c, UNLIT, level)

    /**
     * For a number that's part of a bigger display: a red plate behind [text], which is about to be drawn
     * at [x], [y] with [paint]. Returns the colour to draw it in instead of [c]. [tall]: how high the figures
     * stand, and [round]: how round its corners are, both as a share of the text size.
     */
    fun plate(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint, c: Int, room: Float = 0.1f, tall: Float = 0.76f, round: Float = 0.14f): Int {
        if (level <= 0f) return c
        val w = paint.measureText(text); val size = paint.textSize; val pad = size * room
        val left = when (paint.textAlign) { Paint.Align.CENTER -> x - w / 2f; Paint.Align.RIGHT -> x - w; else -> x }
        fill.color = ColorUtils.setAlphaComponent(RED, (level * 255f).roundToInt())
        val r = size * round
        // Small ones have room for the tail of "rpm"'s p.
        canvas.drawRoundRect(left - pad, y - size * (tall + 0.08f), left + w + pad, y + size * (if (room > 0.3f) 0.26f else 0.09f), r, r, fill)
        return ink(c)
    }

    /** The limit on a bar that runs from [left] to [right] for [min] to [max]: a red line across it, with a gap each side so it shows on any bar. */
    fun tick(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float, min: Double, max: Double, ground: Int, dp: Float) {
        val x = left + (right - left) * (at(min, max) ?: return)
        fill.color = ground(ground)
        canvas.drawRect(x - 3f * dp, top - 3f * dp, x + 3f * dp, bottom + 3f * dp, fill)
        fill.color = if (level > 0f) ink(danger) else danger
        canvas.drawRect(x - 1.5f * dp, top - 3f * dp, x + 1.5f * dp, bottom + 3f * dp, fill)
    }

    /** How far along a scale from [min] to [max] the limit is, or null without one. */
    fun at(min: Double, max: Double): Float? = limit?.let { ((it - min) / (max - min)).coerceIn(0.0, 1.0).toFloat() }

    /** "↓45  ↑108", or null while there's nothing to show. */
    val range: String? get() {
        val l = low; val h = high
        return if (l == null || h == null || value == null) null else "\u2193${brief(l)}  \u2191${brief(h)}"
    }

    /** As the full screen dashboard writes them: five figures and up in thousands. */
    private fun brief(v: Double): String = when {
        abs(v) < 10_000 -> text(v)
        abs(v) < 99_950 -> String.format(Locale.US, "%.1fk", v / 1000)
        else -> "${(v / 1000).roundToInt()}k"
    }

    private fun text(v: Double) = String.format(Locale.US, "%.${decimals}f", v).let { if (it.startsWith("-") && it.none { c -> c in '1'..'9' }) it.drop(1) else it }

    /** Draws the lowest and highest at [x], [y], smaller if they'd be wider than [room]. */
    fun drawRange(canvas: Canvas, x: Float, y: Float, room: Float, paint: Paint, c: Int, size: Float) {
        val s = range ?: return
        paint.textSize = size
        val w = paint.measureText(s)
        if (w > room) paint.textSize = size * room / w
        paint.color = ink(c)
        canvas.drawText(s, x, y, paint)
        paint.textSize = size
    }

    /** [words] ("Coolant 107 °C") with the limit it's over, and its lowest and highest, for a screen reader. */
    fun spoken(words: String): String {
        val l = low; val h = high
        return words + (if (over) ", over its limit of ${text(limit!!)}" else "") +
            if (l != null && h != null && value != null) ". Minimum ${text(l)}, maximum ${text(h)}" else ""
    }

    companion object {
        /** The red a reading over its limit turns, in every style: white reads well on it. */
        const val RED = 0xFFC4161C.toInt()
        private const val UNLIT = 0x4DFFFFFF
        private const val WHITE_FROM = 0.6f
        private const val DARK = 0.18

        /** The extra height a readout takes for its line with the lowest and highest, in dp. */
        const val LINE = 16f

        fun rangePaint(context: Context, mono: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = if (mono) context.monoTypeface() else context.uiTypeface(500); fontFeatureSettings = "tnum"
        }
    }
}

/**
 * The same for a readout made of ordinary text on a panel ([box]): Race telemetry's numbers and the Digital
 * cockpit's glass. It recolours the panel and the text while the reading is over its limit.
 *
 * [range] is the text under the reading with the lowest and highest, if it has one.
 */
class LimitPanel(val box: View, private val face: GradientDrawable?, surface: Int?, texts: List<TextView>, decimals: Int, private val range: TextView? = null) : LimitReadout {
    override val marks = LimitMarks(box, decimals, ::apply)
    private val inks = (texts + listOfNotNull(range)).map { it to it.currentTextColor }
    private val plain = surface ?: ColorUtils.setAlphaComponent(LimitMarks.RED, 0)
    private var running = false
    private var painted = false
    private val frame = Runnable { running = false; apply() }

    fun note(v: Double?) { marks.note(v); if (marks.over || painted) apply() }

    private fun apply() {
        val fading = marks.begin()
        if (marks.level > 0f || painted) {
            face?.setColor(marks.ground(plain))
            inks.forEach { (t, c) -> marks.ink(c).let { if (t.currentTextColor != it) t.setTextColor(it) } }
            painted = marks.level > 0f
        }
        range?.visibility = if (marks.rangeLine) View.VISIBLE else View.GONE
        range?.let { val s = marks.range ?: " "; if (it.text.toString() != s) it.text = s }
        if (fading && !running && box.isShown) { running = true; box.postOnAnimation(frame) }
    }
}
