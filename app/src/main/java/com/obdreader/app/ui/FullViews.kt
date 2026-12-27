package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.obd.FullDash
import java.util.Locale
import kotlin.math.roundToInt

/** A reading as the full screen dashboard shows it, already in the units chosen (see MainActivity's Readout). */
data class FullReading(
    val key: String, val label: String, val unit: String, val decimals: Int, val min: Float, val max: Float, val warn: Float?,
    /** The name as drawn, shorter than [label] where that's too long for a tile. */
    val short: String = label,
) {
    fun text(v: Float): String = String.format(Locale.US, "%.${decimals}f", v)
        .let { if (it.startsWith("-") && it.none { c -> c in '1'..'9' }) it.drop(1) else it } // no "-0"

    /** The longest number its scale needs, so the number's size doesn't change as it moves. */
    val widest: String get() = listOf(min, max).map { text(it) }.maxByOrNull { it.length }!!
    /** Digits for Retro digital's segments. */
    val cells: Int get() = maxOf(text(max).count { it.isDigit() }, if (min < 0) text(min).count { it != '.' } else 2)
}

/** A part of the full screen dashboard, drawn in dp times [u] (more than 1 on a tablet's bigger screen). */
internal abstract class FullPart(context: Context, protected val skin: FullSkin) : View(context) {
    /** Pixels to one drawing unit. */
    var u = 1f
        set(v) { if (field != v) { field = v; invalidate() } }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        // Each reading is its own stop for TalkBack, though the whole screen is one button that brings up the controls.
        if (android.os.Build.VERSION.SDK_INT >= 28) isScreenReaderFocusable = true
    }

    /** Changed only when the words do, so TalkBack isn't told of every redraw. */
    protected fun describe(s: String) { if (contentDescription?.toString() != s) contentDescription = s }

    final override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        canvas.save()
        canvas.scale(u, u)
        val moving = draw(canvas, width / u, height / u)
        canvas.restore()
        keepAnimating(moving)
    }

    /** Draws the part, [w] by [h] units. Returns true while it's still moving. */
    protected abstract fun draw(canvas: Canvas, w: Float, h: Float): Boolean
}

/**
 * One reading on the full screen dashboard, as the style draws its own: a decal, a glass panel, a
 * panel meter, letters on a Field unit's screen. In Round gauges it's a round gauge instead.
 */
internal class FullTile(
    context: Context,
    skin: FullSkin,
    val reading: FullReading,
    private val kind: FullDash.Layout,
    private val slot: Int,
) : FullPart(context, skin) {

    private var value: Float? = null
    private var unsupported = false
    private val smooth = SmoothValue(tauMs = 120f, settle = 0.4f * Math.pow(10.0, -reading.decimals.toDouble()).toFloat())
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val rect = RectF()
    private val roundGauge = kind == FullDash.Layout.ROUND
    /** Rally stage's first reading stands on the orange block. */
    private val orange = skin.layout == DashLayout.RALLY && slot == 0 && !roundGauge
    private fun inkOn(block: Int) = listOf(skin.fg, skin.bg).maxByOrNull { ColorUtils.calculateContrast(it, block) }!!
    private val onOrange = inkOn(skin.s1)
    private val onRed = inkOn(skin.red)
    /** The Field unit's right-hand readings line up on the right, like its own corners. */
    private val atEnd = skin.layout == DashLayout.FIELD && kind == FullDash.Layout.DIAL && slot > 2
    /** Atomic gauges: the meter stands beside the name and number where the tiles are low and wide. */
    private val meterBeside = kind == FullDash.Layout.WALL || kind == FullDash.Layout.TWIN
    /** The style draws a panel round each reading. */
    private val framed = !skin.fieldUnit && skin.layout != DashLayout.HAIRLINE
    /** Mk II shows a status at the right, and the level bar beside the number, as in its readings list. */
    private val listed = skin.layout == DashLayout.FIELD2 && kind != FullDash.Layout.SPEED
    private val small = kind == FullDash.Layout.SPEED || kind == FullDash.Layout.TWIN
    private val pencil by lazy { context.getDrawable(R.drawable.ic_edit)!!.mutate().apply { setTint(skin.onAccent) } }

    /** The size of the names, the same in every tile (see [nameFit]). */
    var nameSize = 12f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** What to write instead of [labelOverride] where that doesn't fit. */
    var labelTight: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Shown instead of the usual name: a stand-in reading, or the battery's charging status. */
    var labelOverride: String? = null
        set(v) { if (field != v) { field = v; tell(); invalidate() } }

    /** Choosing the readings: a dashed outline and a pencil, solid on the one being changed. */
    var editing = false
        set(v) { if (field != v) { field = v; tell(); invalidate() } }
    var picked = false
        set(v) { if (field != v) { field = v; invalidate() } }

    init { tell() }

    private fun tell() {
        val name = labelOverride ?: reading.label
        val v = value
        describe(when {
            editing -> "Change $name"
            unsupported -> "$name not reported by this car"
            v == null -> name
            else -> "$name ${reading.text(v)} ${reading.unit}"
        })
    }

    fun setValue(v: Double?) {
        val f = v?.toFloat()
        if (f == value && !unsupported) return
        unsupported = false
        value = f
        smooth.set(f)
        if (!isShown) smooth.snap()
        tell(); invalidate()
    }

    fun setUnsupported() {
        if (unsupported) return
        unsupported = true
        tell(); invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = if (editing) android.widget.Button::class.java.name else View::class.java.name

    // ---------- Sizes ----------

    private val spacing get() = when (skin.layout) {
        DashLayout.CYBERPUNK, DashLayout.RETRO -> if (small) 0.03f else 0.12f
        DashLayout.RALLY -> if (small) 0.03f else 0.06f
        DashLayout.ATOMIC -> if (meterBeside) 0.01f else 0.07f
        DashLayout.FIELD, DashLayout.FIELD2 -> if (small || listed) 0f else 0.06f
        else -> 0f
    }

    private fun padLeft(h: Float) = when (skin.layout) {
        DashLayout.LIVERY -> skewOffset(skin.skew / 2, h) / 2 + 20f
        DashLayout.TELEMETRY, DashLayout.COCKPIT -> 16f
        DashLayout.HAIRLINE -> 2f
        DashLayout.FIELD, DashLayout.FIELD2 -> 4f
        else -> 14f
    }.let { if (small && it > 12f) it - 3f else it }

    private fun padRight(h: Float) = when (skin.layout) {
        DashLayout.LIVERY -> skewOffset(skin.skew / 2, h) + 10f
        DashLayout.HAIRLINE -> 2f
        DashLayout.FIELD, DashLayout.FIELD2 -> 4f
        else -> if (small) 10f else 14f
    }

    private fun name(override: Boolean = true): String =
        cased((if (override) labelOverride else null) ?: reading.short)

    private fun cased(s: String) = if (skin.caps) s.uppercase(Locale.getDefault()) else s

    /** Where the name goes: the room across it in a tile of [w] by [h]. */
    private fun nameRoom(w: Float, h: Float): Float = when {
        skin.atomic -> if (meterBeside) w - 12f - meterW(w) - 8f else if (w >= 170f && kind != FullDash.Layout.SPEED) w - 24f - skin.width("${reading.widest} ${reading.unit}", 22f, skin.mono) - 8f else w - 16f
        listed -> w - 8f - skin.width("HIGH", 13f, skin.mono) - 8f
        else -> w - padLeft(h) - padRight(h)
    }

    /** Smaller on a narrow phone, so the names still fit beside it. */
    private fun meterW(w: Float) = (w - 12f) * if (w < 165f) 0.3f else 0.38f

    /** The name's size in a tile of [w] by [h], small enough for the whole name if that's still readable. */
    fun nameFit(w: Float, h: Float): Float {
        val want = when {
            skin.atomic -> 12f
            skin.fieldUnit -> if (small || listed) 13f else (h * 0.15f).coerceIn(12.5f, 16f)
            skin.caps -> if (small) 11.5f else (h * 0.13f).coerceIn(11f, 13f)
            else -> (h * 0.15f).coerceIn(12f, 15f)
        }
        return maxOf(MIN_NAME, skin.fitSize(name(override = false), want, skin.names, nameRoom(w, h), spacing))
    }

    /** The name at [nameSize], or a little smaller or shortened when an unusually long one takes its place. */
    private fun drawName(canvas: Canvas, x: Float, y: Float, room: Float, colour: Int, align: Paint.Align = Paint.Align.LEFT) {
        val s = name().let { long -> labelTight?.takeIf { skin.width(long, MIN_NAME - 0.5f, skin.names) > room }?.let { cased(it) } ?: long }
        // The spacing between its letters goes before any of the letters do.
        val space = if (skin.width(s, MIN_NAME - 0.5f, skin.names, spacing) > room) 0f else spacing
        val size = maxOf(MIN_NAME - 0.5f, skin.fitSize(s, nameSize, skin.names, room, space))
        skin.text(canvas, skin.fitted(s, size, skin.names, space, room), x, y, size, colour, skin.names, align, space)
    }

    // ---------- Drawing ----------

    override fun draw(canvas: Canvas, w: Float, h: Float): Boolean {
        val moving = smooth.step()
        val v = value?.let { smooth.shown }
        val hot = !unsupported && v != null && reading.warn != null && v >= reading.warn
        val f = if (unsupported || v == null) 0f else ((v - reading.min) / (reading.max - reading.min)).coerceIn(0f, 1f)
        canvas.save()
        if (editing && (!framed || roundGauge)) { // room inside the dashed outline
            canvas.translate(INSET, INSET)
            canvas.scale((w - 2 * INSET) / w, (h - 2 * INSET) / h)
        }
        when {
            roundGauge -> {
                val size = minOf(w, h)
                skin.gauge(canvas, FullSkin.Gauge(
                    label = labelOverride ?: reading.short, tight = labelTight, unit = reading.unit, frac = f,
                    warn = reading.warn?.let { (it - reading.min) / (reading.max - reading.min) },
                    text = v?.let { reading.text(it) }, hot = hot, none = unsupported,
                    channel = Channels.forKey(reading.key, skin.s1), cells = reading.cells, decimals = reading.decimals,
                    // The whole width of its place, less a little on Rally stage's board.
                    nameRoom = (if (skin.layout == DashLayout.RALLY) size - 14f else w - 4f) * 200f / size, nameLeast = MIN_NAME * 200f / size,
                ), (w - size) / 2f, (h - size) / 2f, size)
            }
            skin.atomic -> meterTile(canvas, w, h, v, f, hot)
            listed -> listTile(canvas, w, h, v, f, hot)
            else -> tile(canvas, w, h, v, f, hot)
        }
        canvas.restore()
        if (editing) drawEdit(canvas, w, h)
        return moving
    }

    private fun drawEdit(canvas: Canvas, w: Float, h: Float) {
        line.color = skin.accent; line.strokeWidth = 2f
        line.pathEffect = if (picked) null else DASHES
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 8f, 8f, line)
        line.pathEffect = null
        fill.shader = null; fill.color = skin.accent
        // In the corner the name isn't in.
        val x = if (!roundGauge && (atEnd || skin.atomic && meterBeside)) 14f else w - 14f
        canvas.drawCircle(x, 14f, 11f, fill)
        pencil.setBounds((x - 7f).roundToInt(), 7, (x + 7f).roundToInt(), 21)
        pencil.draw(canvas)
    }

    /** The panel behind the reading, in the style's own shape. */
    private fun panel(canvas: Canvas, w: Float, h: Float, hot: Boolean) {
        fill.shader = null
        fun box(colour: Int, r: Float) { fill.color = colour; canvas.drawRoundRect(0f, 0f, w, h, r, r, fill) }
        fun edge(colour: Int, r: Float, t: Float) { line.color = colour; line.strokeWidth = t; canvas.drawRoundRect(t / 2, t / 2, w - t / 2, h - t / 2, r, r, line) }
        when (skin.layout) {
            DashLayout.LIVERY -> {
                val lean = skin.skew / 2; val o = skewOffset(lean, h)
                rect.set(0f, 0f, w, h)
                path.panel(rect, lean, skin.radius)
                fill.color = skin.panel; canvas.drawPath(path, fill)
                path.reset(); path.moveTo(o, 0f); path.lineTo(o + 6f, 0f); path.lineTo(6f, h); path.lineTo(0f, h); path.close()
                fill.color = if (hot) skin.red else skin.s1; canvas.drawPath(path, fill)
            }
            DashLayout.TELEMETRY -> {
                box(skin.panel, 2f); edge(skin.outline, 2f, 1f)
                fill.color = if (hot) skin.red else skin.onPanel(Channels.forKey(reading.key, skin.s1)); canvas.drawRect(0f, 0f, 4f, h, fill)
            }
            DashLayout.COCKPIT -> { box(skin.panel, 16f); edge(skin.outline, 16f, 1f) }
            DashLayout.CYBERPUNK -> {
                val c = 12f
                path.reset(); path.moveTo(0f, 0f); path.lineTo(w - c, 0f); path.lineTo(w, c); path.lineTo(w, h); path.lineTo(c, h); path.lineTo(0f, h - c); path.close()
                fill.color = skin.panel; canvas.drawPath(path, fill)
                line.color = skin.outline; line.strokeWidth = 1f; canvas.drawPath(path, line)
                fill.color = if (hot) skin.red else skin.s2; canvas.drawRect(0f, 0f, 34f, 2f, fill)
            }
            DashLayout.RETRO -> { box(skin.panel, 6f); edge(skin.outline, 6f, 1f) }
            DashLayout.RALLY -> if (orange) box(if (hot) skin.red else skin.s1, 6f) else { box(skin.bg, 6f); edge(if (hot) skin.red else skin.s2, 6f, 3f) }
            DashLayout.HAIRLINE -> { fill.color = skin.outline; canvas.drawRect(0f, 0f, w, 1f, fill) }
            DashLayout.ATOMIC -> { box(skin.panel, 12f); edge(skin.outline, 12f, 2f) }
            else -> Unit
        }
    }

    /** The name, the number with its unit, and a level bar, one under the other. */
    private fun tile(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        panel(canvas, w, h, hot)
        val left = padLeft(h); val right = w - padRight(h); val room = right - left
        val retro = skin.layout == DashLayout.RETRO
        val want = when (skin.layout) {
            DashLayout.LIVERY -> minOf(h * 0.44f, w * 0.23f, 50f)
            DashLayout.TELEMETRY -> minOf(h * 0.52f, w * 0.34f, 64f)
            DashLayout.CYBERPUNK -> minOf(h * 0.42f, w * 0.23f, 46f)
            DashLayout.RETRO -> minOf(h * 0.38f, w * 0.18f, 42f)
            DashLayout.RALLY -> minOf(h * 0.44f, w * 0.22f, 50f)
            DashLayout.FIELD, DashLayout.FIELD2 -> if (kind == FullDash.Layout.SPEED) 30f else if (small) 26f else minOf(h * 0.42f, w * 0.26f, 46f)
            else -> minOf(h * 0.44f, w * 0.27f, 54f)
        }
        val barH = when (skin.layout) {
            DashLayout.TELEMETRY, DashLayout.RALLY -> 0f
            DashLayout.HAIRLINE -> 2f
            DashLayout.CYBERPUNK, DashLayout.RETRO -> 7f
            DashLayout.FIELD, DashLayout.FIELD2 -> (h * 0.1f).coerceIn(7f, 11f)
            else -> 4f
        }
        val gap = minOf(8f, h * 0.05f)
        // Three lines, centred. A line of lettering is as tall as its capitals plus a little air.
        // Retro digital's segments fill their whole height, so they need more.
        val nameH = nameSize * 1.12f; val numH = want * if (retro) 1.04f else 0.86f
        val total = nameH + gap + numH + (if (barH > 0f) gap + barH + 1f else 0f)
        val top = (h - total) / 2f
        val face = if (skin.layout == DashLayout.COCKPIT) skin.ui500 else skin.numbers
        val align = if (atEnd) Paint.Align.RIGHT else Paint.Align.LEFT
        val edge = if (atEnd) right else left

        val onBlock = if (hot) onRed else onOrange
        val nameInk = if (orange) onBlock else skin.nameInk
        val flag = if (hot && skin.layout == DashLayout.FIELD) " HIGH" else ""
        val flagW = if (flag.isEmpty()) 0f else skin.width(flag, nameSize, skin.names)
        val nameY = top + nameH * 0.86f
        drawName(canvas, edge - if (atEnd) flagW else 0f, nameY, room - flagW, nameInk, align)
        // On the amber screen the danger orange alone is too close to the normal ink to tell apart.
        if (flag.isNotEmpty()) skin.text(canvas, flag, if (atEnd) right - flagW else left + minOf(room - flagW, skin.width(name(), nameSize, skin.names, spacing)), nameY, nameSize, skin.red, skin.names)

        val numY = top + nameH + gap + numH * if (retro) 0.98f else 0.92f
        val ink = if (unsupported) (if (orange) onBlock else skin.muted) else if (orange) onBlock else if (hot) skin.hotInk else skin.numberInk
        val unitInk = if (orange) onBlock else if (hot && skin.fieldUnit) skin.red else skin.unitInk
        val unitFace = if (skin.fieldUnit) skin.mono else skin.ui500
        val unitSize = if (skin.fieldUnit) maxOf(14f, want * 0.5f) else if (small) 12f else (h * 0.14f).coerceIn(12f, 15f)
        val unitW = if (unsupported || reading.unit.isEmpty()) 0f else skin.width(reading.unit, unitSize, unitFace) + 5f
        if (retro) {
            if (unsupported) skin.text(canvas, "N/A", left, numY, want * 0.9f, skin.muted, skin.ui600)
            else {
                val s = v?.let { reading.text(it) }
                val cells = maxOf(reading.cells, s?.count { it != '.' } ?: 0)
                val size = skin.fitSize(lcdGhost(cells, reading.decimals), want, skin.lcd, room - unitW)
                val nw = skin.lcdNumber(canvas, s, cells, reading.decimals, left, numY, size, if (hot) skin.red else skin.s1, Paint.Align.LEFT)
                skin.text(canvas, reading.unit, left + nw + 5f, numY, unitSize, unitInk)
            }
        } else {
            val s = if (unsupported) "N/A" else v?.let { reading.text(it) } ?: if (skin.fieldUnit) "--" else "—"
            var size = skin.fitSize(reading.widest, want, face, room - unitW)
            size = skin.fitSize(s, size, face, room - unitW) // a number past the end of its scale
            val nw = skin.width(s, size, face)
            val x = if (atEnd) right - nw - unitW else left
            if (skin.fieldUnit && !unsupported) skin.glowText(canvas, s, x, numY, size, ink, face, Paint.Align.LEFT) else skin.text(canvas, s, x, numY, size, ink, face)
            if (unitW > 0f) skin.text(canvas, reading.unit, x + nw + 5f, numY, unitSize, unitInk, unitFace)
        }
        if (barH > 0f) bar(canvas, left, right, top + total - barH, barH, f, hot)
    }

    /** The level bar, in the style's own look. */
    private fun bar(canvas: Canvas, l: Float, r: Float, y: Float, barH: Float, f: Float, hot: Boolean) {
        fill.shader = null
        when (skin.layout) {
            DashLayout.CYBERPUNK, DashLayout.RETRO, DashLayout.FIELD, DashLayout.FIELD2 -> {
                val n = 10; val gap = if (skin.fieldUnit) 3f else 2f
                val sw = (r - l - gap * (n - 1)) / n
                val on = (f * n).roundToInt()
                for (i in 0 until n) {
                    val x = l + i * (sw + gap)
                    val colour = if (hot) skin.red else if (skin.fieldUnit) skin.ink else if (skin.layout == DashLayout.RETRO) skin.s1 else ColorUtils.blendARGB(skin.s2, skin.s1, i / 9f)
                    if (i < on && skin.lit && skin.fieldUnit) { fill.color = ColorUtils.setAlphaComponent(colour, 60); canvas.drawRect(x - 1.5f, y - 1.5f, x + sw + 1.5f, y + barH + 1.5f, fill) }
                    fill.color = if (i < on) colour else if (skin.fieldUnit) skin.faint else skin.track
                    canvas.drawRect(x, y, x + sw, y + barH, fill)
                }
            }
            DashLayout.HAIRLINE -> {
                fill.color = skin.outline; canvas.drawRect(l, y + 0.5f, r, y + 1.5f, fill)
                fill.color = if (hot) skin.red else skin.s1; canvas.drawRect(l, y, l + (r - l) * f, y + 2f, fill)
            }
            DashLayout.COCKPIT -> {
                fill.color = skin.track; canvas.drawRoundRect(l, y, r, y + barH, 2f, 2f, fill)
                if (f > 0f) {
                    fill.color = if (hot) skin.red else Color.BLACK
                    if (!hot) fill.shader = LinearGradient(l, 0f, maxOf(l + 1f, l + (r - l) * f), 0f, skin.s1, skin.s2, Shader.TileMode.CLAMP)
                    canvas.drawRoundRect(l, y, l + (r - l) * f, y + barH, 2f, 2f, fill); fill.shader = null
                }
            }
            else -> {
                // Follows the lean of a livery's panel at its foot.
                fill.color = skin.track; canvas.drawRect(l, y, r, y + barH, fill)
                fill.color = if (hot) skin.red else skin.fg; canvas.drawRect(l, y, l + (r - l) * f, y + barH, fill)
            }
        }
    }

    /** Atomic gauges: a cream panel meter with the name and number under it, or beside it. */
    private fun meterTile(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        panel(canvas, w, h, hot)
        val s = if (unsupported) "N/A" else "${v?.let { reading.text(it) } ?: "--"} ${reading.unit}"
        val ink = if (unsupported) skin.muted else if (hot) skin.hotInk else skin.s1
        val needle = if (unsupported || v == null) null else f
        val warn = reading.warn?.let { (it - reading.min) / (reading.max - reading.min) }
        val ends = skin.ends(reading.key, reading.min, reading.max)
        val pad = 6f
        fun numberSize(want: Float, room: Float) = minOf(skin.fitSize("${reading.widest} ${reading.unit}", want, skin.mono, room), skin.fitSize(s, want, skin.mono, room))
        if (meterBeside) {
            val mr = pad + meterW(w)
            skin.meter(canvas, pad, pad, mr, h - pad, ends, needle, warn, 14f)
            val x = mr + 8f; val room = w - pad - x
            val size = numberSize(if (kind == FullDash.Layout.WALL) 24f else 20f, room)
            val total = nameSize + 6f + size * 0.75f
            val top = (h - total) / 2f
            drawName(canvas, x, top + nameSize * 0.85f, room, skin.muted)
            skin.text(canvas, s, x, top + total, size, ink, skin.mono)
        } else if (w >= 170f && kind != FullDash.Layout.SPEED) {
            // Name on the left and number on the right of one line.
            val size = 24f
            val foot = 32f
            skin.meter(canvas, pad, pad, w - pad, h - foot, ends, needle, warn)
            val numW = skin.width(s, size, skin.mono)
            val y = h - foot / 2f + 5f
            val room = w - 24f
            val number = if (numW > room * 0.62f) skin.fitSize(s, size, skin.mono, room * 0.62f) else size
            skin.text(canvas, s, w - 12f, y + 2f, number, ink, skin.mono, Paint.Align.RIGHT)
            drawName(canvas, 12f, y, room - skin.width(s, number, skin.mono) - 8f, skin.muted)
        } else {
            val foot = 42f
            skin.meter(canvas, pad, pad, w - pad, h - foot, ends, needle, warn, 14f)
            drawName(canvas, w / 2f, h - 26f, w - 16f, skin.muted, Paint.Align.CENTER)
            skin.text(canvas, s, w / 2f, h - 8f, numberSize(20f, w - 16f), ink, skin.mono, Paint.Align.CENTER)
        }
    }

    /** Field unit Mk II: name and status, then the level bar and the number, as in its readings list. */
    private fun listTile(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        val left = 4f; val right = w - 4f
        val ink = if (unsupported) skin.dim else if (hot) skin.red else skin.ink
        val want = if (small) 21f else minOf(h * 0.34f, 28f)
        val gap = minOf(9f, h * 0.08f)
        val total = nameSize * 0.8f + gap + want * 0.72f
        val top = (h - total) / 2f
        val nameY = top + nameSize * 0.8f; val numY = top + total
        val status = if (unsupported || reading.warn == null || v == null) "" else if (hot) "HIGH" else "OK"
        val statusW = if (status.isEmpty()) 0f else skin.width(status, 13f, skin.mono) + 8f
        drawName(canvas, left, nameY, right - left - statusW, if (hot) skin.red else skin.ink)
        if (status.isNotEmpty() && !editing) skin.text(canvas, status, right, nameY, 13f, if (hot) skin.red else skin.dim, skin.mono, Paint.Align.RIGHT)
        val s = if (unsupported) "N/A" else "${v?.let { reading.text(it) } ?: "--"} ${reading.unit}"
        val wide = "${reading.widest} ${reading.unit}"
        val size = minOf(skin.fitSize(wide, want, skin.mono, (right - left) * 0.7f), skin.fitSize(s, want, skin.mono, (right - left) * 0.7f))
        skin.glowText(canvas, s, right, numY, size, ink, skin.mono, Paint.Align.RIGHT)
        val barH = (h * 0.1f).coerceIn(7f, 11f)
        // The bar keeps its length while the number changes width.
        val barEnd = right - maxOf(skin.width(wide, size, skin.mono), skin.width(s, size, skin.mono)) - 10f
        if (barEnd > left + 24f) bar(canvas, left, barEnd, numY - want * 0.33f - barH / 2f, barH, f, hot)
    }

    private companion object {
        /** Names never go below this (11 is the app's smallest text). */
        const val MIN_NAME = 11f
        /** Room left inside the dashed outline where the style has no panel. */
        const val INSET = 7f
        val DASHES = DashPathEffect(floatArrayOf(7f, 5f), 0f)
    }
}

/** What the main dials show: speed and engine speed gliding between readings, and the drive's top speed. */
internal interface FullMain {
    fun setMain(speed: Float?, rpm: Float?)
    fun setTop(top: Float?) {}
}

/** The scale the revs and speed are drawn on. */
class FullScale(val rpmMax: Float, val redline: Float, val speedUnit: String) {
    val mph get() = speedUnit.equals("mph", ignoreCase = true)
}

/** Shared by the parts that draw speed or engine speed themselves. */
internal abstract class FullMainPart(context: Context, skin: FullSkin, protected val scale: FullScale) : FullPart(context, skin), FullMain {
    private var speed: Float? = null
    private var rpm: Float? = null
    private val smoothSpeed = SmoothValue(tauMs = 140f, settle = 0.05f)
    private val smoothRpm = SmoothValue(tauMs = 110f, settle = 2f)
    protected var topSpeed: Float? = null
        private set

    override fun setMain(speed: Float?, rpm: Float?) {
        this.speed = speed; this.rpm = rpm
        smoothSpeed.set(speed); smoothRpm.set(rpm)
        if (!isShown) { smoothSpeed.snap(); smoothRpm.snap() }
        describe(spoken(speed, rpm))
        invalidate()
    }

    override fun setTop(top: Float?) { if (topSpeed != top) { topSpeed = top; invalidate() } }

    protected open fun spoken(speed: Float?, rpm: Float?) = "Speed ${speed?.roundToInt() ?: "unknown"} ${scale.speedUnit}, engine ${rpm?.roundToInt() ?: "unknown"} rpm"

    final override fun draw(canvas: Canvas, w: Float, h: Float): Boolean {
        val moving = smoothSpeed.step() or smoothRpm.step()
        draw(canvas, w, h, speed?.let { smoothSpeed.shown }, rpm?.let { smoothRpm.shown })
        return moving
    }

    protected abstract fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?)

    protected fun rpmText(rpm: Float?, comma: Boolean = true): String =
        rpm?.let { String.format(Locale.US, if (comma) "%,d" else "%d", (it / 10f).roundToInt() * 10) } ?: if (skin.fieldUnit || skin.atomic) "----" else "—"
    protected fun hot(rpm: Float?) = rpm != null && rpm >= scale.redline
}

/** The rev bar across the top of One big speed. */
internal class FullRevBar(context: Context, skin: FullSkin, scale: FullScale) : FullMainPart(context, skin, scale) {
    override fun spoken(speed: Float?, rpm: Float?) = "Engine ${rpm?.roundToInt() ?: "unknown"} rpm"
    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) = skin.revBar(canvas, w, h, rpm, scale.rpmMax, scale.redline)
}

/** One big speed's middle row: the exact engine speed, the speed as big as it goes, and its unit with the top speed. */
internal class FullSpeedRow(context: Context, skin: FullSkin, scale: FullScale) : FullMainPart(context, skin, scale) {
    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) {
        val gap = 10f
        val side = (w - 2 * gap) / 3.55f; val mid = side * 1.55f
        val cx = w / 2f
        val lay = skin.layout
        // The speed.
        if (skin.atomic) {
            val th = minOf(h - 2f, mid / 2.36f)
            skin.tubes(canvas, cx, (h - th) / 2f, th, speed?.roundToInt()?.coerceIn(0, 999)?.let { String.format(Locale.US, "%03d", it) } ?: "---", glass = true)
        } else if (lay == DashLayout.RETRO) {
            val size = minOf(h * 0.8f, mid / 2.75f)
            skin.lcdNumber(canvas, speed?.roundToInt()?.toString(), 3, 0, cx, h / 2f + size / 2f, size, skin.s1)
        } else {
            val size = when (lay) {
                DashLayout.TELEMETRY -> minOf(h * 1.18f, mid / 1.5f)
                DashLayout.LIVERY, DashLayout.RALLY, DashLayout.CYBERPUNK -> minOf(h * 1.08f, mid / 2.5f)
                DashLayout.FIELD, DashLayout.FIELD2 -> minOf(h * 1.2f, mid / 1.7f)
                else -> minOf(h * 1.08f, mid / 1.8f)
            }
            val s = speed?.roundToInt()?.toString() ?: if (skin.fieldUnit) "--" else "—"
            skin.number(canvas, s, cx, h / 2f + size * 0.35f, size, if (skin.fieldUnit) skin.ink else skin.fg)
        }
        // The engine speed on the left, and the speed's unit and the drive's top speed on the right.
        val hot = hot(rpm)
        val noteFace = if (skin.atomic) skin.round else if (skin.fieldUnit) skin.mono else skin.ui500
        val noteInk = if (skin.fieldUnit) skin.dim else skin.muted
        val big = when (lay) { DashLayout.TELEMETRY -> 36f; DashLayout.ATOMIC -> 40f; DashLayout.FIELD, DashLayout.FIELD2 -> 34f; DashLayout.RETRO -> 26f; else -> 30f }
        val face = when (lay) { DashLayout.COCKPIT -> skin.ui600; DashLayout.RETRO -> skin.ui600; else -> skin.numbers }
        val y = h / 2f + 4f; val noteY = y + 21f
        val ink = if (hot) skin.hotInk else when (lay) { DashLayout.CYBERPUNK, DashLayout.RETRO -> skin.s2; DashLayout.ATOMIC -> FullSkin.NIXIE; DashLayout.FIELD, DashLayout.FIELD2 -> skin.ink; else -> skin.fg }
        if (lay == DashLayout.RETRO) skin.lcdNumber(canvas, rpm?.let { rpmText(it, comma = false) }, 4, 0, 0f, y, big, if (hot) skin.red else skin.s2, Paint.Align.LEFT)
        else {
            val s = rpmText(rpm, comma = !skin.fieldUnit && !skin.atomic)
            val size = skin.fitSize(s, big, face, side - 6f)
            if (skin.fieldUnit || skin.atomic) skin.glowText(canvas, s, 0f, y, size, ink, face, Paint.Align.LEFT, glow = if (skin.atomic && !hot) skin.s2 else ink)
            else skin.text(canvas, s, 0f, y, size, ink, face)
        }
        skin.text(canvas, "rpm", 0f, noteY, 15f, noteInk, noteFace)
        val x = w - side
        val unitFace = if (skin.atomic) skin.round else face
        val unitInk = when (lay) { DashLayout.CYBERPUNK -> skin.s2; DashLayout.RETRO -> skin.muted; DashLayout.FIELD, DashLayout.FIELD2 -> skin.ink; else -> skin.fg }
        skin.text(canvas, scale.speedUnit, x + 6f, y, skin.fitSize(scale.speedUnit, if (skin.atomic) 30f else big, unitFace, side - 6f), unitInk, unitFace)
        topSpeed?.let { skin.text(canvas, "Top ${it.roundToInt()}", x + 6f, noteY, 15f, noteInk, noteFace) }
    }
}

/** One of Twin dials' two big dials: the speed, or the engine speed ([rev]). */
internal class FullDial(context: Context, skin: FullSkin, scale: FullScale, private val rev: Boolean) : FullMainPart(context, skin, scale) {
    private val top = if (rev) scale.rpmMax / 1000f else if (scale.mph) 160f else 240f
    private val marks = if (rev) (0..top.toInt() step (if (top > 10f) 2 else 1)).map { it / top to it.toString() }
        else (0..top.toInt() step 40).map { it / top to it.toString() }

    override fun spoken(speed: Float?, rpm: Float?) = if (rev) "Engine ${rpm?.roundToInt() ?: "unknown"} rpm" else "Speed ${speed?.roundToInt() ?: "unknown"} ${scale.speedUnit}"

    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) {
        val size = minOf(w, h)
        val v = if (rev) rpm?.div(1000f) else speed
        skin.gauge(canvas, FullSkin.Gauge(
            label = if (rev) "Engine speed" else "Speed", unit = if (rev) "rpm" else scale.speedUnit,
            frac = ((v ?: 0f) / top).coerceIn(0f, 1f), warn = if (rev) scale.redline / scale.rpmMax else null,
            text = if (rev) rpm?.let { rpmText(it) } else speed?.roundToInt()?.toString(), hot = rev && hot(rpm),
            big = true, marks = marks, rev = rev, top = top,
            // 5 mph, 8 km/h or 250 rpm.
            steps = if (rev) (top * 4f).roundToInt() else if (scale.mph) 32 else 30, channel = if (rev) Channels.RPM else Channels.SPEED, cells = if (rev) 4 else 3,
        ), (w - size) / 2f, (h - size) / 2f, size)
    }
}

/** The Field units' main display on the glass, without the casing their normal Dashboard draws round it. */
internal class FullFieldDisplay(context: Context, skin: FullSkin, scale: FullScale) : FullMainPart(context, skin, scale) {
    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) {
        val size = minOf(w, h)
        skin.fieldDisplay(canvas, (w - size) / 2f, (h - size) / 2f, size, speed, rpm, scale.rpmMax, scale.redline, scale.speedUnit, topSpeed)
    }
}

/** Race telemetry's big engine speed and speed, side by side. */
internal class FullTeleNumbers(context: Context, skin: FullSkin, scale: FullScale) : FullMainPart(context, skin, scale) {
    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) {
        val left = (w - 12f) * 0.56f
        val size = minOf(h * 0.84f, 96f, skin.fitSize("8,888", 96f, skin.numbers, left - 14f), skin.fitSize("888", 96f, skin.numbers, w - left - 26f))
        val y = (h - 20f) / 2f + size * 0.36f
        fun cell(x: Float, colour: Int, s: String, ink: Int, note: String) {
            fillBar(canvas, x, h, colour)
            skin.text(canvas, s, x + 12f, y, size, ink, skin.numbers)
            skin.text(canvas, note, x + 13f, h - 4f, 13f, skin.muted)
        }
        cell(0f, skin.onPanel(Channels.RPM), rpmText(rpm), if (hot(rpm)) skin.hotInk else skin.fg, "rpm")
        cell(left + 12f, skin.onPanel(Channels.SPEED), speed?.roundToInt()?.toString() ?: "—", skin.fg, topSpeed?.let { "${scale.speedUnit} · top ${it.roundToInt()}" } ?: scale.speedUnit)
    }

    private fun fillBar(canvas: Canvas, x: Float, h: Float, colour: Int) {
        skin.fill.shader = null; skin.fill.color = colour
        canvas.drawRect(x, 2f, x + 3f, h - 2f, skin.fill)
    }
}

/** The speed under the main dial: a livery's decal, or Rally stage's framed block. */
internal class FullSpeedPlate(context: Context, skin: FullSkin, scale: FullScale) : FullMainPart(context, skin, scale) {
    private val path = Path()
    private val rect = RectF()

    override fun spoken(speed: Float?, rpm: Float?) = "Speed ${speed?.roundToInt() ?: "unknown"} ${scale.speedUnit}"

    override fun draw(canvas: Canvas, w: Float, h: Float, speed: Float?, rpm: Float?) {
        val s = speed?.roundToInt()?.toString() ?: "—"
        val note = topSpeed?.let { "Top ${it.roundToInt()}" }
        val fill = skin.fill.apply { shader = null }
        if (skin.layout == DashLayout.RALLY) {
            fill.color = skin.bg; canvas.drawRoundRect(0f, 0f, w, h, 6f, 6f, fill)
            skin.stroke.apply { shader = null; color = skin.s2; strokeWidth = 3f }
            canvas.drawRoundRect(1.5f, 1.5f, w - 1.5f, h - 1.5f, 6f, 6f, skin.stroke)
            val y = h / 2f
            skin.text(canvas, "SPEED", 14f, y - 2f, 13f, skin.fg, skin.ui600, spacing = 0.06f)
            note?.let { skin.text(canvas, it, 14f, y + 17f, 13f, skin.muted) }
            val unitW = skin.width(scale.speedUnit, 15f, skin.ui600) + 6f
            val room = w - 28f - 74f - unitW
            val size = skin.fitSize("888", minOf(h * 0.84f, 96f), skin.numbers, room)
            val right = w - 14f - unitW
            skin.text(canvas, s, right, y + size * 0.36f, size, skin.fg, skin.numbers, Paint.Align.RIGHT)
            skin.text(canvas, scale.speedUnit, right + 6f, y + size * 0.36f, 15f, skin.fg, skin.ui600)
            return
        }
        val o = skewOffset(skin.skew, h)
        rect.set(0f, 0f, w, h); path.panel(rect, skin.skew, skin.radius)
        fill.color = skin.panel; canvas.drawPath(path, fill)
        path.reset(); path.moveTo(o, 0f); path.lineTo(o + 6f, 0f); path.lineTo(6f, h); path.lineTo(0f, h); path.close()
        fill.color = skin.s1; canvas.drawPath(path, fill)
        // The number and its unit in the middle, the name and the top speed in the corners.
        val size = minOf(h * 0.66f, skin.fitSize("888", 56f, skin.numbers, w * 0.42f))
        val y = h / 2f + size * 0.36f
        val nw = skin.width(s, size, skin.numbers); val uw = skin.width(scale.speedUnit, 14f, skin.ui500) + 5f
        val x = (w - nw - uw) / 2f
        skin.text(canvas, s, x, y, size, skin.fg, skin.numbers)
        skin.text(canvas, scale.speedUnit, x + nw + 5f, y, 14f, skin.muted)
        val nameX = o + 14f
        if (x - nameX > 40f) skin.text(canvas, "Speed", nameX, 20f, 13f, skin.muted)
        note?.let { skin.text(canvas, it, w - 12f, 20f, 13f, skin.muted, align = Paint.Align.RIGHT) }
    }
}
