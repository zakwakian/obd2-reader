package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.View
import android.widget.Button
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import java.util.Locale
import kotlin.math.roundToInt

private fun View.dp(v: Float) = v * resources.displayMetrics.density

/** Formats a reading, or a dash when there isn't one. */
/** [s] in its short form, or shortened with "…", so it fits in [avail] pixels. */
internal fun fitText(paint: Paint, s: String, avail: Float): String {
    if (avail <= 0f || paint.measureText(s) <= avail) return s
    var t = shortName(s)
    if (paint.measureText(t) <= avail) return t
    while (t.length > 1 && paint.measureText(t.trimEnd() + "…") > avail) t = t.dropLast(1)
    return t.trimEnd() + "…"
}

/** The one long name with a shorter way to write it, for where it doesn't fit: "ACCEL. PEDAL". */
internal fun shortName(s: String): String = when {
    s.equals("Accelerator pedal", ignoreCase = true) -> if (s == s.uppercase(Locale.getDefault())) "ACCEL. PEDAL" else "Accel. pedal"
    else -> s
}

/**
 * Draws a readout's name [s] so that it fits in [avail] pixels: its letter spacing closes up first, then
 * it's written smaller (to 80%), then in its short form, and only then is it cut with "…". [paint]'s size
 * and spacing are the same again after. A little room is left over: text drawn at exactly the width can measure wider.
 */
internal fun drawName(canvas: Canvas, paint: Paint, s: String, avail: Float, x: Float, y: Float) {
    if (avail <= 0f || paint.measureText(s) <= avail) { canvas.drawText(s, x, y, paint); return }
    val size = paint.textSize; val spacing = paint.letterSpacing
    val room = avail * 0.98f
    val loose = paint.measureText(s)
    paint.letterSpacing = minOf(spacing, 0.04f)
    val tight = paint.measureText(s)
    // Only as close as it has to be, so it looks like the names beside it.
    if (tight <= room) paint.letterSpacing += (spacing - paint.letterSpacing) * (room - tight) / (loose - tight)
    else paint.textSize = size * maxOf(room / tight, 0.8f)
    val short = shortName(s)
    if (paint.measureText(s) <= avail || short == s) canvas.drawText(fitText(paint, s, avail), x, y, paint)
    else { paint.textSize = size; paint.letterSpacing = spacing; drawName(canvas, paint, short, avail, x, y) }
    paint.textSize = size; paint.letterSpacing = spacing
}

/** Whether a scale from [min] to [max] needs a decimal at its ends: in bar, where 1.5 would else be written 2. */
internal fun tenths(unit: String, min: Float, max: Float): Boolean = unit == "bar" && listOf(min, max).any { kotlin.math.abs(it - Math.round(it)) >= 0.05f }

internal fun fmt(value: Double?, decimals: Int): String =
    value?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: "—"

/**
 * A panel: the style's surface colour, with a hairline round it on the outlined layouts. Race telemetry
 * is outlined too: its panels are only about 1.06:1 against its near-black page, so without the line
 * the Diagnostics rows and sheets' tiles looked like text with no background at all.
 */
fun Context.panelBackground(stroke: Boolean = dashLayout().let { it == DashLayout.COCKPIT || it == DashLayout.CYBERPUNK || it == DashLayout.RETRO || it == DashLayout.HAIRLINE || it == DashLayout.TELEMETRY || it == DashLayout.ATOMIC || it == DashLayout.FIELD || it == DashLayout.FIELD2 }): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = themeDimen(R.attr.obdCardRadius)
        setColor(themeColor(R.attr.obdSurface))
        if (stroke) setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1), themeColor(R.attr.obdOutline))
    }

/** A livery decal: an angled panel with a stripe down its leading edge, a label and a big number. */
class DecalView(
    context: Context,
    label: String,
    private val unit: String,
    private val min: Double,
    private val max: Double,
    private val warnAbove: Double?,
    private val decimals: Int,
    private val wide: Boolean,
) : View(context), LimitReadout {

    /** Its name; the car's own for a stand-in reading ("Accelerator pedal" for throttle). */
    var label: String = label
        set(v) { if (field != v) { contentDescription = contentDescription?.toString()?.replaceFirst(field, v); field = v; invalidate() } }
    override val marks = LimitMarks(this, decimals)

    private var value: Double? = null
    private val smooth = SmoothValue(tauMs = 120f, settle = 0.4f * Math.pow(10.0, -decimals.toDouble()).toFloat())
    private val skew = context.skewDegrees()
    private val radius = context.themeDimen(R.attr.obdCardRadius)
    private val surface0 = context.themeColor(R.attr.obdSurface)
    private val surface get() = marks.ground(surface0)
    private val stripe0 = context.themeColor(R.attr.obdStripe1)
    private val stripe get() = marks.ink(stripe0)
    private val danger0 = context.themeColor(R.attr.obdDanger)
    private val danger get() = marks.ink(danger0)
    private val text0 = context.themeColor(R.attr.obdTextPrimary)
    private val text get() = marks.ink(text0)
    private val muted0 = context.themeColor(R.attr.obdTextSecondary)
    private val muted get() = marks.ink(muted0)
    private val track0 = context.themeColor(R.attr.obdTrack)
    private val track get() = marks.track(track0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(500); textSize = dp(13f) }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = context.displayTypeface(); textSize = dp(if (wide) 54f else 32f); fontFeatureSettings = "tnum"
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(500); textSize = dp(13f) }
    private val rangePaint = LimitMarks.rangePaint(context)
    private val path = Path()
    private val stripePath = Path()
    private val rect = RectF()

    init {
        contentDescription = label
    }

    private var unsupported = false

    /** Shown instead of the name (the battery's charging status, say). */
    var labelOverride: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The drive's top speed, shown in the corner of the wide speed decal. */
    var top: Double? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    fun setValue(v: Double?) {
        unsupported = false
        value = v
        marks.note(v)
        smooth.set(v?.toFloat())
        if (!isShown) smooth.snap()
        contentDescription = if (v == null) label else marks.spoken("$label ${fmt(v, decimals)} $unit")
        invalidate()
    }

    /** The car doesn't report this reading: shows "N/A" rather than a dash that looks like it's still loading, or a made-up number. */
    fun setUnsupported() {
        unsupported = true
        marks.note(null)
        contentDescription = "$label not reported by this car"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(if (wide) 104f else if (marks.rangeLine) 92f + LimitMarks.LINE else 92f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val flashing = marks.begin()
        labelPaint.color = muted; unitPaint.color = muted
        val h = height.toFloat()
        val o = skewOffset(skew, h)
        rect.set(0f, 0f, width.toFloat(), h)
        path.panel(rect, skew, radius)
        canvas.save()
        canvas.clipPath(path)
        paint.color = surface
        canvas.drawPath(path, paint)
        val hot = value != null && warnAbove != null && value!! >= warnAbove
        // The leading-edge stripe follows the lean of the panel.
        paint.color = if (hot) danger else stripe
        stripePath.reset()
        stripePath.moveTo(o, 0f); stripePath.lineTo(o + dp(6f), 0f); stripePath.lineTo(dp(6f), h); stripePath.lineTo(0f, h); stripePath.close()
        canvas.drawPath(stripePath, paint)
        canvas.restore()

        val moving = smooth.step()
        val shownValue = value?.let { smooth.shown.toDouble() }
        val x = o * 0.55f + dp(20f)
        canvas.drawText(fitText(labelPaint, labelOverride ?: label, width - x - dp(20f)), x, dp(26f), labelPaint)
        top?.takeIf { wide }?.let {
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("Top ${it.roundToInt()} $unit", width - dp(20f), dp(26f), labelPaint)
            labelPaint.textAlign = Paint.Align.LEFT
        }
        val v = if (unsupported) "N/A" else fmt(shownValue, decimals)
        valuePaint.color = if (hot) danger else text
        val baseline = if (wide) h - dp(20f) else dp(64f)
        if (!wide) {
            // A long number (fuel rail pressure, the odometer) shrinks so its unit still fits inside the slanted edge.
            valuePaint.textSize = dp(32f)
            val room = width - o * baseline / h - dp(8f) - (x - o * 0.25f) - (if (unsupported) 0f else unitPaint.measureText(unit) + dp(5f))
            while (valuePaint.measureText(v) > room && valuePaint.textSize > dp(14f)) valuePaint.textSize -= dp(1f)
        }
        canvas.drawText(v, x - o * 0.25f, baseline, valuePaint)
        if (!unsupported) canvas.drawText(unit, x - o * 0.25f + valuePaint.measureText(v) + dp(5f), baseline, unitPaint)
        if (!wide) {
            val y = h - dp(if (marks.rangeLine) 14f + LimitMarks.LINE else 14f)
            val left = x - o * 0.4f
            val right = width - o - dp(14f)
            paint.color = track
            canvas.drawRect(left, y, right, y + dp(4f), paint)
            val f = shownValue?.let { ((it - min) / (max - min)).coerceIn(0.0, 1.0).toFloat() } ?: 0f
            paint.color = text
            canvas.drawRect(left, y, left + (right - left) * f, y + dp(4f), paint)
            marks.tick(canvas, left, right, y, y + dp(4f), min, max, surface0, dp(1f))
            if (marks.rangeLine) marks.drawRange(canvas, left - o * LimitMarks.LINE / 92f, h - dp(9f), right - left, rangePaint, muted0, dp(12f))
        }
        keepAnimating(moving || flashing)
    }
}

/**
 * One row of the live-data list. Livery themes show it as a timing-tower row with an angled tab;
 * the telemetry layout adds a scrolling 30-second trace; the cockpit layout a soft glass row.
 */
class TowerRowView(
    context: Context,
    label: String,
    private val unit: String,
    private val min: Double,
    private val max: Double,
    private val warnAbove: Double?,
    private val decimals: Int,
    channel: Int,
) : View(context), LimitReadout {

    /** Its name; the car's own for a stand-in reading ("Accelerator pedal" for throttle). */
    var label: String = label
        set(v) { if (field != v) { contentDescription = contentDescription?.toString()?.replaceFirst(field, v); field = v; invalidate() } }
    override val marks = LimitMarks(this, decimals)

    private val layout = context.dashLayout()
    private val channel0 = channel
    private val channel get() = marks.ink(channel0)
    private var value: Double? = null
    private val smooth = SmoothValue(tauMs = 120f, settle = 0.4f * Math.pow(10.0, -decimals.toDouble()).toFloat())
    private var unsupported = false

    /** Shown instead of the name (the battery's charging status, say). */
    var labelOverride: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val history = ArrayDeque<Double>()
    private var lastPushMs = 0L
    private val skew = context.skewDegrees()
    private val radius = context.themeDimen(R.attr.obdCardRadius)
    private val surface0 = context.themeColor(R.attr.obdSurface)
    private val surface get() = marks.ground(surface0)
    private val outline0 = context.themeColor(R.attr.obdOutline)
    private val outline get() = marks.ground(outline0)
    private val stripe0 = context.themeColor(R.attr.obdStripe1)
    private val stripe get() = marks.ink(stripe0)
    private val stripe20 = context.themeColor(R.attr.obdStripe2)
    private val stripe2 get() = marks.ink(stripe20)
    private val danger0 = context.themeColor(R.attr.obdDanger)
    private val danger get() = marks.ink(danger0)
    private val text0 = context.themeColor(R.attr.obdTextPrimary)
    private val text get() = marks.ink(text0)
    private val muted0 = context.themeColor(R.attr.obdTextSecondary)
    private val muted get() = marks.ink(muted0)
    private val track0 = context.themeColor(R.attr.obdTrack)
    private val track get() = marks.track(track0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1.6f); strokeJoin = Paint.Join.ROUND }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = context.uiTypeface(if (layout == DashLayout.HAIRLINE) 400 else 500); textSize = dp(if (layout == DashLayout.HAIRLINE) 15f else 14f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (layout == DashLayout.HAIRLINE) context.uiTypeface(400) else context.displayTypeface()
        textSize = dp(if (layout == DashLayout.TELEMETRY) 22f else if (layout == DashLayout.HAIRLINE) 16f else 21f)
        fontFeatureSettings = "tnum"; textAlign = Paint.Align.RIGHT
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(500); textSize = dp(12f); textAlign = Paint.Align.RIGHT }
    private val rangePaint = LimitMarks.rangePaint(context).apply { textAlign = Paint.Align.RIGHT }
    private val rect = RectF()
    private val path = Path()
    private val trace = Path()
    private val dashes = android.graphics.DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)

    init {
        contentDescription = label
    }

    fun setValue(v: Double?) {
        unsupported = false
        value = v
        marks.note(v)
        smooth.set(v?.toFloat())
        if (!isShown) smooth.snap()
        if (v == null) history.clear() else {
            // One trace point every 320 ms however fast readings arrive, so the trace always spans 30 seconds.
            val now = android.os.SystemClock.uptimeMillis()
            if (history.isEmpty() || now - lastPushMs >= TRACE_STEP_MS) {
                history.addLast(v); lastPushMs = now
            } else {
                history[history.size - 1] = v
            }
            while (history.size > HISTORY) history.removeFirst()
        }
        contentDescription = if (v == null) label else marks.spoken("$label ${fmt(v, decimals)} $unit")
        invalidate()
    }

    fun setUnsupported() {
        unsupported = true
        marks.note(null)
        invalidate()
    }

    /** Fills the little trace from points kept outside the screen (oldest first, [TRACE_STEP_MS] apart, ending now). */
    fun seedTrace(points: List<Double>) {
        history.clear()
        points.takeLast(HISTORY).forEach { history.addLast(it) }
        lastPushMs = android.os.SystemClock.uptimeMillis()
        invalidate()
    }

    /** Hairline's red is a little wider than its row: nothing around the row may cut it off. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (layout != DashLayout.HAIRLINE) return
        var p = parent as? android.view.ViewGroup
        while (p != null && p !is android.widget.ScrollView && p !is androidx.core.widget.NestedScrollView) {
            p.clipChildren = false; p.clipToPadding = false
            p = p.parent as? android.view.ViewGroup
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(if (layout == DashLayout.TELEMETRY) 74f else 58f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val flashing = marks.begin()
        labelPaint.color = if (layout == DashLayout.HAIRLINE) muted else text; unitPaint.color = muted
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        paint.shader = null
        paint.style = Paint.Style.FILL
        // Hairline: no panel at all, just a hairline under each row, like a list.
        if (layout != DashLayout.HAIRLINE) {
            paint.color = surface
            canvas.drawRoundRect(rect, radius, radius, paint)
        } else {
            paint.color = outline
            canvas.drawRect(0f, h - dp(1f), w, h, paint)
            // Over its limit it does get one, a little wider than the words (within the picture, on the car's screen).
            if (marks.level > 0f) { paint.color = ColorUtils.setAlphaComponent(LimitMarks.RED, (marks.level * 255f).roundToInt()); val o = if (marks.steady) 0f else dp(OUT); canvas.drawRoundRect(-o, 0f, w + o, h, dp(4f), dp(4f), paint) }
        }
        if (layout == DashLayout.COCKPIT || layout == DashLayout.CYBERPUNK || layout == DashLayout.RETRO || layout == DashLayout.ATOMIC || layout == DashLayout.FIELD || layout == DashLayout.FIELD2) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f); paint.color = outline
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
        val hot = value != null && warnAbove != null && value!! >= warnAbove
        val tabW: Float
        when (layout) {
            DashLayout.LIVERY -> {
                tabW = dp(12f)
                rect.set(-dp(4f), 0f, tabW, h)
                path.panel(rect, skew, 0f)
                paint.color = if (hot) danger else stripe
                canvas.save(); canvas.clipRect(0f, 0f, w, h); canvas.drawPath(path, paint); canvas.restore()
            }
            DashLayout.TELEMETRY -> {
                tabW = dp(3f)
                paint.color = if (hot) danger else channel
                canvas.drawRect(0f, 0f, tabW, h, paint)
            }
            DashLayout.COCKPIT -> tabW = 0f
            DashLayout.HAIRLINE -> tabW = -dp(14f)
            DashLayout.RETRO, DashLayout.FIELD, DashLayout.FIELD2 -> {
                tabW = dp(3f)
                paint.color = if (hot) danger else stripe
                canvas.drawRect(0f, 0f, tabW, h, paint)
            }
            DashLayout.ATOMIC -> {
                // A teal lamp at the start of the row.
                tabW = dp(10f)
                paint.color = if (hot) danger else stripe
                canvas.drawCircle(dp(14f), h / 2f - dp(6f), dp(4f), paint)
            }
            DashLayout.RALLY -> {
                tabW = dp(6f)
                paint.color = if (hot) danger else stripe
                canvas.drawRect(0f, 0f, tabW, h, paint)
            }
            DashLayout.CYBERPUNK -> {
                tabW = dp(3f)
                paint.color = if (hot) danger else stripe2
                canvas.drawRect(0f, 0f, tabW, h, paint)
            }
        }
        val x = tabW + dp(14f)
        // Hairline's number ends with its row; on the car's screen it keeps clear of the picture's edge, and of the red's.
        val right = if (layout == DashLayout.HAIRLINE) (if (marks.steady) w - dp(OUT) else w) else w - dp(14f)
        val top = if (layout == DashLayout.TELEMETRY) dp(28f) else if (layout == DashLayout.HAIRLINE) h / 2f + dp(5f) else dp(30f)
        // Room for the label: the row less the unit and a typical number, and the lowest and highest where they fit beside it.
        val numberW = unitPaint.measureText(unit) + valuePaint.measureText("888.8") + dp(12f)
        val words = labelOverride ?: label
        val range = if (marks.rangeLine) marks.range else null
        rangePaint.textSize = dp(12f)
        val rangeRoom = right - x - numberW - labelPaint.measureText(words) - dp(12f)
        val rangeW = range?.let { rangePaint.measureText(it) }?.let { if (it * 0.85f <= rangeRoom) minOf(it, rangeRoom) else 0f } ?: 0f
        val labelRoom = right - x - numberW
        if (rangeW > 0f) marks.drawRange(canvas, right - numberW, top, rangeW, rangePaint, muted0, dp(12f))
        canvas.drawText(fitText(labelPaint, words, labelRoom), x, top, labelPaint)
        val unitW = if (unsupported) 0f else unitPaint.measureText(unit)
        if (!unsupported) canvas.drawText(unit, right, top, unitPaint)
        valuePaint.color = if (hot) danger else text
        val moving = smooth.step()
        val shownValue = value?.let { smooth.shown.toDouble() }
        canvas.drawText(if (unsupported) "N/A" else fmt(shownValue, decimals), right - unitW - dp(4f), top + dp(1f), valuePaint)

        val f = shownValue?.let { ((it - min) / (max - min)).coerceIn(0.0, 1.0).toFloat() } ?: 0f
        when (layout) {
            DashLayout.TELEMETRY -> {
                drawTrace(canvas, x, right, dp(40f), h - dp(8f), if (hot) danger else channel)
                // The limit: a dashed line across the trace.
                marks.at(min, max)?.let {
                    val y = h - dp(8f) - it * (h - dp(48f))
                    line.color = danger; line.pathEffect = dashes; line.strokeWidth = dp(1f)
                    canvas.drawLine(x, y, right, y, line)
                    line.pathEffect = null; line.strokeWidth = dp(1.6f)
                }
            }
            DashLayout.HAIRLINE -> Unit
            else -> {
                val y = h - dp(12f)
                paint.color = track
                canvas.drawRect(x, y, right, y + dp(3f), paint)
                if (layout == DashLayout.COCKPIT || layout == DashLayout.CYBERPUNK) {
                    paint.color = Color.BLACK; paint.shader = LinearGradient(x, 0f, right, 0f, if (layout == DashLayout.CYBERPUNK) stripe2 else stripe, if (layout == DashLayout.CYBERPUNK) stripe else stripe2, Shader.TileMode.CLAMP)
                } else {
                    paint.color = if (hot) danger else muted
                }
                canvas.drawRect(x, y, x + (right - x) * f, y + dp(3f), paint)
                paint.shader = null
                marks.tick(canvas, x, right, y, y + dp(3f), min, max, surface0, dp(1f))
            }
        }
        keepAnimating(moving || flashing)
    }

    private fun drawTrace(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float, color: Int) {
        if (history.size < 2) return
        val dx = (right - left) / (HISTORY - 1)
        val x0 = right - (history.size - 1) * dx
        trace.reset()
        history.forEachIndexed { i, v ->
            val f = ((v - min) / (max - min)).coerceIn(0.0, 1.0).toFloat()
            val px = x0 + i * dx
            val py = bottom - f * (bottom - top)
            if (i == 0) trace.moveTo(px, py) else trace.lineTo(px, py)
        }
        line.color = color
        canvas.drawPath(trace, line)
    }

    companion object {
        /** 30 seconds of trace: one point every [TRACE_STEP_MS]. */
        const val HISTORY = 94
        const val TRACE_STEP_MS = 320L
        /** How far Hairline's red reaches past the words, in dp. */
        private const val OUT = 10f
    }
}

/** A button that matches the theme: an angled decal on liveries, a pill on the cockpit, a square tile on telemetry. */
class SkewButton @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Kind { PRIMARY, OUTLINE, DANGER }

    var text: String = ""
        set(value) { if (value != field) { field = value; contentDescription = value; requestLayout(); invalidate() } }
    var kind = Kind.PRIMARY
        set(value) { if (value != field) { field = value; invalidate() } }
    /** Uses the theme's big display font, for the main Connect button. */
    var display = false
        set(value) { field = value; textPaint.typeface = if (value) context.displayTypeface() else context.uiTypeface(600); invalidate() }
    /** A picture before the words, in the same colour (0 for none). */
    var icon = 0
        set(value) {
            if (value == field) return
            field = value
            iconPicture = if (value == 0) null else context.getDrawable(value)?.mutate()
            requestLayout(); invalidate()
        }
    private var iconPicture: android.graphics.drawable.Drawable? = null
    /** Only the picture, where the words have no room. A screen reader still says them. */
    var iconOnly = false
        set(value) { if (value != field) { field = value; requestLayout(); invalidate() } }
    /** Outline style: the outline in the accent colour, so the button stands out from the one beside it. */
    var accentEdge = false
        set(value) { field = value; invalidate() }
    /** Outline style over other things (the full screen dashboard's controls): what the button is filled with. */
    var fillColour: Int? = null
        set(value) { field = value; invalidate() }

    private val layout = context.dashLayout()
    private val skew = context.skewDegrees()
    private val radius = context.themeDimen(R.attr.obdButtonRadius)
    private val accent = context.themeColor(R.attr.obdAccent)
    private val onAccent = context.themeColor(R.attr.obdOnAccent)
    private val outline = context.themeColor(R.attr.obdOutline)
    private val fg = context.themeColor(R.attr.obdTextPrimary)
    private val danger = context.themeColor(R.attr.obdDanger)
    private val dangerText = context.themeColor(R.attr.obdDangerText)
    private val s1 = context.themeColor(R.attr.obdStripe1)
    private val s2 = context.themeColor(R.attr.obdStripe2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = context.uiTypeface(600); textSize = dp(15f) }
    private val path = Path()
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    fun setTextSizeSp(sp: Float) {
        textPaint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    /** What the picture and the gap after it take beside the words. */
    private fun iconRoom() = if (iconPicture == null) 0f else dp(ICON + ICON_GAP)

    /** How wide the button is with its words. */
    fun wordsWidth(): Int = (textPaint.measureText(text) + iconRoom() + dp(48f)).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // wrap_content (AT_MOST) means "as wide as the label", not "all the space offered": taking
        // it all squeezed the Connect button beside the Demo button to nothing on Android 9 and newer.
        val wanted = if (iconOnly) dp(48f).toInt() else wordsWidth()
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(wanted, MeasureSpec.getSize(widthMeasureSpec))
            else -> wanted
        }
        val h = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(dp(52f).toInt(), MeasureSpec.getSize(heightMeasureSpec))
            else -> dp(52f).toInt()
        }
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val stroke = dp(2f)
        rect.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2)
        val r = if (layout == DashLayout.COCKPIT || layout == DashLayout.HAIRLINE || layout == DashLayout.ATOMIC) h / 2 else radius
        path.panel(rect, skew, r)
        paint.shader = null
        if (kind == Kind.PRIMARY && layout == DashLayout.HAIRLINE) {
            // Hairline: even the main button is just a fine outline.
            paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f); paint.color = fg
            canvas.drawPath(path, paint)
            textPaint.color = fg
        } else if (kind == Kind.PRIMARY) {
            paint.style = Paint.Style.FILL
            if (layout == DashLayout.COCKPIT) {
                // Opaque first: a gradient is drawn at the paint's own alpha, which the pressed
                // shading or the outline style left low, so the button stayed faded.
                paint.color = Color.BLACK
                paint.shader = LinearGradient(0f, 0f, w, 0f, s1, s2, Shader.TileMode.CLAMP)
            } else paint.color = accent
            canvas.drawPath(path, paint)
            paint.shader = null
            textPaint.color = onAccent
        } else {
            fillColour?.let { paint.style = Paint.Style.FILL; paint.color = it; canvas.drawPath(path, paint) }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.color = if (accentEdge) accent else outline
            canvas.drawPath(path, paint)
            textPaint.color = if (kind == Kind.DANGER) dangerText else fg
        }
        if (isPressed) {
            paint.style = Paint.Style.FILL
            paint.color = ColorUtils.setAlphaComponent(if (kind == Kind.PRIMARY) onAccent else fg, 36)
            canvas.drawPath(path, paint)
        }
        if (iconOnly) {
            iconPicture?.let { pic ->
                val side = dp(ICON).toInt(); val left = (width - side) / 2; val top = (height - side) / 2
                pic.setTint(textPaint.color); pic.setBounds(left, top, left + side, top + side); pic.draw(canvas)
            }
            return
        }
        // A long word in a narrow button (Disconnect beside Full screen) is written smaller rather than cut short.
        val size = textPaint.textSize
        val room = w - skewOffset(skew, h) - dp(16f) - iconRoom()
        val longest = text.split(' ').maxOf { textPaint.measureText(it) }
        if (longest > room) textPaint.textSize = size * (room / longest).coerceIn(0.7f, 1f)
        val fm = textPaint.fontMetrics
        val lines = lines(room)
        val lineH = fm.descent - fm.ascent
        val first = h / 2f - (lines.size - 1) * lineH / 2f - (fm.ascent + fm.descent) / 2f
        val centre = w / 2f + iconRoom() / 2f
        lines.forEachIndexed { i, t -> canvas.drawText(t, centre, first + i * lineH, textPaint) }
        iconPicture?.let { pic ->
            val side = dp(ICON).toInt()
            val left = (centre - (lines.maxOfOrNull { textPaint.measureText(it) } ?: 0f) / 2f - iconRoom()).toInt()
            val top = ((h - side) / 2f).toInt()
            pic.setTint(textPaint.color); pic.setBounds(left, top, left + side, top + side); pic.draw(canvas)
        }
        textPaint.textSize = size
    }

    /**
     * The label as it fits in [avail] pixels: one line if it can, otherwise split into two at the
     * space that balances them best (for narrow buttons side by side), shortened only if even that
     * won't fit.
     */
    private fun lines(avail: Float): List<String> {
        if (textPaint.measureText(text) <= avail || !text.contains(' ')) return listOf(fitText(textPaint, text, avail))
        val spaces = text.indices.filter { text[it] == ' ' }
        val cut = spaces.minByOrNull { i -> maxOf(textPaint.measureText(text, 0, i), textPaint.measureText(text, i + 1, text.length)) }!!
        return listOf(text.substring(0, cut), text.substring(cut + 1)).map { fitText(textPaint, it, avail) }
    }

    private companion object {
        /** The picture's size and the gap after it, in dp. */
        const val ICON = 20f
        const val ICON_GAP = 8f
    }
}

/** A trouble code on a bold plate: amber when stored, outlined when pending. */
class PlateView(context: Context, private val code: String, private val stored: Boolean) : View(context) {
    private val layout = context.dashLayout()
    private val radius = context.themeDimen(R.attr.obdCardRadius)
    private val amber = context.themeColor(R.attr.obdWarn)
    private val fg = context.themeColor(R.attr.obdTextPrimary)
    private val bg = context.themeColor(R.attr.obdBg)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = context.displayTypeface(); textSize = dp(21f)
    }
    private val rect = RectF()

    init {
        contentDescription = "$code, ${if (stored) "stored" else "pending"}"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(112f).toInt(), dp(42f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = if (layout == DashLayout.COCKPIT) h / 2 else radius
        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = if (stored) amber else fg
        canvas.drawRoundRect(rect, r, r, paint)
        val inset = dp(3f)
        rect.inset(inset, inset)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.5f)
        paint.color = if (stored) amber else bg
        canvas.drawRoundRect(rect, r, r, paint)
        textPaint.color = if (stored) 0xFF1A1100.toInt() else bg
        val fm = textPaint.fontMetrics
        canvas.drawText(code, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
    }
}
