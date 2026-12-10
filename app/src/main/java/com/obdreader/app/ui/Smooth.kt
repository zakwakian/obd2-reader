package com.obdreader.app.ui

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.exp

/**
 * A number that glides to each new reading instead of jumping, like a real gauge's needle.
 * Readings arrive every few dozen milliseconds; the shown value follows them frame by frame
 * with a short time constant, so dials sweep and digits roll as smoothly as the Graphs tab.
 */
class SmoothValue(
    /** How quickly the shown value catches up: about 63% of the way in this many milliseconds. */
    private val tauMs: Float = 110f,
    /** Close enough to stop animating, in the reading's own units. */
    private val settle: Float = 0.01f,
    /** Longest gap between steps that's counted in full (frames on the phone, refreshes in the car). */
    private val maxStepMs: Long = 100L,
    /** The step counted after a pause: one frame on the phone, one refresh in the car. */
    private val firstStepMs: Long = 16L,
) {
    var target: Float? = null
        private set
    var shown = 0f
        private set
    private var lastMs = 0L

    /** Sets a new reading. The first reading after a blank is shown straight away. */
    fun set(v: Float?) {
        if (v == null) { target = null; lastMs = 0L; return }
        if (target == null) shown = v
        target = v
    }

    /** Jumps straight to the reading, for when nobody can see the animation. */
    fun snap() {
        target?.let { shown = it }
        lastMs = 0L
    }

    /** Starts the glide from [v] (after the start-up sweep, from zero). */
    fun from(v: Float) {
        shown = v
        lastMs = 0L
    }

    /** Moves one frame towards the reading. Returns true while it's still moving. */
    fun step(nowMs: Long = SystemClock.uptimeMillis()): Boolean {
        val t = target ?: return false
        if (abs(t - shown) <= settle) { shown = t; lastMs = 0L; return false }
        val dt = if (lastMs == 0L) firstStepMs else (nowMs - lastMs).coerceIn(0L, maxStepMs)
        lastMs = nowMs
        shown += (t - shown) * (1f - exp(-dt / tauMs))
        if (abs(t - shown) <= settle) { shown = t; lastMs = 0L; return false }
        return true
    }
}

/** Keeps redrawing a view each frame while any of its values are still gliding, and only while it's on screen. */
fun View.keepAnimating(moving: Boolean) {
    if (moving && isShown) postInvalidateOnAnimation()
}

/**
 * Rolls a TextView's number to each new reading, frame by frame, using [format] for the text.
 * Used for the big telemetry numbers and the cockpit's glass panels.
 *
 * With [steadyWidth], the view (which must sit in a layout that sizes it to its text) is given
 * its text's exact width, changed only when the width changes. A view sized to its text otherwise
 * lays out the whole screen again for every new number, every frame while it rolls; with digits
 * all the same width, the width only changes when the number gains or loses a digit.
 */
class SmoothText(
    private val view: TextView,
    private val blank: String,
    tauMs: Float = 110f,
    settle: Float = 0.05f,
    private val steadyWidth: Boolean = false,
    private val format: (Float) -> String,
) {
    private val value = SmoothValue(tauMs, settle)
    private var fixed: String? = null
    private var running = false
    private val frame = object : Runnable {
        override fun run() {
            val moving = value.step()
            show()
            if (moving && view.isShown) view.postOnAnimation(this) else running = false
        }
    }

    fun set(v: Float?) {
        fixed = null
        value.set(v)
        if (v == null || !view.isShown) {
            value.snap()
            show()
            return
        }
        if (!running) {
            running = true
            view.postOnAnimation(frame)
        }
    }

    /** Shows fixed text instead of a number, such as "N/A" for a reading the car doesn't report. */
    fun showText(text: String) {
        fixed = text
        value.set(null)
        put(text)
    }

    private fun show() {
        // Fixed text (N/A) stays put even if a frame was already queued.
        put(fixed ?: if (value.target == null) blank else format(value.shown))
    }

    private fun put(text: String) {
        if (view.text.toString() == text) return
        if (steadyWidth) {
            val lp = view.layoutParams
            val w = kotlin.math.ceil(view.paint.measureText(text)).toInt() + view.compoundPaddingLeft + view.compoundPaddingRight
            if (lp != null && lp.width != w) { lp.width = w; view.layoutParams = lp }
        }
        view.text = text
    }
}
