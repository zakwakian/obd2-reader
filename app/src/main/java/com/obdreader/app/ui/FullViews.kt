package com.obdreader.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.obd.FullDash
import com.obdreader.app.obd.FullLimits
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A reading as the full screen dashboard shows it, already in the units chosen (see MainActivity's Readout). */
data class FullReading(
    val key: String, val label: String, val unit: String, val decimals: Int, val min: Float, val max: Float, val warn: Float?,
    /** The name as drawn, shorter than [label] where that's too long for a tile. */
    val short: String = label,
    /** What to write where [short] doesn't fit, or null to cut it short. */
    val tight: String? = null,
    /** Numbers it may have to show past the ends of its scale. */
    val beyond: List<Float> = emptyList(),
) {
    fun text(v: Float): String = String.format(Locale.US, "%.${decimals}f", v)
        .let { if (it.startsWith("-") && it.none { c -> c in '1'..'9' }) it.drop(1) else it } // no "-0"

    /** As the tiles write it: five figures and up in thousands ("98.4k", "160k"), such as fuel rail pressure in kPa. */
    fun brief(v: Float): String = if (abs(v) < 10_000f) text(v) else if (abs(v) < 99_950f) String.format(Locale.US, "%.1fk", v / 1000f) else "${(v / 1000f).roundToInt()}k"
    /** The longest number its scale needs, so the number's size doesn't change as it moves. */
    val widest: String get() = ((listOf(min, max) + beyond).map { brief(it) } + if (max >= 10_000f) listOf("99.9k") else emptyList()).maxByOrNull { it.length }!!
    /** Digits for Retro digital's segments. */
    val cells: Int get() = (beyond + min + max).maxOf { v -> text(v).count { it != '.' } }.coerceAtLeast(2)
}

/** A part of the full screen dashboard, drawn in dp times [u] (more than 1 on a tablet's bigger screen). */
internal abstract class FullPart(context: Context, skin: FullSkin) : View(context) {
    /** What it's drawn with. A reading over its limit swaps it for the red one while it flashes. */
    protected var skin: FullSkin = skin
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
    /** The style in white on red, made when a reading first goes over its limit. */
    private val alarm: () -> FullSkin,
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
    private val first = skin.layout == DashLayout.RALLY && slot == 0 && !roundGauge
    /** Over its limit it's a plain one, like the others: red wouldn't show up flashing over the block. */
    private val orange get() = first && !(over && flashes && !editing)
    private fun inkOn(block: Int) = listOf(skin.fg, skin.bg).maxByOrNull { ColorUtils.calculateContrast(it, block) }!!
    private val onOrange = inkOn(skin.s1)
    private val onRed = inkOn(skin.red)
    /** Atomic gauges: the meter stands beside the name and number where the tiles are low and wide. */
    private val meterBeside = kind == FullDash.Layout.WALL || kind == FullDash.Layout.TWIN
    /** The style draws a panel round each reading. */
    private val framed = !skin.fieldUnit && skin.layout != DashLayout.HAIRLINE
    /** While the readings are being chosen it stands beside them everywhere, to leave room for the limit. */
    private val beside get() = meterBeside || editing || statsUnder
    /** Mk II shows a status at the right, and the level bar beside the number, as in its readings list. */
    private val listed = skin.layout == DashLayout.FIELD2 && kind != FullDash.Layout.SPEED
    private val small = kind == FullDash.Layout.SPEED || kind == FullDash.Layout.TWIN
    private val pencil by lazy { context.getDrawable(R.drawable.ic_edit)!!.mutate().apply { setTint(skin.onAccent) } }

    /** The size of the names, the same in every tile (see [nameFit]). */
    var nameSize = 12f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The most the numbers may be, the same in every tile (see [numberFit]). */
    var numberMost = 99f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** In a narrow tile the unit stands at the end of the bar, so the number has the whole width (see [crowded]). */
    var unitLow = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** In a tile too narrow for a column of their own, the lowest and highest stand on one line under the rest (see [narrow]). */
    var statsUnder = false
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

    /** Above this the reading flashes red, or null for no limit. In the units shown, like the reading. */
    var limit: Float? = null
        set(v) { if (field != v) { field = v; tell(); invalidate() } }

    /** Whether it may flash: not in the settings' preview with made-up readings. */
    var flashes = true
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The lowest and highest it has been, as written, or null before there's a reading. */
    private var lowest: String? = null
    private var highest: String? = null
    private var spokenRange = ""
    fun setRange(low: Double?, high: Double?) {
        val l = low?.toFloat()?.let { reading.brief(it) }; val h = high?.toFloat()?.let { reading.brief(it) }
        if (l == lowest && h == highest) return
        lowest = l; highest = h
        spokenRange = if (low != null && high != null) ". Minimum ${reading.text(low.toFloat())}, maximum ${reading.text(high.toFloat())}" else ""
        tell(); invalidate()
    }

    /** Whether the reading is above its limit now. */
    val over: Boolean get() = !unsupported && FullLimits.over(value?.toDouble(), limit?.toDouble(), reading.decimals)
    private val limitText get() = limit?.let { "Limit ${reading.text(it)} ${reading.unit}".trimEnd() } ?: "No limit"
    /** How far along its scale the limit is. */
    private val limitAt get() = limit?.let { ((it - reading.min) / (reading.max - reading.min)).coerceIn(0f, 1f) }

    init { tell() }

    private fun tell() {
        val name = labelOverride ?: reading.label
        val v = value
        describe(when {
            editing -> "Change $name. $limitText"
            unsupported -> "$name not reported by this car"
            v == null -> name
            else -> "$name ${reading.text(v)} ${reading.unit}" + (if (over) ", over its limit of ${reading.text(limit!!)}" else "") + spokenRange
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
    private fun nameRoom(w: Float, h: Float): Float = (w - statsRoom()).let { room ->
        when {
            skin.atomic -> if (beside) w - 12f - meterW(w) - if (meterless(w)) 16f else 8f else if (oneLine(room)) room - 24f - skin.width("${reading.widest} ${reading.unit}", 22f, skin.mono) - 8f else room - 16f
            listed -> room - 8f - skin.width("HIGH", 13f, skin.mono) - 8f
            else -> room - padLeft(h) - padRight(h)
        }
    }

    /** Atomic gauges: whether the name and the number share a line under the meter. */
    private fun oneLine(w: Float) = w >= 170f && kind != FullDash.Layout.SPEED

    // The lowest and highest, in a column of their own at the right.

    private val statFace get() = if (skin.fieldUnit) skin.mono else skin.ui600
    private val statSize by lazy { skin.fitSize(reading.widest, STAT, statFace, STAT_MOST) }
    /** The column's width: the widest number it may have to hold, or its words. */
    private val statW by lazy { maxOf(skin.width(reading.widest, statSize, statFace), skin.width("Max", STAT_NAME, skin.ui500)) }
    /** The room it takes from the reading, with the gap beside it. While the readings are being chosen it isn't there. */
    private fun statsRoom() = if (editing || statsUnder) 0f else statW + if (small) 9f else 11f

    private fun stats(canvas: Canvas, right: Float, h: Float) {
        val top = highest ?: return; val low = lowest ?: return
        if (editing || statsUnder || unsupported) return
        // Four lines, centred and close together, smaller in a low tile.
        val k = minOf(1f, (h - 6f) / STAT_H)
        val face = statFace; val names = if (skin.fieldUnit) skin.mono else skin.ui500
        fun size(s: String) = skin.fitSize(s, statSize * k, face, STAT_MOST)
        val nameInk = if (orange) block() else if (skin.fieldUnit) skin.dim else skin.muted
        val ink = if (orange) block() else if (skin.fieldUnit) skin.ink else skin.fg
        var y = h / 2f - STAT_H * k / 2f
        for ((word, number) in listOf("Max" to top, "Min" to low)) {
            skin.text(canvas, word, right, y + 9f * k, maxOf(11f, STAT_NAME * k), nameInk, names, Paint.Align.RIGHT)
            skin.text(canvas, number, right, y + 22.5f * k, size(number), ink, face, Paint.Align.RIGHT)
            y += 29f * k
        }
    }

    /** The lowest and highest on one line, with arrows for words, as under a round gauge. */
    private fun statsLine(canvas: Canvas, x: Float, y: Float, room: Float) {
        if (unsupported) return
        val s = "\u2193${lowest ?: return}  \u2191${highest ?: return}"
        skin.text(canvas, s, x, y, skin.fitSize(s, 11.5f, statFace, room), if (orange) block() else if (skin.fieldUnit) skin.ink else skin.fg, statFace)
    }

    /**
     * Whether a tile of [w] by [h] is too narrow for the name, or an ordinary number, beside the
     * column with the lowest and highest.
     */
    fun narrow(w: Float, h: Float): Boolean {
        if (roundGauge || editing || h < if (listed) 50f else 56f) return false
        val s = reading.short.let { long -> reading.tight?.takeIf { skin.width(cased(long), MIN_NAME, skin.names) > nameRoom(w, h) } ?: long }
        if (skin.width(cased(s), MIN_NAME, skin.names) > nameRoom(w, h) && s.length <= 11) return true
        // Mk II's level bar shares the number's line.
        if (listed) return reading.widest.length <= 4 && w - 8f - statsRoom() - skin.width("${reading.widest} ${reading.unit}", numberFit(w, h)!!.first, skin.mono) - 10f <= LEAST_BAR
        // A longer number ("-14.5") may be smaller than the others, but not too small to read.
        return numberFit(w, h)!!.let { (fit, least) -> when (reading.widest.length) { in 0..4 -> fit < least; 5 -> fit < 14f; else -> false } }
    }

    /** The ink on Rally stage's orange block: another on it while it's red. */
    private fun block() = if (skin.alarm) Color.WHITE else if (blockHot) onRed else onOrange
    private var blockHot = false
    private val fade = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Smaller on a narrow phone, so the names still fit beside it. */
    private fun meterW(w: Float) = if (meterless(w)) 0f else (w - 12f) * if (statsUnder && small) 0.24f else if (w < 165f) 0.3f else 0.38f

    /** A panel meter too narrow to read gives way to a level bar. */
    private fun meterless(w: Float) = statsUnder && small && (w - 12f) * 0.24f < 28f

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
        val s = name().let { long -> (labelTight ?: reading.tight)?.takeIf { skin.width(long, MIN_NAME - 0.5f, skin.names) > room }?.let { cased(it) } ?: long }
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
        paint(canvas, w, h, v, f, hot && (!first || orange))
        if (editing) { drawEdit(canvas, w, h); return moving }
        if (!over || !flashes) return moving
        // Over its limit: the same reading in white on red, fading in and out over it.
        val level = AlarmFlash.level()
        if (skin.light && !(roundGauge && skin.layout == DashLayout.RALLY)) lightFlash(canvas, w, h, v, f, hot, level)
        else if (level > 0f) {
            val normal = skin
            canvas.saveLayerAlpha(-OUT - 2f, -2f, w + OUT + 2f, h + 2f, (level * 255f).roundToInt())
            skin = alarm()
            paint(canvas, w, h, v, f, hot)
            skin = normal
            canvas.restore()
        }
        return moving || AlarmFlash.moves
    }

    /**
     * The flash on a light look. Fading its dark letters into white ones would lose them halfway, so only
     * the red fades, and the letters change at once where white starts to read well on it.
     */
    private fun lightFlash(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean, level: Float) {
        if (level <= 0f) return
        val plain = if (roundGauge) skin.bg else skin.under
        val mix = ColorUtils.blendARGB(plain, skin.deep, level)
        fun each(of: (mix: Int, plain: Int, red: Int) -> Float): Int {
            fun one(shift: Int) = (of(mix shr shift and 255, plain shr shift and 255, skin.deep shr shift and 255) * 255f).roundToInt().coerceIn(0, 255)
            return Color.rgb(one(16), one(8), one(0))
        }
        if (level < WHITE_FROM) { // multiplied: the panel turns to the mix, dark letters stay dark
            fade.xfermode = MULTIPLY; fade.color = each { m, p, _ -> m / p.coerceAtLeast(1).toFloat() }
        } else { // screened: the red gets lighter, white letters stay white
            val normal = skin
            skin = alarm()
            paint(canvas, w, h, v, f, hot)
            skin = normal
            if (level >= 1f) return
            fade.xfermode = SCREEN; fade.color = each { m, _, red -> (m - red) / (255f - red) }
        }
        redShape(canvas, w, h, fade)
    }

    /** The shape that turns red, in the style's own shape. */
    private fun redShape(canvas: Canvas, w: Float, h: Float, p: Paint) {
        fun box(r: Float) = canvas.drawRoundRect(0f, 0f, w, h, r, r, p)
        when {
            roundGauge -> canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) * 0.495f, p)
            !framed -> canvas.drawRoundRect(-OUT, 0f, w + OUT / 2f, h, 4f, 4f, p)
            else -> when (skin.layout) {
                DashLayout.LIVERY -> { liveryPath(w, h); canvas.drawPath(path, p) }
                DashLayout.CYBERPUNK -> { cutPath(w, h); canvas.drawPath(path, p) }
                DashLayout.TELEMETRY -> box(2f)
                DashLayout.COCKPIT -> box(16f)
                DashLayout.ATOMIC -> box(12f)
                else -> box(6f)
            }
        }
    }

    private fun liveryPath(w: Float, h: Float) { rect.set(0f, 0f, w, h); path.panel(rect, skin.skew / 2, skin.radius) }
    private fun cutPath(w: Float, h: Float) {
        val c = 12f
        path.reset(); path.moveTo(0f, 0f); path.lineTo(w - c, 0f); path.lineTo(w, c); path.lineTo(w, h); path.lineTo(c, h); path.lineTo(0f, h - c); path.close()
    }

    private fun paint(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        blockHot = hot
        canvas.save()
        if (editing && (!framed || roundGauge)) { // room inside the dashed outline
            canvas.translate(INSET, INSET)
            canvas.scale((w - 2 * INSET) / w, (h - 2 * INSET) / h)
        }
        when {
            roundGauge -> {
                val size = minOf(w, h)
                skin.gauge(canvas, FullSkin.Gauge(
                    label = labelOverride ?: reading.short, tight = labelTight ?: reading.tight, unit = reading.unit, frac = f,
                    warn = reading.warn?.let { (it - reading.min) / (reading.max - reading.min) },
                    text = v?.let { reading.brief(it) }, hot = hot, none = unsupported,
                    channel = Channels.forKey(reading.key, skin.s1), cells = reading.cells, decimals = reading.decimals,
                    // The whole width of its place, less a little on Rally stage's board.
                    nameRoom = (if (skin.layout == DashLayout.RALLY) size - 14f else w - 4f) * 200f / size, nameLeast = MIN_NAME * 200f / size,
                    limit = if (editing || unsupported) null else limitAt,
                    foot = if (editing) limit?.let { "Limit ${reading.text(it)}" } ?: "No limit" else null, footLit = editing && limit != null,
                    low = lowest?.takeIf { !editing && !unsupported }?.let { "\u2193$it" }, high = highest?.takeIf { !editing && !unsupported }?.let { "\u2191$it" },
                ), (w - size) / 2f, (h - size) / 2f, size)
            }
            skin.atomic -> meterTile(canvas, w, h, v, f, hot)
            listed -> listTile(canvas, w, h, v, f, hot)
            else -> tile(canvas, w, h, v, f, hot)
        }
        canvas.restore()
    }

    /** "Limit 105 °C" or "No limit", while the readings are being chosen. */
    private fun limitLine(canvas: Canvas, x: Float, y: Float, room: Float, align: Paint.Align) {
        val face = if (skin.fieldUnit) skin.mono else skin.ui600
        val ink = if (orange) block() else if (skin.fieldUnit) (if (limit != null) skin.ink else skin.dim) else if (limit != null) skin.accentText else skin.muted
        skin.text(canvas, limitText, x, y, skin.fitSize(limitText, LIMIT_LINE, face, room), ink, face, align)
    }

    private fun drawEdit(canvas: Canvas, w: Float, h: Float) {
        line.color = skin.accent; line.strokeWidth = 2f
        line.pathEffect = if (picked) null else DASHES
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 8f, 8f, line)
        line.pathEffect = null
        fill.shader = null; fill.color = skin.accent
        // In the corner the name isn't in.
        val x = if (!roundGauge && skin.atomic) 14f else w - 14f
        canvas.drawCircle(x, 14f, 11f, fill)
        pencil.setBounds((x - 7f).roundToInt(), 7, (x + 7f).roundToInt(), 21)
        pencil.draw(canvas)
    }

    /** The panel behind the reading, in the style's own shape. */
    private fun panel(canvas: Canvas, w: Float, h: Float, hot: Boolean) {
        fill.shader = null
        fun box(colour: Int, r: Float) { fill.color = colour; canvas.drawRoundRect(0f, 0f, w, h, r, r, fill) }
        // Styles without a panel stand on one while they flash.
        if (skin.alarm && !framed) { fill.color = skin.panel; redShape(canvas, w, h, fill); return }
        fun edge(colour: Int, r: Float, t: Float) { line.color = colour; line.strokeWidth = t; canvas.drawRoundRect(t / 2, t / 2, w - t / 2, h - t / 2, r, r, line) }
        when (skin.layout) {
            DashLayout.LIVERY -> {
                val o = skewOffset(skin.skew / 2, h)
                liveryPath(w, h)
                fill.color = skin.panel; canvas.drawPath(path, fill)
                // The stripe covers the red panel's own edge.
                val out = if (skin.alarm) 0.75f else 0f
                path.reset(); path.moveTo(o - out, 0f); path.lineTo(o + 6f, 0f); path.lineTo(6f, h); path.lineTo(-out, h); path.close()
                fill.color = if (hot) skin.red else skin.s1; canvas.drawPath(path, fill)
            }
            DashLayout.TELEMETRY -> {
                box(skin.panel, 2f); edge(skin.outline, 2f, 1f)
                fill.color = if (hot) skin.red else skin.onPanel(Channels.forKey(reading.key, skin.s1)); canvas.drawRect(0f, 0f, 4f, h, fill)
            }
            DashLayout.COCKPIT -> { box(skin.panel, 16f); edge(skin.outline, 16f, 1f) }
            DashLayout.CYBERPUNK -> {
                cutPath(w, h)
                fill.color = skin.panel; canvas.drawPath(path, fill)
                line.color = skin.outline; line.strokeWidth = 1f; canvas.drawPath(path, line)
                fill.color = if (hot) skin.red else skin.s2; canvas.drawRect(0f, 0f, 34f, 2f, fill)
            }
            DashLayout.RETRO -> { box(skin.panel, 6f); edge(skin.outline, 6f, 1f) }
            DashLayout.RALLY -> if (skin.alarm) box(skin.panel, 6f) else if (orange) box(if (hot) skin.red else skin.s1, 6f) else { box(skin.bg, 6f); edge(if (hot) skin.red else skin.s2, 6f, 3f) }
            DashLayout.HAIRLINE -> { fill.color = skin.outline; canvas.drawRect(0f, 0f, w, 1f, fill) }
            DashLayout.ATOMIC -> { box(skin.panel, 12f); edge(skin.outline, 12f, 2f) }
            else -> Unit
        }
    }

    /** Whether the unit beside the number leaves it too little room in a tile of [w] by [h]. */
    fun crowded(w: Float, h: Float): Boolean {
        if (!small || roundGauge || listed || skin.atomic || skin.fieldUnit || skin.layout == DashLayout.RETRO) return false
        val room = w - padLeft(h) - padRight(h) - statsRoom() - unitW(UNIT_SMALL, skin.ui500)
        return skin.fitSize(reading.widest, 40f, numberFace, room) < CROWDED
    }

    /** The biggest the number may be in a tile of [w] by [h], before it's evened out with the others: [wanted] is what the tile has the height for. */
    private fun wanted(w: Float, h: Float): Float = when {
        // While choosing, the limit's line needs room under it.
        skin.atomic -> if (beside) minOf(if (kind == FullDash.Layout.WALL) 24f else 20f, if (editing || statsUnder) (h - nameSize - LIMIT_LINE - if (meterless(w)) 30f else 20f) / 0.75f else 99f).coerceAtLeast(14f) else if (oneLine(w - statsRoom())) 24f else 20f
        listed -> if (small) 21f else minOf(h * if (statsUnder) 0.3f else 0.34f, 28f)
        else -> when (skin.layout) {
            DashLayout.LIVERY -> minOf(h * 0.44f, w * 0.23f, 50f)
            DashLayout.TELEMETRY -> minOf(h * 0.52f, w * 0.34f, 64f)
            DashLayout.CYBERPUNK -> minOf(h * 0.42f, w * 0.23f, 46f)
            DashLayout.RETRO -> minOf(h * 0.38f, w * 0.18f, 42f)
            DashLayout.RALLY -> minOf(h * 0.44f, w * 0.22f, 50f)
            DashLayout.FIELD, DashLayout.FIELD2 -> if (kind == FullDash.Layout.SPEED) 30f else if (small) 26f else minOf(h * 0.42f, w * 0.26f, 46f)
            else -> minOf(h * 0.44f, w * 0.27f, 54f)
        }.let { size ->
            if (statsUnder) minOf(size, (h - nameSize * 1.12f - 3 * lineGap(h) - barHeight(h) - STATS_LINE - if (skin.layout == DashLayout.RALLY) 11.8f else 6.8f) / if (skin.layout == DashLayout.RETRO) 1.04f else 0.86f)
            else if (editing && h < 72f) size * 0.84f else size // room for the limit in a low tile
        }
    }

    /**
     * The number's size in a tile of [w] by [h], and the least that may hold the other tiles' numbers
     * down to it: one very long number shrinks alone. Null for a round gauge.
     */
    fun numberFit(w: Float, h: Float): Pair<Float, Float>? {
        if (roundGauge) return null
        val want = wanted(w, h)
        val fit = when {
            skin.atomic -> meterFit(want, meterRoom(w))
            listed -> skin.fitSize("${reading.widest} ${reading.unit}", want, skin.mono, listRoom(w))
            else -> {
                val unit = if (unitLow && !editing || reading.unit.isEmpty()) 0f else skin.width(reading.unit, unitSize(want, h), unitFace) + 5f
                val room = w - padLeft(h) - padRight(h) - statsRoom() - unit
                if (skin.layout == DashLayout.RETRO) skin.lcdFit(reading.cells, reading.decimals, want, room) else skin.fitSize(reading.widest, want, numberFace, room)
            }
        }
        return fit to minOf(20f, want * 0.7f)
    }

    private fun lineGap(h: Float) = minOf(8f, h * 0.05f)
    private fun barHeight(h: Float) = when (skin.layout) {
        DashLayout.HAIRLINE -> 2f
        DashLayout.CYBERPUNK, DashLayout.RETRO -> 7f
        DashLayout.FIELD, DashLayout.FIELD2 -> (h * 0.1f).coerceIn(7f, 11f)
        else -> 4f
    }

    private val unitFace get() = if (skin.fieldUnit) skin.mono else skin.ui500
    private fun unitSize(want: Float, h: Float) = if (skin.fieldUnit) maxOf(14f, want * 0.5f) else if (small) UNIT_SMALL else (h * 0.14f).coerceIn(12f, 15f)

    /** Mk II's readings list: the most of the line the number may take. */
    private fun listRoom(w: Float) = (w - 8f - statsRoom()) * 0.7f

    /** A panel meter's number and unit on one line. The unit is a little smaller. */
    private fun meterFit(want: Float, room: Float, number: String = reading.widest): Float =
        minOf(want, (room - UNIT_GAP) / ((skin.width(number, 100f, skin.mono) + skin.width(reading.unit, 100f * UNIT_SHARE, skin.mono)) / 100f))

    /** The room for that line in a tile [w] wide. */
    private fun meterRoom(w: Float): Float = when {
        beside -> (w - 6f - (6f + meterW(w) + 8f)).let { if (editing || statsUnder) it else it - sidesW(it) - 6f }
        oneLine(w - statsRoom()) -> (w - statsRoom() - 24f) * 0.62f
        else -> w - statsRoom() - 16f
    }

    /** The lowest and highest beside a panel meter's number, with arrows for words: their size and width, in [room]. */
    private fun sideSize(room: Float) = minOf(12f, skin.fitSize("\u2191${reading.widest}", 12f, skin.ui600, room * 0.45f))
    private fun sidesW(room: Float) = skin.width("\u2191${reading.widest}", sideSize(room), skin.ui600)

    private val numberFace get() = if (skin.layout == DashLayout.COCKPIT) skin.ui500 else skin.numbers
    private fun unitW(size: Float, face: android.graphics.Typeface) = if (unsupported || reading.unit.isEmpty()) 0f else skin.width(reading.unit, size, face) + 5f

    /** The name, the number with its unit, and a level bar, one under the other. */
    private fun tile(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        panel(canvas, w, h, hot)
        val edgeRight = w - padRight(h)
        stats(canvas, edgeRight, h)
        val left = padLeft(h); val right = edgeRight - statsRoom(); val room = right - left
        val retro = skin.layout == DashLayout.RETRO
        val want = minOf(wanted(w, h), numberMost)
        // While the readings are being chosen, the limit is written where the bar is.
        val barH = if (editing) LIMIT_LINE * 0.86f else barHeight(h)
        val gap = lineGap(h)
        val more = if (statsUnder) gap + STATS_LINE else 0f
        // Three lines, centred. A line of lettering is as tall as its capitals plus a little air.
        // Retro digital's segments fill their whole height, so they need more.
        val nameH = nameSize * 1.12f; val numH = want * if (retro) 1.04f else 0.86f
        val total = nameH + gap + numH + gap + barH + 1f
        // The arrows reach a little under their line.
        val top = (h - total - more) / 2f - if (statsUnder) 1.7f else 0f
        val face = numberFace
        val onBlock = block()
        val nameInk = if (orange) onBlock else skin.nameInk
        val flag = if (hot && skin.layout == DashLayout.FIELD) " HIGH" else ""
        val flagW = if (flag.isEmpty()) 0f else skin.width(flag, nameSize, skin.names)
        val nameY = top + nameH * 0.86f
        drawName(canvas, left, nameY, room - flagW, nameInk)
        // On the amber screen the danger orange alone is too close to the normal ink to tell apart.
        if (flag.isNotEmpty()) skin.text(canvas, flag, left + minOf(room - flagW, skin.width(name(), nameSize, skin.names, spacing)), nameY, nameSize, skin.red, skin.names)

        val numY = top + nameH + gap + numH * if (retro) 0.98f else 0.92f
        val ink = if (unsupported) (if (orange) onBlock else skin.muted) else if (orange) onBlock else if (hot) skin.hotInk else skin.numberInk
        val unitInk = if (orange) onBlock else if (hot && skin.fieldUnit) skin.red else skin.unitInk
        val unitFace = unitFace; val unitSize = unitSize(want, h)
        val low = unitLow && !editing
        val unitW = if (low) 0f else unitW(unitSize, unitFace)
        if (retro) {
            if (unsupported) skin.text(canvas, "N/A", left, numY, want * 0.9f, skin.muted, skin.ui600)
            else {
                val s = v?.let { reading.brief(it) }
                val cells = maxOf(reading.cells, s?.count { it != '.' } ?: 0)
                val size = skin.lcdFit(cells, reading.decimals, want, room - unitW)
                val nw = skin.lcdNumber(canvas, s, cells, reading.decimals, left, numY, size, if (hot) skin.red else skin.s1, Paint.Align.LEFT)
                skin.text(canvas, reading.unit, left + nw + 5f, numY, unitSize, unitInk)
            }
        } else {
            var size = skin.fitSize(reading.widest, want, face, room - unitW)
            val s = if (unsupported) "N/A" else v?.let { reading.brief(it) } ?: if (skin.fieldUnit) "--" else "—"
            size = skin.fitSize(s, size, face, room - unitW) // a number past the end of its scale
            val nw = skin.width(s, size, face)
            if (skin.fieldUnit && !unsupported) skin.glowText(canvas, s, left, numY, size, ink, face, Paint.Align.LEFT) else skin.text(canvas, s, left, numY, size, ink, face)
            if (unitW > 0f) skin.text(canvas, reading.unit, left + nw + 5f, numY, unitSize, unitInk, unitFace)
        }
        if (editing) limitLine(canvas, left, top + total - 1f, room, Paint.Align.LEFT)
        else {
            val end = if (low) right - unitW(unitSize, unitFace) else right
            bar(canvas, left, end, top + total - barH, barH, f, hot)
            if (end < right) skin.text(canvas, reading.unit, right, if (statsUnder) top + total else top + total - barH / 2f + unitSize * 0.36f, unitSize, unitInk, unitFace, Paint.Align.RIGHT)
        }
        if (statsUnder) statsLine(canvas, left, top + total + more - 2f, room)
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
                fill.color = if (orange) ColorUtils.setAlphaComponent(block(), 70) else skin.track; canvas.drawRect(l, y, r, y + barH, fill)
                fill.color = if (orange) block() else if (hot) skin.red else if (skin.atomic) skin.s1 else skin.fg; canvas.drawRect(l, y, l + (r - l) * f, y + barH, fill)
            }
        }
        // The limit, as a line across the bar.
        val at = limitAt?.takeIf { !unsupported } ?: return
        val x = (l + (r - l) * at).coerceIn(l + 2f, r - 2f)
        // Clear of the lowest and highest where they stand under it.
        val down = if (statsUnder) 4f else 0f; val up = if (statsUnder && skin.layout == DashLayout.RETRO) -1f else 0f
        fill.color = if (orange && !skin.alarm) (if (hot) skin.red else skin.s1) else skin.under; canvas.drawRect(x - 3.5f, y - 4f - up, x + 3.5f, y + barH + 5.5f - down, fill)
        fill.color = if (orange) block() else skin.red; canvas.drawRect(x - 2f, y - 3f - up, x + 2f, y + barH + 4.5f - down, fill)
    }

    /** Atomic gauges: a cream panel meter with the name and number under it, or beside it. */
    private fun meterTile(canvas: Canvas, full: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        panel(canvas, full, h, hot)
        if (!beside) stats(canvas, full - 9f, h)
        val w = if (beside) full else full - statsRoom()
        val mark = if (editing || unsupported) null else limitAt
        val s = if (unsupported) "N/A" else v?.let { reading.brief(it) } ?: "--"
        val unit = if (unsupported) "" else reading.unit
        val number = minOf(meterFit(minOf(wanted(full, h), numberMost), meterRoom(full)), meterFit(99f, meterRoom(full), s))
        val numberW = skin.width(s, number, skin.mono)
        val lineW = numberW + if (unit.isEmpty()) 0f else UNIT_GAP + skin.width(unit, number * UNIT_SHARE, skin.mono)
        val ink = if (unsupported) skin.muted else if (hot) skin.hotInk else skin.s1
        val needle = if (unsupported || v == null) null else f
        val warn = reading.warn?.let { (it - reading.min) / (reading.max - reading.min) }
        val ends = skin.ends(reading.key, reading.min, reading.max, reading.unit)
        val pad = 6f
        fun line(x: Float, y: Float) {
            skin.text(canvas, s, x, y, number, ink, skin.mono)
            if (unit.isNotEmpty()) skin.text(canvas, unit, x + numberW + UNIT_GAP, y, number * UNIT_SHARE, ink, skin.mono)
        }
        if (beside) {
            val mr = pad + meterW(full)
            val flat = meterless(full)
            if (!flat) skin.meter(canvas, pad, pad, mr, h - pad, ends, needle, warn, 14f, mark)
            val x = mr + 8f; val room = w - pad - x - if (flat) 8f else 0f
            // The name needs the whole width here, so the highest and lowest go beside the number, with arrows for words.
            val sides = if (editing || statsUnder || unsupported) emptyList() else listOfNotNull(highest?.let { "\u2191$it" }, lowest?.let { "\u2193$it" })
            val sideSize = sideSize(room)
            val more = if (flat) LIMIT_LINE + 9f else if (editing || statsUnder) LIMIT_LINE + 4f else 0f
            val total = nameSize + 6f + minOf(wanted(full, h), numberMost) * 0.75f + more
            val top = (h - total) / 2f - if (flat) 1.7f else 0f
            drawName(canvas, x, top + nameSize * 0.85f, room, skin.muted)
            val under = top + nameSize + 6f; val tall = total - more - nameSize - 6f
            line(x, top + total - more)
            if (flat) bar(canvas, x, x + room, top + total - more + 6f, 4f, f, hot)
            sides.forEachIndexed { i, t -> skin.text(canvas, t, w - pad - 2f, under + tall / 2f + (if (i == 0) -1f else 11.5f), sideSize, skin.fg, skin.ui600, Paint.Align.RIGHT) }
            if (editing) limitLine(canvas, x, top + total, room, Paint.Align.LEFT) else if (statsUnder) statsLine(canvas, x, top + total, room)
        } else if (oneLine(w)) {
            // Name on the left and number on the right of one line.
            val foot = 32f
            skin.meter(canvas, pad, pad, w - pad, h - foot, ends, needle, warn, limit = mark)
            val y = h - foot / 2f + 5f
            line(w - 12f - lineW, y + 2f)
            drawName(canvas, 12f, y, w - 24f - lineW - 8f, skin.muted)
        } else {
            val foot = 42f
            skin.meter(canvas, pad, pad, w - pad, h - foot, ends, needle, warn, 14f, mark)
            drawName(canvas, w / 2f, h - 26f, w - 16f, skin.muted, Paint.Align.CENTER)
            line((w - lineW) / 2f, h - 8f)
        }
    }

    /** Field unit Mk II: name and status, then the level bar and the number, as in its readings list. */
    private fun listTile(canvas: Canvas, w: Float, h: Float, v: Float?, f: Float, hot: Boolean) {
        panel(canvas, w, h, hot)
        stats(canvas, w - 4f, h)
        val left = 4f; val right = w - 4f - statsRoom()
        val ink = if (unsupported) skin.dim else if (hot) skin.red else skin.ink
        val want = minOf(wanted(w, h), numberMost)
        val gap = minOf(9f, h * 0.08f)
        val total = nameSize * 0.8f + gap + want * 0.72f
        val more = if (statsUnder) gap + LIMIT_LINE else 0f
        val top = (h - total - more) / 2f
        val nameY = top + nameSize * 0.8f; val numY = top + total
        val status = if (unsupported || reading.warn == null || v == null) "" else if (hot || over) "HIGH" else "OK"
        val statusW = if (status.isEmpty()) 0f else skin.width(status, 13f, skin.mono) + 8f
        drawName(canvas, left, nameY, right - left - statusW, if (hot) skin.red else skin.ink)
        if (status.isNotEmpty() && !editing) skin.text(canvas, status, right, nameY, 13f, if (hot) skin.red else skin.dim, skin.mono, Paint.Align.RIGHT)
        val most = listRoom(w)
        val s = if (unsupported) "N/A" else "${v?.let { reading.brief(it) } ?: "--"} ${reading.unit}"
        val wide = "${reading.widest} ${reading.unit}"
        val size = minOf(skin.fitSize(wide, want, skin.mono, most), skin.fitSize(s, want, skin.mono, most))
        skin.glowText(canvas, s, right, numY, size, ink, skin.mono, Paint.Align.RIGHT)
        val barH = (h * 0.1f).coerceIn(7f, 11f)
        // The bar keeps its length while the number changes width.
        val barEnd = right - maxOf(skin.width(wide, size, skin.mono), skin.width(s, size, skin.mono)) - 10f
        if (editing) limitLine(canvas, left, numY, barEnd - left, Paint.Align.LEFT)
        else if (barEnd > left + LEAST_BAR) bar(canvas, left, barEnd, numY - want * 0.33f - barH / 2f, barH, f, hot)
        if (statsUnder) statsLine(canvas, left, numY + more - 2f, right - left)
    }

    private companion object {
        /** Names never go below this (11 is the app's smallest text). */
        const val MIN_NAME = 11f
        /** Room left inside the dashed outline where the style has no panel. */
        const val INSET = 7f
        /** The lowest and highest: their size, their words' size, the most width they take, and how tall the four lines are. */
        const val STAT = 16f
        const val STAT_NAME = 12f
        const val STAT_MOST = 46f
        const val STAT_H = 54f
        /** A panel meter's unit beside its number: how big it is, and the gap. */
        const val UNIT_SHARE = 0.75f
        const val UNIT_GAP = 5f
        /** Below this the unit gives up its place beside the number. */
        const val CROWDED = 20f
        const val UNIT_SMALL = 12f
        /** Mk II's level bar isn't drawn shorter than this. */
        const val LEAST_BAR = 24f
        /** "↓60 ↑105". */
        const val STATS_LINE = 11f
        /** "Limit 105 °C". */
        const val LIMIT_LINE = 13f
        /** How red a light look's reading is when its letters turn white. */
        private const val WHITE_FROM = 0.6f
        private val MULTIPLY = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        private val SCREEN = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        /** How far the flash's red reaches past the sides of a reading that has no panel. */
        const val OUT = 8f
        val DASHES = DashPathEffect(floatArrayOf(7f, 5f), 0f)
    }
}

/**
 * The flash of a reading over its limit: a fade in and out every 0.8 seconds, so well under the three
 * flashes a second that accessibility guidance allows. Every reading goes by the same clock, so
 * several over at once flash together. With the phone's animations turned off it stays solid red.
 */
internal object AlarmFlash {
    private const val PERIOD_MS = 800L

    /** Whether it's fading, so it has to be drawn again for every frame. */
    val moves: Boolean get() = ValueAnimator.areAnimatorsEnabled()

    /** How much of the red shows [now], 0 to 1. */
    fun level(now: Long = SystemClock.uptimeMillis()): Float {
        if (!moves) return 1f
        val t = (now % PERIOD_MS) / PERIOD_MS.toFloat()
        val up = (minOf(t, 1f - t) / 0.45f).coerceAtMost(1f)
        return up * up * (3f - 2f * up)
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
