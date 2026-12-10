package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.session.LiveHistory
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * One live strip chart on the Graphs tab: the reading's name and current value, its minimum and
 * maximum over the window, and a scrolling line that moves smoothly. It redraws as often as the
 * line moves by about a pixel (every frame for the 10-second window on most phones, less often
 * for the longer ones), not on every screen refresh regardless.
 * The vertical scale follows the data, so small changes are easy to see.
 */
class GraphStripView(
    context: Context,
    val key: String,
    label: String,
    private val unit: String,
    private val decimals: Int,
    private val rangeMin: Double,
    private val rangeMax: Double,
    private val colour: Int,
) : View(context) {

    /** The reading's name; changed for a car that names it differently (oxygen sensors on four-bank engines). */
    var label: String = label
        set(value) { if (field != value) { field = value; contentDescription = "$value graph"; invalidate() } }

    /**
     * A short line under the name on what the reading tells you (fuel trims, oxygen sensors). The
     * chart is a little taller when there is one.
     */
    var hint: String? = null
        set(value) { if (field != value) { val grow = (field == null) != (value == null); field = value; if (grow) requestLayout(); invalidate() } }

    /** The car doesn't report this reading, so the chart says so instead of waiting for it. */
    var notReported = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** How much time the chart shows. */
    var windowMs = 30_000L
        set(value) { field = value; invalidate() }

    /** Freezes the chart so a moment can be looked at closely. */
    var paused = false
        set(value) {
            field = value
            if (value) frozenAt = SystemClock.elapsedRealtime()
            invalidate()
        }
    private var frozenAt = 0L

    private val d = resources.displayMetrics.density
    private val layout = context.dashLayout()
    private val radius = context.themeDimen(R.attr.obdCardRadius)
    private val surface = context.themeColor(R.attr.obdSurface)
    private val outline = context.themeColor(R.attr.obdOutline)
    private val text = context.themeColor(R.attr.obdTextPrimary)
    private val muted = context.themeColor(R.attr.obdTextSecondary)
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { color = outline; strokeWidth = d }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeJoin = Paint.Join.ROUND; color = colour }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(600); textSize = 13 * d; color = text }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.displayTypeface(); textSize = 26 * d; color = text; textAlign = Paint.Align.RIGHT; fontFeatureSettings = "tnum" }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(400); textSize = 11 * d; color = muted; fontFeatureSettings = "tnum" }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(500); textSize = 12 * d; color = muted; textAlign = Paint.Align.RIGHT }
    private val hintPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = context.uiTypeface(400); textSize = 11.5f * d; color = muted }
    private var hintLayout: android.text.StaticLayout? = null
    private var hintFor: String? = null
    private var hintWidth = 0
    private val rect = RectF()
    private val path = Path()
    private val area = Path()

    // The numbers' text, kept while the numbers stay the same (they change a few times a
    // second; the chart redraws far more often than that).
    private var shownCurrent = Double.NaN
    private var currentText = "—"
    private var shownMin = Double.NaN
    private var shownMax = Double.NaN
    private var rangeText = ""

    /** The next redraw while the chart scrolls; only one is ever waiting. */
    private val nextFrame = Runnable { invalidate() }

    // Reused every frame (this view redraws up to 60 times a second).
    private var times = LongArray(256)
    private var values = DoubleArray(256)
    private var fillShader: LinearGradient? = null
    private var fillTop = -1f
    private var fillBottom = -1f

    init {
        contentDescription = "$label graph"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (150 * d).toInt() + hintHeight(w))
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.${decimals}f", v)

    /** The hint laid out for the strip's width (at most four lines), and the height it adds. */
    private fun hintHeight(w: Int): Int {
        val text = hint ?: return 0
        val inner = (w - 28 * d).toInt().coerceAtLeast(1)
        if (hintLayout == null || hintFor != text || hintWidth != inner) {
            hintLayout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, hintPaint, inner)
                .setMaxLines(4).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            hintFor = text; hintWidth = inner
        }
        return hintLayout!!.height + (6 * d).toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        panel.color = surface
        canvas.drawRoundRect(rect, radius, radius, panel)
        if (layout == DashLayout.COCKPIT) {
            panel.style = Paint.Style.STROKE; panel.strokeWidth = d; panel.color = outline
            canvas.drawRoundRect(rect, radius, radius, panel)
            panel.style = Paint.Style.FILL
        }
        panel.color = colour
        canvas.drawRect(0f, 0f, 3 * d, h, panel)

        val pad = 14 * d
        val now = if (paused) frozenAt else SystemClock.elapsedRealtime()
        val from = now - windowMs

        // Copy the visible part of the history.
        var n = 0
        var vMin = Double.MAX_VALUE
        var vMax = -Double.MAX_VALUE
        val series = LiveHistory.series(key)
        synchronized(LiveHistory) {
            if (series.times.size > times.size) {
                times = LongArray(series.times.size * 2)
                values = DoubleArray(series.times.size * 2)
            }
            for (i in series.times.indices) {
                val t = series.times[i]
                if (t in from..now) {
                    // Min and max in the units shown (°F, psi), like the current value.
                    val v = com.obdreader.app.obd.Units.value(key, series.values[i])
                    times[n] = t; values[n] = v; n++
                    if (v < vMin) vMin = v
                    if (v > vMax) vMax = v
                }
            }
        }

        canvas.drawText(label, pad, pad + 12 * d, labelPaint)
        val current = if (n > 0) values[n - 1] else Double.NaN
        if (current.compareTo(shownCurrent) != 0) {
            shownCurrent = current
            currentText = if (n > 0) fmt(current) else "—"
        }
        val unitW = unitPaint.measureText(unit)
        canvas.drawText(unit, w - pad, pad + 20 * d, unitPaint)
        valuePaint.color = text
        canvas.drawText(currentText, w - pad - unitW - 5 * d, pad + 20 * d, valuePaint)
        if (n > 0) {
            if (vMin.compareTo(shownMin) != 0 || vMax.compareTo(shownMax) != 0) {
                shownMin = vMin; shownMax = vMax
                rangeText = "Min ${fmt(vMin)}   Max ${fmt(vMax)}"
            }
            canvas.drawText(rangeText, pad, pad + 30 * d, smallPaint)
        }

        val extra = hintHeight(width).toFloat()
        hintLayout?.takeIf { hint != null }?.let { l ->
            canvas.save(); canvas.translate(pad, pad + 38 * d); l.draw(canvas); canvas.restore()
        }
        val top = pad + 42 * d + extra
        val bottom = h - 22 * d
        val left = pad
        val right = w - pad
        for (i in 0..2) {
            val y = top + (bottom - top) * i / 2f
            canvas.drawLine(left, y, right, y, grid)
        }
        // Time marks every 5 or 10 seconds, counting back from now.
        val step = if (windowMs <= 10_000L) 2_000L else if (windowMs <= 30_000L) 5_000L else 10_000L
        smallPaint.textAlign = Paint.Align.CENTER
        var back = 0L
        while (back <= windowMs) {
            val x = right - (right - left) * back / windowMs.toFloat()
            canvas.drawText(if (back == 0L) "now" else "-${back / 1000}s", x.coerceIn(left + 10 * d, right - 10 * d), h - 7 * d, smallPaint)
            back += step
        }
        smallPaint.textAlign = Paint.Align.LEFT

        if (n >= 2) {
            var lo = vMin
            var hi = vMax
            if (hi - lo < (rangeMax - rangeMin) * 0.05) {
                val mid = (hi + lo) / 2
                val half = (rangeMax - rangeMin) * 0.025
                lo = mid - half; hi = mid + half
            }
            val span = hi - lo
            lo = max(rangeMin - span, lo - span * 0.1)
            hi = min(rangeMax + span, hi + span * 0.1)
            path.reset(); area.reset()
            for (i in 0 until n) {
                val x = right - (right - left) * (now - times[i]) / windowMs.toFloat()
                val y = (bottom - (bottom - top) * ((values[i] - lo) / (hi - lo))).toFloat()
                if (i == 0) { path.moveTo(x, y); area.moveTo(x, bottom); area.lineTo(x, y) } else { path.lineTo(x, y); area.lineTo(x, y) }
            }
            val lastX = right - (right - left) * (now - times[n - 1]) / windowMs.toFloat()
            area.lineTo(lastX, bottom); area.close()
            if (fillShader == null || top != fillTop || bottom != fillBottom) {
                fillShader = LinearGradient(0f, top, 0f, bottom, ColorUtils.setAlphaComponent(colour, 70), ColorUtils.setAlphaComponent(colour, 0), Shader.TileMode.CLAMP)
                fillTop = top; fillBottom = bottom
            }
            fill.shader = fillShader
            canvas.drawPath(area, fill)
            canvas.drawPath(path, line)
        } else {
            smallPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(if (notReported) "N/A: your car doesn't report this" else "Waiting for readings…", w / 2, (top + bottom) / 2, smallPaint)
            smallPaint.textAlign = Paint.Align.LEFT
        }
        // Keep scrolling while the chart is on screen and has data, redrawing each time the line
        // has moved about a pixel; with nothing to show, just check twice a second so an idle
        // Graphs tab doesn't use the battery.
        removeCallbacks(nextFrame)
        if (!paused && isShown) {
            postOnAnimationDelayed(nextFrame, if (n > 0) com.obdreader.app.obd.ChartPace.frameMs(windowMs, right - left) else 500L)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        super.onDetachedFromWindow()
    }
}
