package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How each style draws the parts of the full screen dashboard: its numbers, round gauges, rev bar
 * and panel meters. Everything is drawn in whatever units the canvas is scaled to (the full screen
 * views use dp), so one drawing serves the phone, a tablet and the small preview in the settings.
 *
 * Glows are drawn as soft outlines, never as blurred shadows: blurred shadows here once made an
 * emulator run out of memory while turning the screen (see [AtomicDashView]).
 *
 * [alarm] is the same style as a reading over its limit flashes: white on red, whatever its colours are.
 */
internal class FullSkin(private val context: Context, val alarm: Boolean = false) {

    /** A colour of the theme's, or [red] for this skin's red version. */
    private fun tone(attr: Int, red: Int = Color.WHITE): Int = if (alarm) red else context.themeColor(attr)

    val layout = context.dashLayout()
    val bg = opaque(tone(R.attr.obdBg, DEEP))
    val panel = tone(R.attr.obdSurface, DEEP)
    /** The red a reading over its limit flashes in. */
    val deep = DEEP
    val outline = tone(R.attr.obdOutline, VEIL)
    val fg = tone(R.attr.obdTextPrimary)
    val muted = tone(R.attr.obdTextSecondary)
    val track = tone(R.attr.obdTrack, VEIL)
    val red = tone(R.attr.obdDanger)
    val redText = tone(R.attr.obdDangerText)
    val accent = context.themeColor(R.attr.obdAccent)
    val accentText = context.themeColor(R.attr.obdAccentText)
    val onAccent = context.themeColor(R.attr.obdOnAccent)
    val s1 = tone(R.attr.obdStripe1)
    val s2 = tone(R.attr.obdStripe2)
    val ring = tone(R.attr.obdRing)
    val roundel = tone(R.attr.obdRoundel, DEEP)
    val roundelInk = tone(R.attr.obdRoundelInk)
    val lit = context.themeBool(R.attr.obdGlow)
    val light = context.themeBool(R.attr.obdIsLight)
    val radius = context.themeDimen(R.attr.obdCardRadius) / context.resources.displayMetrics.density
    val skew = context.skewDegrees()

    /** The wasteland layouts: their display's glass, ink, dim ink and unlit segments. */
    val fieldUnit = layout == DashLayout.FIELD || layout == DashLayout.FIELD2
    val atomic = layout == DashLayout.ATOMIC
    val screen by lazy { tone(R.attr.obdScreen, DEEP) }
    val screenEdge by lazy { tone(R.attr.obdScreenEdge, DEEP) }
    val ink by lazy { tone(R.attr.obdScreenInk) }
    val dim by lazy { tone(R.attr.obdScreenDim) }
    val faint by lazy { tone(R.attr.obdScreenFaint, VEIL) }
    val bezel by lazy { context.themeColor(R.attr.obdBezel) }
    val bezelLight by lazy { context.themeColor(R.attr.obdBezelLight) }
    val face by lazy { tone(R.attr.obdFace, DEEP) }
    val faceInk by lazy { tone(R.attr.obdFaceInk) }
    /** What a limit's mark stands on beside the bar: the panel as it looks on the page. */
    val under by lazy { if (fieldUnit) screen else if (layout == DashLayout.HAIRLINE) bg else ColorUtils.blendARGB(bg, opaque(panel), Color.alpha(panel) / 255f) }

    /** Names in capitals with open spacing, as the style's own readouts have them. */
    val caps = layout == DashLayout.CYBERPUNK || layout == DashLayout.RETRO || layout == DashLayout.RALLY || atomic || fieldUnit

    val ui400: Typeface = context.uiTypeface(400)
    val ui500: Typeface = context.uiTypeface(500)
    val ui600: Typeface = context.uiTypeface(600)
    val mono: Typeface by lazy { context.monoTypeface() }
    val round: Typeface by lazy { context.atomicTypeface() }
    val lcd: Typeface by lazy { context.lcdTypeface() }

    /** The style's lettering for numbers (Retro digital's are drawn with [lcd]). */
    val numbers: Typeface = when (layout) {
        DashLayout.COCKPIT -> ui400
        DashLayout.HAIRLINE -> context.uiTypeface(300)
        DashLayout.RETRO -> context.lcdTypeface()
        DashLayout.ATOMIC, DashLayout.FIELD, DashLayout.FIELD2 -> context.monoTypeface()
        else -> context.displayTypeface()
    }
    /** The lettering for names. */
    val names: Typeface get() = when {
        atomic -> round
        fieldUnit -> mono
        caps -> ui600
        else -> ui500
    }
    private val tight = if (layout == DashLayout.HAIRLINE) -0.03f else 0f

    /** Colour of names and units beside a number. */
    val nameInk = when {
        layout == DashLayout.CYBERPUNK -> s1
        layout == DashLayout.RALLY -> fg
        layout == DashLayout.FIELD -> tone(R.attr.obdScreenDim)
        layout == DashLayout.FIELD2 -> tone(R.attr.obdScreenInk)
        else -> muted
    }
    val unitInk = if (fieldUnit) tone(R.attr.obdScreenInk) else muted
    /** The style's own colour for a normal number, and for one past its warning level. */
    val numberInk = when {
        layout == DashLayout.RETRO || atomic -> s1
        fieldUnit -> tone(R.attr.obdScreenInk)
        else -> fg
    }
    val hotInk = if (fieldUnit) red else redText

    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val dots = DashPathEffect(floatArrayOf(2f, 4f), 0f)

    private fun opaque(c: Int) = c or 0xFF000000.toInt()

    // ---------- Text ----------

    private fun ready(size: Float, colour: Int, face: Typeface, align: Paint.Align, spacing: Float): Paint = letters.apply {
        typeface = face; textSize = size; color = colour; textAlign = align; letterSpacing = spacing
        style = Paint.Style.FILL; strokeWidth = 0f
        fontFeatureSettings = "tnum"
    }

    fun text(canvas: Canvas, s: String, x: Float, y: Float, size: Float, colour: Int, face: Typeface = ui500, align: Paint.Align = Paint.Align.LEFT, spacing: Float = 0f) {
        canvas.drawText(s, x, y, ready(size, colour, face, align, spacing))
    }

    fun width(s: String, size: Float, face: Typeface, spacing: Float = 0f): Float = ready(size, 0, face, Paint.Align.LEFT, spacing).measureText(s)

    /** [s] shortened with "…" to fit [room]. Which bank and sensor it is ("B1S2") always stays, so two readings can't look the same. */
    fun fitted(s: String, size: Float, face: Typeface, spacing: Float, room: Float): String {
        val p = ready(size, 0, face, Paint.Align.LEFT, spacing)
        val end = BANK_END.find(s)?.value ?: return fitText(p, s, room)
        if (p.measureText(s) <= room) return s
        return fitText(p, s.dropLast(end.length), room - p.measureText(end)) + end
    }

    /** [size], or smaller so that [s] fits [room]. */
    fun fitSize(s: String, size: Float, face: Typeface, room: Float, spacing: Float = 0f): Float {
        val w = width(s, size, face, spacing)
        if (w <= room || w <= 0f) return size
        // Letters don't shrink quite evenly, so check: a hair too wide would cut the last ones off.
        var fit = size * (room / w).coerceAtLeast(0.2f)
        repeat(6) { if (width(s, fit, face, spacing) > room) fit *= 0.99f }
        return fit
    }

    /** Text with a soft light round it, on the glowing styles. */
    fun glowText(canvas: Canvas, s: String, x: Float, y: Float, size: Float, colour: Int, face: Typeface, align: Paint.Align, spacing: Float = 0f, glow: Int = colour) {
        val p = ready(size, colour, face, align, spacing)
        if (lit) {
            p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
            p.color = ColorUtils.setAlphaComponent(glow, 40); p.strokeWidth = size * 0.18f; canvas.drawText(s, x, y, p)
            p.color = ColorUtils.setAlphaComponent(glow, 70); p.strokeWidth = size * 0.09f; canvas.drawText(s, x, y, p)
            p.style = Paint.Style.FILL; p.strokeWidth = 0f; p.color = colour
        }
        canvas.drawText(s, x, y, p)
    }

    /** A number in the style's own lettering, with its baseline at [y]. Retro digital's needs [cells]; see [lcdNumber]. */
    fun number(canvas: Canvas, s: String, x: Float, y: Float, size: Float, colour: Int, align: Paint.Align = Paint.Align.CENTER) {
        when {
            layout == DashLayout.CYBERPUNK && size > 24f -> {
                // The glitch: a cyan and a magenta copy either side of the digits.
                val d = size / 28f
                text(canvas, s, x - d, y, size, ColorUtils.setAlphaComponent(s1, 190), numbers, align)
                text(canvas, s, x + d, y, size, ColorUtils.setAlphaComponent(s2, 190), numbers, align)
                text(canvas, s, x, y, size, colour, numbers, align)
            }
            fieldUnit || atomic -> glowText(canvas, s, x, y, size, colour, numbers, align)
            else -> text(canvas, s, x, y, size, colour, numbers, align, tight)
        }
    }

    fun numberWidth(s: String, size: Float) = width(s, size, numbers, tight)
    fun numberSize(s: String, size: Float, room: Float) = fitSize(s, size, numbers, room, tight)

    /** A number on Retro digital's segments, over its unlit cells. [s] null shows every cell's dash. Returns its width. */
    fun lcdNumber(canvas: Canvas, s: String?, cells: Int, decimals: Int, x: Float, y: Float, size: Float, colour: Int, align: Paint.Align = Paint.Align.CENTER): Float {
        val n = maxOf(cells, s?.count { it != '.' } ?: 0)
        val w = lcdWidth(n, decimals, size)
        val left = when (align) { Paint.Align.CENTER -> x - w / 2f; Paint.Align.RIGHT -> x - w; else -> x }
        val shown = lcdCells(s, n).let { if (s == null && decimals > 0) it.dropLast(decimals) + "." + it.takeLast(decimals) else it }
        // The font squeezes its point between two digits, where it hardly shows: here it has a gap of its own.
        fun row(t: String, draw: (String, Float) -> Unit) {
            val at = t.indexOf('.')
            if (at < 0) { draw(t, left); return }
            val end = left + width(t.take(at), size, lcd)
            draw(t.take(at), left); draw(".", end + size * LCD_GAP * 0.45f); draw(t.drop(at + 1), end + size * LCD_GAP)
        }
        row(lcdGhost(n, decimals)) { t, at -> text(canvas, t, at, y, size, track, lcd) }
        row(shown) { t, at -> glowText(canvas, t, at, y, size, colour, lcd, Paint.Align.LEFT) }
        return w
    }

    /** How wide [lcdNumber] is, with [cells] digits. */
    private fun lcdWidth(cells: Int, decimals: Int, size: Float) = width("8".repeat(maxOf(cells, decimals + 1)), size, lcd) + if (decimals > 0) size * LCD_GAP else 0f

    /** Its size, at most [size], in [room]. */
    fun lcdFit(cells: Int, decimals: Int, size: Float, room: Float) = lcdWidth(cells, decimals, size).let { if (it <= room) size else size * room / it }

    // ---------- Shapes ----------

    fun polX(cx: Float, r: Float, deg: Float) = cx + r * sin(Math.toRadians(deg.toDouble())).toFloat()
    fun polY(cy: Float, r: Float, deg: Float) = cy - r * cos(Math.toRadians(deg.toDouble())).toFloat()

    /** A line outwards from ([cx], [cy]) at [deg] degrees clockwise from straight up. */
    private fun ray(canvas: Canvas, cx: Float, cy: Float, r0: Float, r1: Float, deg: Float, colour: Int, w: Float, cap: Paint.Cap = Paint.Cap.ROUND) {
        stroke.color = colour; stroke.strokeWidth = w; stroke.strokeCap = cap; stroke.shader = null
        canvas.drawLine(polX(cx, r0, deg), polY(cy, r0, deg), polX(cx, r1, deg), polY(cy, r1, deg), stroke)
    }

    /** An arc from [d0] to [d1], degrees clockwise from straight up. */
    private fun arc(canvas: Canvas, cx: Float, cy: Float, r: Float, d0: Float, d1: Float, colour: Int, w: Float, cap: Paint.Cap = Paint.Cap.BUTT, shader: Shader? = null) {
        if (d1 - d0 <= 0.2f) return
        stroke.color = colour; stroke.strokeWidth = w; stroke.strokeCap = cap; stroke.shader = shader
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, d0 - 90f, d1 - d0, false, stroke)
        stroke.shader = null
    }

    private fun panelRect(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, round: Float, colour: Int) {
        fill.shader = null; fill.color = colour
        canvas.drawRoundRect(l, t, r, b, round, round, fill)
    }

    // ---------- Round gauges ----------

    /** What a round gauge shows. [frac] and [warn] are 0 to 1 along its scale. */
    class Gauge(
        val label: String, val unit: String, val frac: Float, val warn: Float?, val text: String?, val hot: Boolean,
        /** One of the two big dials (Twin dials): a scale with numbers. */
        val big: Boolean = false,
        /** Numbers round a big dial: how far along the scale, and the text. */
        val marks: List<Pair<Float, String>> = emptyList(),
        /** The big rev dial rather than the speed dial. */
        val rev: Boolean = false,
        /** The top of a big dial's scale: thousands of rpm, or the speed. */
        val top: Float = 0f,
        /** The reading's own colour, in Race telemetry. */
        val channel: Int = 0,
        /** Retro digital: how many digits, and how many after the point. */
        val cells: Int = 3, val decimals: Int = 0,
        /** No reading from this car: "N/A", and no needle. */
        val none: Boolean = false,
        /** How many fine steps a big dial's scale has, so its marks meet its numbers. */
        val steps: Int = 32,
        /** The room for the name and the smallest it may be, in the gauge's own 200 by 200 units. */
        val nameRoom: Float = 196f, val nameLeast: Float = 11f,
        /** What to write where [label] doesn't fit. */
        val tight: String? = null,
        /** The reading's limit along the scale (0 to 1), marked across it. */
        val limit: Float? = null,
        /** The lowest and highest it has been, in small under the number. */
        val low: String? = null, val high: String? = null,
        /** The limit in their place while the readings are chosen ([footLit] when there is one). */
        val foot: String? = null, val footLit: Boolean = false,
    )

    /** Draws [g] in the square of [size] whose top left corner is ([x], [y]). */
    fun gauge(canvas: Canvas, g: Gauge, x: Float, y: Float, size: Float) {
        canvas.save()
        canvas.translate(x, y); canvas.scale(size / 200f, size / 200f)
        // Flashing red, a gauge without a disc of its own stands on one.
        if (alarm && !atomic && layout != DashLayout.RALLY) { fill.shader = null; fill.color = DEEP; canvas.drawCircle(100f, 100f, 99f, fill) }
        when {
            atomic -> if (g.big) atomicDial(canvas, g) else atomicGauge(canvas, g)
            layout == DashLayout.FIELD -> fieldGauge(canvas, g)
            layout == DashLayout.FIELD2 -> needleGauge(canvas, g)
            else -> arcGauge(canvas, g)
        }
        canvas.restore()
    }

    /** A limit's mark across a round scale, from [r0] to [r1], edged so it shows on the scale's own red. */
    private fun limitMark(canvas: Canvas, cx: Float, cy: Float, r0: Float, r1: Float, deg: Float, edge: Int = bg, colour: Int = red) {
        ray(canvas, cx, cy, r0, r1, deg, edge, 7.5f, Paint.Cap.BUTT)
        ray(canvas, cx, cy, r0, r1, deg, colour, 4f, Paint.Cap.BUTT)
    }

    /** The small line under a gauge's number (see [Gauge.foot]). */
    private fun foot(canvas: Canvas, g: Gauge, y: Float, colour: Int, lit: Int = accentText, face: Typeface = ui600, room: Float = 104f, size: Float = 15f) {
        val s = g.foot ?: if (g.low != null && g.high != null) "${g.low}  ${g.high}" else return
        text(canvas, s, 100f, y, maxOf(g.nameLeast, fitSize(s, maxOf(size, g.nameLeast), face, room)), if (g.footLit) lit else colour, face, Paint.Align.CENTER)
    }

    private fun arcGauge(canvas: Canvas, g: Gauge) {
        val c = 100f
        val f = g.frac.coerceIn(0f, 1f)
        val fw = g.warn ?: 2f
        val big = g.big
        fun at(p: Float) = -135f + 270f * p
        fun band(r: Float, f0: Float, f1: Float, colour: Int, w: Float, cap: Paint.Cap = Paint.Cap.BUTT, shader: Shader? = null) = arc(canvas, c, c, r, at(f0), at(f1), colour, w, cap, shader)
        val dimRed = ColorUtils.blendARGB(opaqueTrack(), red, 0.28f)
        fun segments(r: Float, w: Float, n: Int, gap: Float, on: (Float, Boolean) -> Int) {
            for (i in 0 until n) {
                val f0 = i / n.toFloat(); val f1 = (i + 1) / n.toFloat()
                val redPart = f0 >= fw - 0.001f
                val isOn = f > 0.003f && (i + 0.5f) / n <= f
                band(r, f0 + gap, f1 - gap, if (isOn) on(i / (n - 1f), redPart) else if (redPart) dimRed else track, w)
            }
        }
        fun ticks(r0: Float, r1: Float, n: Int, colour: Int, w: Float) {
            for (i in 0..n) ray(canvas, c, c, r0, r1, at(i / n.toFloat()), if (i / n.toFloat() >= fw) red else colour, w, Paint.Cap.BUTT)
        }
        fun marks(r: Float, size: Float, colour: Int, past: Int = redText) = g.marks.forEach { (p, s) ->
            text(canvas, s, polX(c, r, at(p)), polY(c, r, at(p)) + size * 0.36f, size, if (p >= fw) past else colour, ui500, Paint.Align.CENTER)
        }
        /** A big dial's long marks, one at each of its numbers. */
        fun numbered(r0: Float, r1: Float, colour: Int, w: Float) = g.marks.forEach { (p, _) -> ray(canvas, c, c, r0, r1, at(p), if (p >= fw) red else colour, w, Paint.Cap.BUTT) }
        fun label(y: Float, size: Float, colour: Int) {
            if (big) {
                val s = if (caps) g.label.uppercase(Locale.getDefault()) else g.label
                text(canvas, s, c, y, size, colour, if (caps) ui600 else ui500, Paint.Align.CENTER, if (caps) 0.08f else 0f)
            } else name(canvas, g, y, size, colour, if (caps) ui600 else ui500, if (caps) 0.08f else 0f)
        }
        fun unit(y: Float, colour: Int = muted, size: Float = if (big) 13f else 15f) { if (!g.none) text(canvas, g.unit, c, y, size, colour, ui500, Paint.Align.CENTER) }
        val s = if (g.none) "N/A" else g.text ?: "—"
        val len = s.length
        val base = if (big) (if (len > 4) 35f else if (len > 3) 46f else 58f) else if (len > 3) 38f else 46f
        fun digits(y: Float, size: Float, normal: Int = fg, hot: Int = redText, room: Float = 112f) =
            number(canvas, s, c, y, numberSize(s, size, room), if (g.none) muted else if (g.hot) hot else normal)
        when (layout) {
            DashLayout.LIVERY -> {
                if (big) {
                    segments(90f, 15f, 16, 0.004f) { _, r -> if (r || g.hot) red else ring }
                    fill.shader = null; fill.color = roundel; canvas.drawCircle(c, c, 68f, fill)
                    val n = s.replace(",", "")
                    number(canvas, n, c, 114f, if (n.length > 3) 36f else if (n.length > 2) 44f else 50f, if (g.hot) red else roundelInk)
                    text(canvas, g.unit, c, 136f, 12f, ColorUtils.setAlphaComponent(roundelInk, 190), ui600, Paint.Align.CENTER)
                    label(186f, 14f, fg)
                } else {
                    fill.shader = null; fill.color = bg; canvas.drawCircle(c, c, 98f, fill)
                    segments(90f, 13f, 14, 0.004f) { _, r -> if (r || g.hot) red else ring }
                    digits(112f, base * 0.92f); unit(134f)
                    // A name wider than the disc stands clear of the stripes too.
                    val nw = width(g.label, maxOf(17f, g.nameLeast), ui500).coerceAtMost(g.nameRoom)
                    fill.shader = null; fill.color = bg; if (nw > 90f) canvas.drawRoundRect(c - nw / 2f - 6f, 171f, c + nw / 2f + 6f, 196f, 6f, 6f, fill)
                    label(189f, 17f, muted)
                }
            }
            DashLayout.TELEMETRY -> {
                band(86f, 0f, 1f, track, 14f)
                if (fw < 1f) band(97f, fw, 1f, red, 3f)
                band(86f, 0f, f, if (g.hot) red else onPanel(g.channel), 14f)
                if (big) numbered(79f, 93f, bg, 2f) else ticks(79f, 93f, 4, bg, 2f)
                if (big) marks(66f, 11f, muted)
                digits(if (big) 116f else 114f, base * 1.22f); unit(136f); label(if (big) 182f else 189f, if (big) 14f else 17f, muted)
            }
            DashLayout.COCKPIT -> {
                val w = if (big) 8f else 10f
                band(84f, 0f, 1f, track, w, Paint.Cap.ROUND)
                if (fw < 1f) band(95f, fw, 1f, ColorUtils.setAlphaComponent(red, 153), 3f, Paint.Cap.ROUND)
                if (big) band(95f, 0f, minOf(fw, 1f) - 0.015f, track, 3f, Paint.Cap.ROUND)
                if (f > 0.002f) {
                    val shade = if (g.hot) null else LinearGradient(12f, 0f, 188f, 0f, s1, s2, Shader.TileMode.CLAMP)
                    val col = if (g.hot) red else Color.BLACK
                    // The glow: two wide, faint copies under the arc.
                    for ((extra, alpha) in COCKPIT_GLOW) {
                        band(84f, 0f, f, ColorUtils.setAlphaComponent(if (g.hot) red else s2, alpha), w + extra, Paint.Cap.ROUND)
                    }
                    band(84f, 0f, f, col, w, Paint.Cap.ROUND, shade)
                }
                if (big) marks(68f, 11f, muted)
                digits(if (big) 114f else 112f, base); unit(if (big) 134f else 135f); label(if (big) 178f else 189f, if (big) 14f else 17f, if (big) fg else muted)
            }
            DashLayout.CYBERPUNK -> {
                for ((a, b) in CYBER_FRAME) band(97f, a, b, ColorUtils.setAlphaComponent(s2, 140), 1.2f)
                segments(86f, if (big) 14f else 13f, if (big) g.steps else 24, 0.006f) { t, r -> if (r || g.hot) red else ColorUtils.blendARGB(s2, s1, t) }
                if (big) marks(68f, 10f, muted)
                digits(112f, base * 0.84f); unit(133f, s2); label(if (big) 184f else 189f, if (big) 13f else 14.5f, s1)
            }
            DashLayout.RETRO -> {
                val n = if (big) g.steps else 24
                val w = if (big) 8.5f else 10f
                for (i in 0 until n) {
                    val t = (i + 0.5f) / n
                    val colour = if (t >= fw) red else if (fw < 1f && t >= fw * 0.8f) s2 else s1
                    val r1 = 88f + 9f * t
                    if (f > 0.003f && t <= f) {
                        if (lit) ray(canvas, c, c, 80f, r1, at(t), ColorUtils.setAlphaComponent(colour, 50), w * 1.5f, Paint.Cap.BUTT)
                        ray(canvas, c, c, 80f, r1, at(t), colour, w, Paint.Cap.BUTT)
                    } else ray(canvas, c, c, 80f, r1, at(t), track, w, Paint.Cap.BUTT)
                }
                if (big) marks(68f, 10f, muted)
                if (g.none) text(canvas, "N/A", c, 113f, 34f, muted, ui600, Paint.Align.CENTER)
                else {
                    val raw = g.text?.replace(",", "")
                    val cells = maxOf(g.cells, raw?.count { it != '.' } ?: 0)
                    val size = (if (big) (if (cells > 3) 32f else 46f) else if (cells > 3) 32f else 38f) * 0.8f
                    lcdNumber(canvas, raw, cells, g.decimals, c, 113f, lcdFit(cells, g.decimals, size, 112f), if (g.hot) red else if (g.rev) s2 else s1)
                }
                unit(135f); label(if (big) 184f else 189f, if (big) 12f else 14f, muted)
            }
            DashLayout.RALLY -> {
                val boardRed = if (alarm) Color.WHITE else ON_BOARD_RED
                // The rev counter's black board, with its orange corners on the big dials.
                val paper = roundelInk
                val quiet = ColorUtils.blendARGB(paper, roundel, 0.2f)
                path.reset(); path.addRoundRect(2f, 2f, 198f, 198f, 10f, 10f, Path.Direction.CW)
                canvas.save(); canvas.clipPath(path)
                canvas.drawColor(roundel)
                if (big) {
                    fill.color = s1
                    for (i in 0..2) for (side in intArrayOf(-1, 1)) {
                        val x0 = if (side > 0) 176f + i * 15f else 24f - i * 15f
                        path.reset(); path.moveTo(x0, 200f); path.lineTo(x0 + side * 24f, 160f); path.lineTo(x0 + side * 32f, 160f); path.lineTo(x0 + side * 8f, 200f); path.close()
                        canvas.drawPath(path, fill)
                    }
                }
                canvas.restore()
                band(83f, 0f, 1f, ColorUtils.blendARGB(roundel, paper, 0.14f), 15f)
                if (fw < 1f) band(83f, fw, 1f, ColorUtils.blendARGB(roundel, red, 0.4f), 15f)
                band(83f, 0f, f, if (g.hot) boardRed else s1, 15f)
                if (big) marks(66f, 10.5f, quiet, boardRed)
                digits(113f, base * (if (big && len == 3) 0.7f else 0.84f), paper, boardRed)
                unit(134f, quiet); label(if (big) 182f else 186f, if (big) 13f else 14f, paper)
            }
            else -> { // Hairline
                ticks(88f, 95f, if (big) g.steps else 20, muted, 0.9f)
                if (big) numbered(83f, 95f, fg, 1.7f) else ticks(83f, 95f, 5, fg, 1.7f)
                if (big) marks(72f, 11f, muted)
                if (!g.none && g.text != null) ray(canvas, c, c, if (big) 72f else 74f, 98f, at(f), if (g.hot) red else s1, 3f)
                digits(if (big) 114f else 112f, base * 1.08f); unit(136f); label(if (big) 182f else 189f, if (big) 14f else 17f, muted)
            }
        }
        val rally = layout == DashLayout.RALLY
        g.limit?.let { limitMark(canvas, c, c, if (rally) 73f else 76f, if (rally) 96f else 99f, at(it), if (rally) roundel else bg, if (rally && !alarm) ON_BOARD_RED else red) }
        foot(canvas, g, 159f, if (rally) roundelInk else fg, if (rally) s1 else accentText)
    }

    private fun opaqueTrack() = ColorUtils.blendARGB(bg, opaque(track), Color.alpha(track) / 255f)

    // ---------- Atomic gauges ----------

    /** The starburst and the atom behind a needle, [k] times their usual size. */
    private fun atom(canvas: Canvas, cx: Float, cy: Float, k: Float) {
        for (i in 0 until 16) ray(canvas, cx, cy, 22f * k, (if (i % 2 == 0) 68f else 44f) * k, i * 22.5f, ColorUtils.setAlphaComponent(s1, 90), 1.5f * k)
        stroke.color = ColorUtils.setAlphaComponent(s1, 140); stroke.strokeWidth = 1.4f * k
        rect.set(cx - 40f * k, cy - 13f * k, cx + 40f * k, cy + 13f * k)
        for (rot in intArrayOf(0, 60, 120)) { canvas.save(); canvas.rotate(rot.toFloat(), cx, cy); canvas.drawOval(rect, stroke); canvas.restore() }
    }

    /** Glowing number tubes with [s] in them, centred on [cx]. */
    fun tubes(canvas: Canvas, cx: Float, y: Float, h: Float, s: String, glass: Boolean = false) {
        val w = h * 30f / 42f; val gap = h * 0.095f
        var x = cx - (s.length * w + (s.length - 1) * gap) / 2f
        for (ch in s) {
            val r = w / 2f; val b = h * 0.14f
            path.reset(); path.addRoundRect(RectF(x, y, x + w, y + h), floatArrayOf(r, r, r, r, b, b, b, b), Path.Direction.CW)
            fill.shader = RadialGradient(x + r, y + h * 0.3f, h * 0.8f, TUBE, TUBE_EDGE, Shader.TileMode.CLAMP)
            canvas.drawPath(path, fill); fill.shader = null
            stroke.color = TUBE_RIM; stroke.strokeWidth = maxOf(1f, h / 60f); canvas.drawPath(path, stroke)
            if (glass) {
                text(canvas, "8", x + r, y + h * 0.75f, h * 0.714f, ColorUtils.setAlphaComponent(s2, 18), mono, Paint.Align.CENTER)
                stroke.color = ColorUtils.setAlphaComponent(Color.WHITE, 60); stroke.strokeWidth = h * 0.022f; stroke.strokeCap = Paint.Cap.ROUND
                path.reset(); path.moveTo(x + w * 0.2f, y + h * 0.42f); path.lineTo(x + w * 0.2f, y + h * 0.34f)
                path.quadTo(x + w * 0.2f, y + h * 0.18f, x + w * 0.42f, y + h * 0.13f)
                canvas.drawPath(path, stroke)
            }
            glowText(canvas, ch.toString(), x + r, y + h * 0.75f, h * 0.714f, NIXIE, mono, Paint.Align.CENTER, glow = s2)
            x += w + gap
        }
    }

    /** The orange needle and its hub, [k] times the big dial's size. */
    private fun needle(canvas: Canvas, cx: Float, cy: Float, r: Float, deg: Float, k: Float) {
        canvas.save(); canvas.rotate(deg, cx, cy)
        path.reset(); path.moveTo(cx - 4f * k, cy + 16f * k); path.lineTo(cx - 1.5f * k, cy - r + 12f * k); path.lineTo(cx + 1.5f * k, cy - r + 12f * k); path.lineTo(cx + 4f * k, cy + 16f * k); path.close()
        if (lit) {
            stroke.strokeJoin = Paint.Join.ROUND
            stroke.color = ColorUtils.setAlphaComponent(s2, 40); stroke.strokeWidth = 7f * k; canvas.drawPath(path, stroke)
            stroke.color = ColorUtils.setAlphaComponent(s2, 80); stroke.strokeWidth = 3.5f * k; canvas.drawPath(path, stroke)
            stroke.strokeJoin = Paint.Join.MITER
        }
        fill.shader = null; fill.color = s2; canvas.drawPath(path, fill)
        canvas.restore()
        fill.color = ink; canvas.drawCircle(cx, cy, 11f * k, fill)
        fill.color = s2; canvas.drawCircle(cx, cy, 4f * k, fill)
    }

    private fun atomicDial(canvas: Canvas, g: Gauge) {
        val cx = 100f; val cy = 98f; val r = 85f; val k = 0.68f
        fill.shader = RadialGradient(cx, 100f, 97f, screen, screenEdge, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, 100f, 97f, fill); fill.shader = null
        stroke.color = bezel; stroke.strokeWidth = 3f; canvas.drawCircle(cx, 100f, 97f, stroke)
        stroke.color = bezelLight; stroke.strokeWidth = 2f; canvas.drawCircle(cx, 100f, 93.5f, stroke)
        atom(canvas, cx, cy, 0.62f)
        val (step, every) = if (g.rev) 0.25f to 4 else 5f to if (g.top > 200f) 8 else 4
        val n = (g.top / step).roundToInt()
        val labelEvery = if (g.rev && g.top > 10f) every * 2 else every
        for (i in 0..n) {
            val d = -120f + 240f * i / n
            val major = i % every == 0; val middle = i % (every / 2) == 0
            val colour = if (g.warn != null && i / n.toFloat() >= g.warn - 0.001f) redText else ink
            ray(canvas, cx, cy, r, r - (if (major) 16f else if (middle) 10f else 5f) * k, d, colour, (if (major) 3f else 1.5f) * k)
            if (i % labelEvery == 0) {
                val size = if (g.rev) 13f else 11.5f
                text(canvas, (i * step).roundToInt().toString(), polX(cx, r - 30f * k, d), polY(cy, r - 30f * k, d) + size * 0.36f, size, colour, round, Paint.Align.CENTER)
            }
        }
        text(canvas, if (g.rev) "RPM ×1000" else g.unit.uppercase(Locale.US), cx, 176f, 11f, s1, round, Paint.Align.CENTER, if (g.rev) 0.06f else 0.18f)
        needle(canvas, cx, cy, r, -120f + 240f * g.frac.coerceIn(0f, 1f), k)
        val digits = if (g.rev) 4 else 3
        tubes(canvas, cx, 126f, 32f, g.text?.replace(",", "")?.padStart(digits, '0') ?: "-".repeat(digits))
    }

    private fun atomicGauge(canvas: Canvas, g: Gauge) {
        val cx = 100f; val cy = 88f
        fill.shader = null; fill.color = bezelLight; canvas.drawCircle(cx, cy, 86f, fill)
        stroke.color = bezel; stroke.strokeWidth = 3f; canvas.drawCircle(cx, cy, 86f, stroke)
        fill.color = face; canvas.drawCircle(cx, cy, 80f, fill)
        val fw = g.warn ?: 2f
        if (fw < 1f) arc(canvas, cx, cy, 71f, -130f + 260f * fw, 130f, ColorUtils.setAlphaComponent(red, 190), 6f)
        for (i in 0..20) ray(canvas, cx, cy, 74f, if (i % 5 == 0) 61f else 67f, -130f + 13f * i, faceInk, if (i % 5 == 0) 2.6f else 1.3f)
        val s = if (g.none) "N/A" else g.text ?: "--"
        text(canvas, s, cx, if (g.foot != null) 137f else 143f, if (s.length > 4) 30f else 34f, if (g.hot && !alarm) FACE_RED else faceInk, mono, Paint.Align.CENTER)
        // The limit takes the unit's place while the readings are chosen.
        if (g.foot != null) foot(canvas, g, 162f, faceInk, faceInk, room = 78f, size = 14f)
        else if (!g.none) text(canvas, g.unit, cx, 158f, 14f, ColorUtils.blendARGB(faceInk, face, 0.3f), mono, Paint.Align.CENTER)
        // The lowest and highest either side of the hub, where the needle only passes near the ends of its scale.
        if (g.low != null && g.high != null) {
            val size = minOf(fitSize(g.low, 15f, ui600, 44f), fitSize(g.high, 15f, ui600, 44f)).coerceAtLeast(minOf(g.nameLeast, 15f))
            text(canvas, g.low, cx - 34f, 102f, size, faceInk, ui600, Paint.Align.CENTER)
            text(canvas, g.high, cx + 34f, 102f, size, faceInk, ui600, Paint.Align.CENTER)
        }
        // Not reported: no needle, so it never seems to point at a value.
        if (!g.none && g.text != null) {
            canvas.save(); canvas.rotate(-130f + 260f * g.frac.coerceIn(0f, 1f), cx, cy)
            path.reset(); path.moveTo(97.2f, 100f); path.lineTo(99f, 24f); path.lineTo(101f, 24f); path.lineTo(102.8f, 100f); path.close()
            fill.color = red; canvas.drawPath(path, fill)
            canvas.restore()
        }
        fill.color = faceInk; canvas.drawCircle(cx, cy, 8f, fill)
        fill.color = face; canvas.drawCircle(cx, cy, 3f, fill)
        g.limit?.let { limitMark(canvas, cx, cy, 66f, 86f, -130f + 260f * it, face) }
        name(canvas, g, 194f, 15.5f, muted, round, 0.08f)
    }

    /** A small gauge's name under it: without the spacing, then smaller, then shortened to fit, but never too small to read. */
    private fun name(canvas: Canvas, g: Gauge, y: Float, size: Float, colour: Int, face: Typeface, spacing: Float) {
        fun cased(t: String) = if (caps) t.uppercase(Locale.getDefault()) else t
        val s = cased(g.label).let { long -> g.tight?.takeIf { width(long, g.nameLeast, face) > g.nameRoom }?.let { cased(it) } ?: long }
        val space = if (width(s, g.nameLeast, face, spacing) > g.nameRoom) 0f else spacing
        val fit = maxOf(g.nameLeast, fitSize(s, size, face, g.nameRoom, space))
        val words = fitted(s, fit, face, space, g.nameRoom)
        // White lettering wider than the red disc stands on red of its own.
        if (alarm && !atomic) width(words, fit, face, space).takeIf { it > 80f }?.let { w -> panelRect(canvas, 100f - w / 2f - 6f, y - fit, 100f + w / 2f + 6f, y + fit * 0.35f, 6f, DEEP) }
        text(canvas, words, 100f, y, fit, colour, face, Paint.Align.CENTER, space)
    }

    /**
     * One of Race telemetry's bright channel colours, darkened on the light look until it shows on the
     * page and its panels, as on the normal Dashboard (MainActivity.onPanels).
     */
    fun onPanel(colour: Int): Int = if (alarm) Color.WHITE else if (!light) colour else onPanels.getOrPut(colour) {
        com.obdreader.app.obd.Contrast.darkenTo(colour, intArrayOf(context.themeColor(R.attr.obdBg), panel, context.themeColor(R.attr.obdSurfaceHigh)))
    }
    private val onPanels = mutableMapOf<Int, Int>()

    /**
     * A cream panel meter's face in the given box: the scale, its ends ([ends]) and the needle at
     * [f], or no needle when it's null.
     */
    fun meter(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, ends: Pair<String, String>, f: Float?, warn: Float?, letter: Float = 10f, limit: Float? = null) {
        // The meter itself stays cream while its tile flashes, so its needle can still be read.
        val face = context.themeColor(R.attr.obdFace); val faceInk = context.themeColor(R.attr.obdFaceInk); val red = context.themeColor(R.attr.obdDanger)
        fill.color = Color.BLACK
        fill.shader = LinearGradient(0f, t, 0f, b, face, ColorUtils.blendARGB(face, FACE_SHADE, 0.35f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(l, t, r, b, 8f, 8f, fill)
        fill.shader = null
        val k = minOf((r - l) / 100f, (b - t) / 58f)
        canvas.save()
        canvas.translate((l + r) / 2f - 50f * k, (t + b) / 2f - 29f * k); canvas.scale(k, k)
        if (warn != null && warn < 1f) arc(canvas, 50f, 52f, 42.5f, -50f + 100f * warn, 50f, ColorUtils.setAlphaComponent(red, 190), 3f)
        for (i in 0..10) ray(canvas, 50f, 52f, 40f, if (i % 5 == 0) 32f else 36f, -50f + i * 10f, faceInk, if (i % 5 == 0) 1.8f else 1f)
        if (limit != null) limitMark(canvas, 50f, 52f, 33f, 48f, -50f + 100f * limit, face, red)
        text(canvas, ends.first, 6f, 54f, letter, faceInk, round)
        text(canvas, ends.second, 94f, 54f, letter, faceInk, round, Paint.Align.RIGHT)
        if (f != null) ray(canvas, 50f, 52f, 0f, 38f, -50f + 100f * f, red, 2f)
        fill.color = faceInk; canvas.drawCircle(50f, 52f, 4f, fill)
        canvas.restore()
    }

    /** The glass rev tube, filled to [f], the redline hatched from [fw]. */
    private fun revTube(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, f: Float, fw: Float) {
        val r = h / 2f
        fill.shader = null; fill.color = faint; canvas.drawRoundRect(x, y, x + w, y + h, r, r, fill)
        canvas.save()
        path.reset(); path.addRoundRect(x, y, x + w, y + h, r, r, Path.Direction.CW); canvas.clipPath(path)
        canvas.save(); canvas.clipRect(x + w * fw, y, x + w, y + h)
        stroke.color = ColorUtils.setAlphaComponent(red, 95); stroke.strokeWidth = 4f; stroke.strokeCap = Paint.Cap.BUTT
        var q = x + w * fw - h
        while (q < x + w + h) { canvas.drawLine(q, y + h, q + h, y, stroke); q += 8f }
        canvas.restore()
        if (f > 0.004f) {
            fill.color = ColorUtils.setAlphaComponent(s1, 46); canvas.drawRoundRect(x + 1f, y + 1f, x + 3f + (w - 2f) * f, y + h - 1f, r, r, fill)
            fill.color = Color.BLACK
            fill.shader = LinearGradient(x, 0f, x + w, 0f, intArrayOf(s1, LIME, s2, red), floatArrayOf(0f, 0.55f, 0.85f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(x + 3f, y + 3f, x + 3f + maxOf(h - 6f, (w - 6f) * f), y + h - 3f, r - 3f, r - 3f, fill)
            fill.shader = null
        }
        fill.color = ColorUtils.setAlphaComponent(Color.WHITE, 46); canvas.drawRoundRect(x + 10f, y + 3f, x + w - 10f, y + 3f + h * 0.19f, 3f, 3f, fill)
        canvas.restore()
        stroke.color = bezel; stroke.strokeWidth = 2f; canvas.drawRoundRect(x, y, x + w, y + h, r, r, stroke)
    }

    // ---------- Field units ----------

    private val redOff by lazy { ColorUtils.blendARGB(faint, red, 0.25f) }

    /** A block with a soft light round it when it's lit. */
    private fun block(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, colour: Int, on: Boolean, spread: Float = 2f) {
        fill.shader = null
        if (on && lit) { fill.color = ColorUtils.setAlphaComponent(colour, 60); canvas.drawRect(l - spread, t - spread, r + spread, b + spread, fill) }
        fill.color = colour; canvas.drawRect(l, t, r, b, fill)
    }

    /** The ring of segments, lit to [f] and red from [fw]. */
    private fun segmentRing(canvas: Canvas, cx: Float, cy: Float, r0: Float, r1: Float, w: Float, n: Int, f: Float, fw: Float) {
        for (i in 0 until n) {
            val at = (i + 0.5f) / n
            val hot = at >= fw
            val on = f > 0.003f && at <= f + 0.5f / n
            canvas.save(); canvas.rotate(-135f + at * 270f, cx, cy)
            block(canvas, cx - w / 2f, cy - r1, cx + w / 2f, cy - r0, if (on) (if (hot) red else ink) else if (hot) redOff else faint, on)
            canvas.restore()
        }
    }

    private fun fieldGauge(canvas: Canvas, g: Gauge) {
        val s = if (g.none) "N/A" else g.text?.replace(",", "") ?: "--"
        val c = if (g.none) dim else if (g.hot) red else ink
        val fw = g.warn ?: 2f
        if (g.big) {
            segmentRing(canvas, 100f, 100f, 79f, 96f, 7f, 28, g.frac, fw)
            innerRing(canvas, 100f, 100f, 73f)
            text(canvas, g.unit.uppercase(Locale.US), 100f, 60f, 12f, dim, mono, Paint.Align.CENTER, 0.18f)
            glowText(canvas, s, 100f, 121f, fitSize(s, if (g.rev) 56f else 66f, mono, 128f), c, mono, Paint.Align.CENTER)
            text(canvas, "0", 50f, 166f, 12f, dim, mono, Paint.Align.CENTER)
            text(canvas, g.top.roundToInt().toString(), 150f, 166f, 12f, dim, mono, Paint.Align.CENTER)
            text(canvas, if (g.rev) "ENGINE" else "SPEED", 100f, 188f, 13f, ink, mono, Paint.Align.CENTER, 0.14f)
        } else {
            segmentRing(canvas, 100f, 92f, 74f, 90f, 9f, 20, g.frac, fw)
            glowText(canvas, s, 100f, 107f, fitSize(s, if (s.length > 4) 42f else 50f, mono, 124f), c, mono, Paint.Align.CENTER)
            // On the amber screen red alone is close to the normal ink, so a hot reading says so too.
            if (!g.none) text(canvas, if (g.hot) "${g.unit} HIGH" else g.unit, 100f, 131f, 18f, if (g.hot) red else dim, mono, Paint.Align.CENTER)
            g.limit?.let { limitMark(canvas, 100f, 92f, 71f, 93f, -135f + 270f * it, screen) }
            foot(canvas, g, 159f, ink, ink, mono, size = 18f)
            name(canvas, g, 188f, 18f, ink, mono, 0.04f)
        }
    }

    private fun innerRing(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        stroke.color = ColorUtils.setAlphaComponent(dim, 128); stroke.strokeWidth = 1f; stroke.pathEffect = dots
        canvas.drawCircle(cx, cy, r, stroke); stroke.pathEffect = null
    }

    /**
     * Mk II's needle dial, on a radius of [r]: [n] steps with a number every [every] of them, segments
     * inside the scale lit to [seg] (when given), and the needle at [f] (none when it's null).
     */
    private fun needleDial(canvas: Canvas, cx: Float, cy: Float, r: Float, f: Float?, n: Int, every: Int, number: ((Int) -> String)?, size: Float, seg: Float?, fw: Float, redTicks: Boolean, hot: Boolean) {
        val k = r / 94f
        arc(canvas, cx, cy, r, -120f, 120f, dim, 1.5f)
        for (i in 0..n) {
            val d = -120f + 240f * i / n
            val major = i % every == 0
            val colour = if (redTicks && i / n.toFloat() >= fw - 0.001f) red else ink
            ray(canvas, cx, cy, r - 3f * k, r - (if (major) 12f else 6.5f) * k, d, colour, if (major) 2.2f else 1.2f)
            if (major && number != null) glowText(canvas, number(i), polX(cx, r - 23f * k, d), polY(cy, r - 23f * k, d) + size * 0.34f, size, colour, mono, Paint.Align.CENTER)
        }
        if (seg != null) for (i in 0 until 24) {
            val at = (i + 0.5f) / 24
            val red2 = at >= fw
            val on = seg > 0.003f && at <= seg + 0.5f / 24
            canvas.save(); canvas.rotate(-120f + at * 240f, cx, cy)
            block(canvas, cx - 2.6f * k, cy - r + 34f * k, cx + 2.6f * k, cy - r + 43f * k, if (on) (if (red2) red else ink) else if (red2) redOff else faint, on, 1.5f)
            canvas.restore()
        }
        val c = if (hot) red else ink
        if (f != null) {
            val d = -120f + 240f * f.coerceIn(0f, 1f)
            if (lit) { ray(canvas, cx, cy, -8f * k, r - 6f * k, d, ColorUtils.setAlphaComponent(c, 60), 7f) }
            ray(canvas, cx, cy, -8f * k, r - 6f * k, d, c, 3f)
        }
        fill.shader = null; fill.color = screenEdge; canvas.drawCircle(cx, cy, 5f, fill)
        stroke.color = ink; stroke.strokeWidth = 2f; canvas.drawCircle(cx, cy, 5f, stroke)
    }

    private fun needleGauge(canvas: Canvas, g: Gauge) {
        val s = if (g.none) "N/A" else g.text?.replace(",", "") ?: "--"
        val c = if (g.none) dim else if (g.hot) red else ink
        val fw = g.warn ?: 2f
        val f = g.frac.takeIf { !g.none && g.text != null }
        if (g.big) {
            val step = if (g.rev) 0.25f else if (g.top > 200f) 10f else 5f
            val every = if (g.rev && g.top > 10f) 8 else 4
            needleDial(canvas, 100f, 97f, 94f, f, (g.top / step).roundToInt(), every, { (it * step).roundToInt().toString() }, if (g.rev) 13f else 11.5f, g.frac, fw, true, g.hot)
            glowText(canvas, s, 100f, 155f, 43f, c, mono, Paint.Align.CENTER)
            text(canvas, if (g.rev) "RPM" else g.unit.uppercase(Locale.US), 100f, 172f, 11.5f, dim, mono, Paint.Align.CENTER, 0.14f)
            text(canvas, if (g.rev) "ENGINE" else "SPEED", 100f, 191f, 13f, ink, mono, Paint.Align.CENTER, 0.14f)
        } else {
            needleDial(canvas, 100f, 92f, 88f, f, 20, 5, null, 0f, null, fw, true, g.hot)
            glowText(canvas, s, 100f, 137f, fitSize(s, if (s.length > 4) 34f else 38f, mono, 120f), c, mono, Paint.Align.CENTER)
            if (!g.none) text(canvas, g.unit, 100f, 153f, 15f, if (g.hot) red else dim, mono, Paint.Align.CENTER)
            g.limit?.let { limitMark(canvas, 100f, 92f, 70f, 91f, -120f + 240f * it, screen) }
            foot(canvas, g, 171f, ink, ink, mono, size = 18f)
            name(canvas, g, 191f, 18f, ink, mono, 0.04f)
        }
    }

    /**
     * The Field units' main display, straight on the glass, in a 200 by 200 square: the speed in a
     * ring of rev segments, or Mk II's needle dial with the revs as segments inside it.
     */
    fun fieldDisplay(canvas: Canvas, x: Float, y: Float, size: Float, speed: Float?, rpm: Float?, rpmMax: Float, warnAt: Float, unit: String, top: Float?) {
        canvas.save(); canvas.translate(x, y); canvas.scale(size / 200f, size / 200f)
        val f = ((rpm ?: 0f) / rpmMax).coerceIn(0f, 1f); val fw = warnAt / rpmMax
        val hot = rpm != null && rpm >= warnAt
        val speedText = speed?.roundToInt()?.toString() ?: "--"
        val rpmText = rpm?.let { ((it / 10f).roundToInt() * 10).toString() } ?: "----"
        val u = unit.uppercase(Locale.US)
        val c = if (hot) red else ink
        if (layout == DashLayout.FIELD) {
            segmentRing(canvas, 100f, 100f, 79f, 96f, 7f, 28, f, fw)
            innerRing(canvas, 100f, 100f, 73f)
            text(canvas, u, 100f, 60f, 12f, dim, mono, Paint.Align.CENTER, 0.18f)
            glowText(canvas, speedText, 100f, 122f, 70f, ink, mono, Paint.Align.CENTER)
            val rpmW = width(rpmText, 15f, mono); val x0 = 100f - (rpmW + 4f + width("RPM", 12f, mono)) / 2f
            glowText(canvas, rpmText, x0, 144f, 15f, c, mono, Paint.Align.LEFT)
            text(canvas, "RPM", x0 + rpmW + 4f, 144f, 12f, dim, mono)
            text(canvas, "0", 50f, 166f, 12f, dim, mono, Paint.Align.CENTER)
            text(canvas, (rpmMax / 1000f).roundToInt().toString(), 150f, 166f, 12f, dim, mono, Paint.Align.CENTER)
            top?.let {
                stroke.color = dim; stroke.strokeWidth = 1f; canvas.drawRect(52f, 174f, 148f, 195f, stroke)
                glowText(canvas, "TOP ${it.roundToInt()} $u", 100f, 189f, 12.5f, ink, mono, Paint.Align.CENTER)
            }
        } else {
            val max = if (unit.equals("mph", ignoreCase = true)) 160f else 240f
            val step = if (max > 200f) 10 else 5
            needleDial(canvas, 100f, 97f, 94f, speed?.let { it / max } ?: 0f, (max / step).roundToInt(), 4, { (it * step).toString() }, 11.5f, f, fw, false, false)
            glowText(canvas, speedText, 100f, 155f, 43f, ink, mono, Paint.Align.CENTER)
            text(canvas, "$u · $rpmText RPM", 100f, 172f, 11.5f, if (hot) red else dim, mono, Paint.Align.CENTER, 0.08f)
            top?.let { text(canvas, "TOP ${it.roundToInt()}", 100f, 188f, 11f, dim, mono, Paint.Align.CENTER, 0.08f) }
        }
        canvas.restore()
    }

    /**
     * The Field units' casing round the edge of a [w] by [h] screen, its glass [side] in from the
     * left and right edges and [edge] from the top and bottom.
     */
    fun casing(canvas: Canvas, w: Float, h: Float, left: Float, right: Float, edge: Float) {
        fill.color = Color.BLACK
        fill.shader = LinearGradient(0f, 0f, w * 0.35f, h, intArrayOf(bezelLight, bezel, ColorUtils.blendARGB(bezel, Color.BLACK, 0.22f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill); fill.shader = null
        // Ribbed grips down both sides, and a screw in each corner.
        val gripW = 12f
        val dark = ColorUtils.blendARGB(bezel, Color.BLACK, 0.45f); val pale = ColorUtils.blendARGB(bezelLight, Color.WHITE, 0.06f)
        for (mid in floatArrayOf(left / 2f - 2f, w - right / 2f + 2f)) {
            var y = 40f
            while (y < h - 40f) {
                fill.color = dark; canvas.drawRect(mid - gripW / 2f, y, mid + gripW / 2f, y + 3f, fill)
                fill.color = pale; canvas.drawRect(mid - gripW / 2f, y + 3f, mid + gripW / 2f, y + 6f, fill)
                y += 6f
            }
            for (sy in floatArrayOf(20f, h - 20f)) {
                fill.shader = RadialGradient(mid - 2f, sy - 2f, 8.5f, ColorUtils.blendARGB(face, Color.WHITE, 0.35f), ColorUtils.blendARGB(face, Color.BLACK, 0.45f), Shader.TileMode.CLAMP)
                fill.color = Color.BLACK; canvas.drawCircle(mid, sy, 7f, fill); fill.shader = null
                ray(canvas, mid, sy, -4.5f, 4.5f, 125f, ColorUtils.blendARGB(face, Color.BLACK, 0.7f), 1.8f)
            }
        }
        rect.set(left - 1f, edge - 1f, w - right + 1f, h - edge + 1f)
        fill.color = GLASS_RIM; canvas.drawRoundRect(rect, 19f, 19f, fill)
        stroke.color = GLASS_EDGE; stroke.strokeWidth = 2f; canvas.drawRoundRect(rect, 19f, 19f, stroke)
        rect.inset(3f, 3f)
        fill.color = Color.BLACK; fill.shader = RadialGradient(w / 2f, h * 0.45f, maxOf(w, h) * 0.62f, screen, screenEdge, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, 16f, 16f, fill); fill.shader = null
    }

    /** Scan lines and a soft reflection over everything on the glass. */
    fun glass(canvas: Canvas, w: Float, h: Float, left: Float, right: Float, edge: Float) {
        canvas.save()
        path.reset(); path.addRoundRect(left, edge, w - right, h - edge, 18f, 18f, Path.Direction.CW); canvas.clipPath(path)
        fill.shader = null; fill.color = ColorUtils.setAlphaComponent(Color.BLACK, 50)
        var y = edge
        while (y < h - edge) { canvas.drawRect(left, y, w - right, y + 1f, fill); y += 3f }
        fill.color = Color.BLACK
        fill.shader = RadialGradient(w * 0.2f, h * 0.05f, w * 0.45f, ColorUtils.setAlphaComponent(Color.WHITE, 18), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(left, edge, w - right, h - edge, fill); fill.shader = null
        canvas.restore()
    }

    // ---------- The rev bar ----------

    /** The rev bar across the top of One big speed, [w] by [h], with its scale in thousands under it. */
    fun revBar(canvas: Canvas, w: Float, h: Float, rpm: Float?, max: Float, warnAt: Float) {
        val f = ((rpm ?: 0f) / max).coerceIn(0f, 1f)
        val fw = warnAt / max
        val hot = rpm != null && rpm >= warnAt
        val scaleSize = if (atomic || fieldUnit) 14f else 13f
        val scaleFace = if (atomic) round else if (fieldUnit) mono else ui600
        val scaleInk = if (fieldUnit) dim else muted
        val step = if (max > 10000f) 2 else 1
        for (k in 0..(max / 1000f).toInt() step step) {
            val at = k * 1000f / max
            val align = if (k == 0) Paint.Align.LEFT else if (at >= 0.99f) Paint.Align.RIGHT else Paint.Align.CENTER
            text(canvas, k.toString(), w * at, h - 4f, scaleSize, if (at > fw) hotInk else scaleInk, scaleFace, align)
        }
        val base = h - 20f
        val dimRed = ColorUtils.blendARGB(opaqueTrack(), red, 0.28f)
        when (layout) {
            DashLayout.ATOMIC -> revTube(canvas, 1f, 4f, w - 2f, h - 26f, f, fw)
            DashLayout.FIELD, DashLayout.FIELD2 -> {
                val two = layout == DashLayout.FIELD2
                val n = (w / 16f).roundToInt(); val gap = 4f; val bw = (w - gap * (n - 1)) / n
                val y = if (two) 16f else 2f
                for (i in 0 until n) {
                    val at = (i + 0.5f) / n; val r = at >= fw; val on = f > 0.003f && at <= f
                    block(canvas, i * (bw + gap), y, i * (bw + gap) + bw, h - 22f, if (on) (if (r) red else ink) else if (r) redOff else faint, on, 1.5f)
                }
                if (two) for (i in 0..(max / 100f).toInt()) {
                    val x = (w * i * 100f / max).coerceIn(1f, w - 1f)
                    stroke.color = if (i * 100f / max >= fw) red else dim; stroke.strokeWidth = if (i % 10 == 0) 2f else 1f; stroke.strokeCap = Paint.Cap.BUTT
                    canvas.drawLine(x, 12f - (if (i % 10 == 0) 11f else if (i % 5 == 0) 7f else 4f), x, 12f, stroke)
                }
            }
            DashLayout.COCKPIT -> {
                val bh = 16f; val y = base - bh - 4f
                panelRect(canvas, 0f, y, w, y + bh, 8f, track)
                panelRect(canvas, w * fw, y - 7f, w, y - 4f, 1.5f, ColorUtils.setAlphaComponent(red, 180))
                if (f > 0.003f) {
                    val x = maxOf(bh, w * f)
                    for ((extra, alpha) in COCKPIT_GLOW) panelRect(canvas, -extra / 2, y - extra / 2, x + extra / 2, y + bh + extra / 2, 8f + extra / 2, ColorUtils.setAlphaComponent(if (hot) red else s2, alpha))
                    fill.color = if (hot) red else Color.BLACK
                    if (!hot) fill.shader = LinearGradient(0f, 0f, w, 0f, s1, s2, Shader.TileMode.CLAMP)
                    canvas.drawRoundRect(0f, y, x, y + bh, 8f, 8f, fill); fill.shader = null
                }
            }
            DashLayout.HAIRLINE -> {
                val n = (max / 100f).toInt()
                stroke.strokeCap = Paint.Cap.BUTT
                for (i in 0..n) {
                    val x = (w * i / n).coerceIn(0.8f, w - 0.8f)
                    stroke.color = if (i / n.toFloat() >= fw) red else if (i % 10 == 0) fg else muted
                    stroke.strokeWidth = if (i % 10 == 0) 1.8f else 1f
                    canvas.drawLine(x, base - 4f, x, base - 4f - (if (i % 10 == 0) 26f else if (i % 5 == 0) 17f else 9f), stroke)
                }
                if (rpm != null) {
                    val c = if (hot) red else s1
                    panelRect(canvas, 0f, base - 3f, w * f, base - 0.5f, 0f, c)
                    panelRect(canvas, w * f - 1.5f, base - 40f, w * f + 1.5f, base, 1.5f, c)
                }
            }
            DashLayout.RALLY -> {
                val bh = minOf(34f, base - 6f); val y = base - bh - 2f
                panelRect(canvas, 0f, y, w, y + bh, 0f, roundel)
                canvas.save(); canvas.clipRect(w * fw, y, w, y + bh)
                fill.color = ColorUtils.setAlphaComponent(s1, 190)
                var x = w * fw - 10f
                while (x < w + 20f) { path.reset(); path.moveTo(x, y + bh); path.lineTo(x + 18f, y); path.lineTo(x + 28f, y); path.lineTo(x + 10f, y + bh); path.close(); canvas.drawPath(path, fill); x += 22f }
                canvas.restore()
                if (f > 0.003f) {
                    fill.color = if (hot) red else Color.BLACK
                    if (!hot) fill.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(ColorUtils.blendARGB(s1, Color.WHITE, 0.5f), s1, s1), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                    canvas.drawRect(4f, y + 4f, maxOf(4f, w * f), y + bh - 4f, fill); fill.shader = null
                }
            }
            else -> {
                val n = (w / 19f).roundToInt(); val gap = 4f; val bw = (w - gap * (n - 1)) / n
                for (i in 0 until n) {
                    val t = (i + 0.5f) / n
                    val on = f > 0.003f && t <= f
                    val r = t >= fw
                    val climb = layout == DashLayout.RETRO || layout == DashLayout.CYBERPUNK
                    val bh = if (climb) 14f + (base - 18f) * i / (n - 1) else base - 12f
                    val lean = if (layout == DashLayout.LIVERY) bh * 0.2f else if (layout == DashLayout.CYBERPUNK) bh * 0.3f else 0f
                    val colour = when {
                        hot && layout == DashLayout.TELEMETRY -> Channels.SPEED
                        r -> red
                        layout == DashLayout.LIVERY -> ring
                        layout == DashLayout.CYBERPUNK -> ColorUtils.blendARGB(s2, s1, t)
                        layout == DashLayout.RETRO -> if (t >= fw * 0.8f) s2 else s1
                        else -> if (t < fw / 2f) Channels.THROTTLE else LAMP_AMBER
                    }
                    // Each block leans, and the row stays inside the bar at both ends.
                    val x = i * (bw + gap) + lean * (0.5f - t)
                    val y1 = base - 2f; val y0 = y1 - bh
                    path.reset(); path.moveTo(x + lean / 2f, y0); path.lineTo(x + bw + lean / 2f, y0); path.lineTo(x + bw - lean / 2f, y1); path.lineTo(x - lean / 2f, y1); path.close()
                    if (on && lit) { stroke.color = ColorUtils.setAlphaComponent(colour, 56); stroke.strokeWidth = 5f; canvas.drawPath(path, stroke) }
                    fill.shader = null; fill.color = if (on) colour else if (r) dimRed else track
                    canvas.drawPath(path, fill)
                }
            }
        }
    }

    /** The ends of a panel meter's scale: E and F for fuel, else the range, five figures and up in thousands. */
    fun ends(key: String, min: Float, max: Float, unit: String): Pair<String, String> {
        fun end(v: Float) = if (abs(v) >= 10_000f) "${(v / 1000f).roundToInt()}k" else if (max - min <= 5f || tenths(unit, min, max)) String.format(Locale.US, "%.1f", v) else v.roundToInt().toString()
        return if (key == "2F") "E" to "F" else end(min) to end(max)
    }

    companion object {
        /** The red a reading over its limit flashes: white on it is about 6 to 1, on every style. */
        val DEEP = 0xFFC4161C.toInt()
        /** White, see-through: the empty part of a scale on that red. */
        private const val VEIL = 0x4DFFFFFF
        val NIXIE = 0xFFFFC48A.toInt()
        private val LIME = 0xFFB9E86A.toInt()
        private val TUBE = 0xFF3A2A1C.toInt()
        private val TUBE_EDGE = 0xFF120B06.toInt()
        private val TUBE_RIM = 0xFF5A4630.toInt()
        private val FACE_SHADE = 0xFFB89B62.toInt()
        /** Red ink on the cream faces. */
        private val FACE_RED = 0xFFB3261A.toInt()
        private val GLASS_RIM = 0xFF0A0A06.toInt()
        private val GLASS_EDGE = 0xFF57594A.toInt()
        private val LAMP_AMBER = 0xFFFFB000.toInt()
        /** Which bank and sensor, at the end of a short name. */
        private val BANK_END = Regex(" B\\d(S\\d)?$")
        /** The room for the point in Retro digital's numbers, as a share of their size. */
        const val LCD_GAP = 0.2f
        /** Red on Rally stage's black board, day and night. */
        private val ON_BOARD_RED = 0xFFFF5A4D.toInt()
        private val COCKPIT_GLOW = listOf(10f to 26, 5f to 46)
        private val CYBER_FRAME = listOf(0.02f to 0.18f, 0.32f to 0.68f, 0.82f to 0.98f)
    }
}
