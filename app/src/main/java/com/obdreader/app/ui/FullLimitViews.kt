package com.obdreader.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.materialswitch.MaterialSwitch
import com.obdreader.app.R
import com.obdreader.app.obd.LimitScale
import com.obdreader.app.obd.NumberPad

private fun View.dp(v: Float) = v * resources.displayMetrics.density
private fun View.px(v: Float) = dp(v).toInt()
private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT

// Setting a reading's limit, in the list that opens for it on the full screen dashboard: a switch with
// − and + above the readings, and a number pad for typing it.

/** The limit of the reading being changed: [value] is what it is now, or null for none. In the units shown. */
internal class FullLimit(
    val reading: FullReading,
    var value: Double?,
    /** Where it starts when it's turned on. */
    val suggested: () -> Double,
    /** "Now 91, Min 24, Max 98 °C", as it is at the moment. */
    val facts: () -> String,
    /** For the number pad when it's another number than a limit: what it's called, and what it can be. */
    val title: String? = null,
    within: ClosedFloatingPointRange<Double>? = null,
) {
    private val scale = LimitScale(reading.key, reading.min.toDouble(), reading.max.toDouble(), reading.unit, reading.decimals)
    val range = within ?: scale.range
    fun moved(from: Double, up: Boolean) = scale.move(from, up)
    fun text(v: Double) = reading.text(v.toFloat())
    fun withUnit(v: Double) = "${text(v)} ${reading.unit}".trimEnd()
}

/** What both parts are made of: buttons in the style's own shape. */
private class LimitParts(private val context: Context) {
    val fg = context.themeColor(R.attr.obdTextPrimary)
    val muted = context.themeColor(R.attr.obdTextSecondary)
    val accent = context.themeColor(R.attr.obdAccent)
    val radius = maxOf(context.themeDimen(R.attr.obdButtonRadius), 6f * context.resources.displayMetrics.density)
    val quiet = ColorUtils.setAlphaComponent(fg, 24)
    val line = ColorUtils.setAlphaComponent(fg, 140)

    fun shape(fill: Int?, stroke: Int? = null, width: Float = 1.5f) = GradientDrawable().apply {
        cornerRadius = radius
        if (fill != null) setColor(fill)
        if (stroke != null) setStroke((width * context.resources.displayMetrics.density).toInt().coerceAtLeast(1), stroke)
    }

    fun press(face: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 50)), face, shape(-1))

    fun words(sp: Float, weight: Int, ink: Int = fg) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(ink); typeface = context.uiTypeface(weight); fontFeatureSettings = "tnum"
    }

    fun button(text: String, sp: Float, spoken: String?, face: GradientDrawable, ink: Int = fg, tap: () -> Unit) = words(sp, 600, ink).apply {
        this.text = text; gravity = Gravity.CENTER; background = press(face); maxLines = 1
        contentDescription = spoken
        asButton(this, tap)
    }

    fun picture(icon: Int, spoken: Int, face: GradientDrawable, tap: () -> Unit) = ImageView(context).apply {
        setImageDrawable(context.getDrawable(icon)!!.mutate().apply { setTint(fg) }); scaleType = ImageView.ScaleType.CENTER
        background = press(face); contentDescription = context.getString(spoken)
        asButton(this, tap)
    }

    private fun asButton(v: View, tap: () -> Unit) {
        v.isClickable = true; v.isFocusable = true
        v.setOnClickListener { tap() }
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
            }
        }
    }
}

/** "Flash above", its switch, and the limit between − and +. Tapping the number asks for the pad. */
internal class FullLimitBox(context: Context) : LinearLayout(context) {
    var onChange: (Double?) -> Unit = {}
    var onType: () -> Unit = {}

    private val parts = LimitParts(context)
    private val facts = parts.words(13f, 500, parts.muted)
    private val switch = MaterialSwitch(context)
    private val steps = LinearLayout(context)
    private val number = parts.button("", 22f, null, parts.shape(null, parts.line)) { onType() }
    private var limit: FullLimit? = null
    /** Turned off by mistake: turning it on again brings the same limit back. */
    private var before: Double? = null
    private var filling = false

    init {
        orientation = VERTICAL
        background = parts.shape(ColorUtils.setAlphaComponent(parts.fg, 13), context.themeColor(R.attr.obdOutline), 1f)
        setPadding(px(14f), px(6f), px(10f), px(10f))
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(parts.words(15f, 600).apply { setText(R.string.full_limit); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(facts)
        }, LayoutParams(0, WRAP, 1f))
        switch.id = R.id.fullLimitSwitch
        switch.contentDescription = context.getString(R.string.full_limit_spoken)
        switch.minimumHeight = px(48f)
        switch.setOnCheckedChangeListener { _, on ->
            val l = limit
            if (!filling && l != null) set(if (on) before ?: l.suggested() else { before = l.value; null })
        }
        top.addView(switch, LayoutParams(WRAP, WRAP).apply { marginStart = px(8f) })
        top.setOnClickListener { switch.toggle() }
        top.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(top, LayoutParams(MATCH, WRAP))
        steps.addView(parts.button("\u2212", 24f, context.getString(R.string.full_limit_lower), parts.shape(parts.quiet)) { move(false) }, LayoutParams(px(48f), px(48f)))
        number.id = R.id.fullLimitNumber
        number.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        steps.addView(number, LayoutParams(0, px(48f), 1f).apply { marginStart = px(10f); marginEnd = px(10f) })
        steps.addView(parts.button("+", 24f, context.getString(R.string.full_limit_raise), parts.shape(parts.quiet)) { move(true) }, LayoutParams(px(48f), px(48f)))
        addView(steps, LayoutParams(MATCH, WRAP).apply { topMargin = px(4f); marginEnd = px(4f) })
    }

    fun show(l: FullLimit) {
        if (limit?.reading?.key != l.reading.key) before = null
        limit = l
        refresh()
    }

    private fun move(up: Boolean) {
        val l = limit ?: return
        set(l.moved(l.value ?: return, up))
    }

    private fun set(v: Double?) {
        val l = limit ?: return
        l.value = v
        refresh(); onChange(v)
    }

    private fun refresh() {
        val l = limit ?: return
        val v = l.value
        filling = true; switch.isChecked = v != null; filling = false
        steps.visibility = if (v != null) VISIBLE else GONE
        if (v != null) {
            number.text = l.withUnit(v)
            number.contentDescription = context.getString(R.string.full_limit_number, l.withUnit(v))
        }
        updateFacts()
    }

    fun updateFacts() { limit?.facts?.invoke()?.let { if (facts.text.toString() != it) facts.text = it } }
}

/** A number with its name, between − and +. Tapping the number asks for the pad. */
internal class StepRow(context: Context, private val name: String) : LinearLayout(context) {
    var onMove: (Boolean) -> Unit = {}
    var onType: () -> Unit = {}

    private val parts = LimitParts(context)
    val number = parts.button("", 18f, null, parts.shape(null, parts.line)) { onType() }
    val raise = parts.button("+", 24f, context.getString(R.string.step_raise, name), parts.shape(parts.quiet)) { onMove(true) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(parts.words(15f, 600).apply { text = name; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LayoutParams(0, WRAP, 1f))
        addView(parts.button("\u2212", 24f, context.getString(R.string.step_lower, name), parts.shape(parts.quiet)) { onMove(false) }, LayoutParams(px(48f), px(48f)).apply { marginStart = px(8f) })
        number.minWidth = px(96f); number.setPadding(px(8f), 0, px(8f), 0)
        number.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(number, LayoutParams(WRAP, px(48f)).apply { marginStart = px(8f); marginEnd = px(8f) })
        addView(raise, LayoutParams(px(48f), px(48f)))
    }

    /** Makes the number's box wide enough for any of [texts], so the boxes of two rows line up. */
    fun makeRoom(texts: List<String>) { number.minWidth = maxOf(px(96f), Math.ceil(texts.maxOf { number.paint.measureText(it) }.toDouble()).toInt() + px(16f)) }

    fun show(text: String) {
        if (number.text.toString() == text) return
        number.text = text
        number.contentDescription = context.getString(R.string.step_number, name, text)
    }
}

/** The number pad: the limit as it's typed, the keys, and No limit or Save. */
internal class FullLimitPad(context: Context) : LinearLayout(context) {
    var onBack: () -> Unit = {}
    var onSave: (Double?) -> Unit = {}

    private val parts = LimitParts(context)
    private val title = parts.words(20f, 600).apply { typeface = context.titleTypeface() }
    private val facts = parts.words(13f, 500, parts.muted)
    private val typed = parts.words(26f, 700)
    private val unit = parts.words(14f, 500, parts.muted)
    private val keys = LinearLayout(context).apply { orientation = VERTICAL }
    private val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val shown = LinearLayout(context)
    private val onAccent = context.themeColor(R.attr.obdOnAccent)
    private val save = parts.button(context.getString(R.string.save), 16f, null, parts.shape(parts.accent), onAccent) { pad?.value?.takeIf { fits(it) }?.let { onSave(it) } }
    private var limit: FullLimit? = null
    private var pad: NumberPad? = null

    init {
        orientation = VERTICAL
        top.addView(parts.picture(R.drawable.ic_arrow_back, R.string.full_pad_back, parts.shape(0)) { onBack() }, LayoutParams(px(48f), px(48f)).apply { marginStart = -px(12f) })
        title.maxLines = 1; title.ellipsize = android.text.TextUtils.TruncateAt.END
        if (Build.VERSION.SDK_INT >= 28) title.isAccessibilityHeading = true
        top.addView(title, LayoutParams(0, WRAP, 1f))
        addView(top, LayoutParams(MATCH, WRAP))
        shown.apply {
            gravity = Gravity.CENTER_VERTICAL
            background = parts.shape(null, parts.accent, 2f); setPadding(px(14f), 0, px(14f), 0); minimumHeight = px(44f)
        }
        shown.addView(facts, LayoutParams(0, WRAP, 1f))
        typed.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        typed.setPadding(px(4f), 0, px(4f), 0)
        shown.addView(typed); shown.addView(unit, LayoutParams(WRAP, WRAP).apply { marginStart = px(4f) })
        // The keys share the height that's left. In a low window they keep a size that's easy to hit, and scroll.
        addView(ScrollView(context).apply { isFillViewport = true; addView(keys, MATCH, WRAP) }, LayoutParams(MATCH, 0, 1f).apply { bottomMargin = px(12f) })
    }

    /** The number stands under the title, or in its place where the window is too low for both and the keys. */
    private fun place(low: Boolean) {
        (shown.parent as? LinearLayout)?.removeView(shown)
        title.visibility = if (low) GONE else VISIBLE
        if (low) top.addView(shown, LayoutParams(0, WRAP, 1f)) else addView(shown, 1, LayoutParams(MATCH, WRAP).apply { bottomMargin = px(6f) })
    }

    fun show(l: FullLimit) {
        limit = l
        place(((parent as? View)?.height ?: 0) in 1 until px(ROOM))
        val p = NumberPad(l.value?.let { l.text(it) }.orEmpty(), l.reading.decimals, l.range.start < 0)
        pad = p
        title.text = l.title ?: context.getString(R.string.full_limit_title, l.reading.label)
        unit.text = l.reading.unit
        keys.removeAllViews()
        fun row(vararg views: Pair<View, Float>) {
            val line = LinearLayout(context).apply { minimumHeight = px(44f) }
            views.forEachIndexed { i, (v, w) -> line.addView(v, LayoutParams(0, MATCH, w).apply { if (i > 0) marginStart = px(6f) }) }
            keys.addView(line, LayoutParams(MATCH, 0, 1f).apply { if (keys.childCount > 0) topMargin = px(6f) })
        }
        fun key(s: String, spoken: Int? = null, tap: () -> Unit) = parts.button(s, 20f, spoken?.let { context.getString(it) }, parts.shape(parts.quiet)) { tap(); refresh() }
        fun digit(d: Int) = key("$d") { p.digit(d) }.apply { when (d) { 0 -> id = R.id.fullPad0; 1 -> id = R.id.fullPad1; 5 -> id = R.id.fullPad5 } }
        for (r in 0..2) row(*(1..3).map { digit(r * 3 + it) to 1f }.toTypedArray())
        val last = mutableListOf<Pair<View, Float>>()
        if (p.hasMinus) last += key("\u2212", R.string.full_pad_minus) { p.minus() } to 1f
        if (p.hasPoint) last += key(".", R.string.full_pad_point) { p.point() } to 1f
        if (last.isEmpty()) last += View(context) to 1f
        last += digit(0) to 1f
        last += parts.picture(R.drawable.ic_backspace, R.string.full_pad_delete, parts.shape(parts.quiet)) { p.delete(); refresh() } to 1f
        row(*last.toTypedArray())
        (save.parent as? LinearLayout)?.removeView(save)
        save.id = R.id.fullPadSave
        if (l.title != null) row(save to 1f)
        else row(parts.button(context.getString(R.string.full_limit_none), 15f, null, parts.shape(null, context.themeColor(R.attr.obdOutline), 1f)) { onSave(null) }.apply { id = R.id.fullPadNone } to 1f, save to 2f)
        refresh()
        if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title.text
    }

    private fun fits(v: Double) = limit?.let { v in it.range } == true

    private fun refresh() {
        val p = pad ?: return
        typed.text = p.text.replace('-', '\u2212').ifEmpty { "–" }
        // The old limit, marked: the first digit typed takes its place.
        typed.background = if (p.fresh) GradientDrawable().apply { cornerRadius = dp(4f); setColor(ColorUtils.setAlphaComponent(parts.accent, 110)) } else null
        val ok = p.value?.let { fits(it) } == true
        save.isEnabled = ok; save.alpha = if (ok) 1f else 0.4f
        updateFacts()
    }

    /** What the reading says now, or what a limit can be while the number typed isn't one. */
    fun updateFacts() {
        val l = limit ?: return
        val outside = pad?.value?.let { !fits(it) } == true
        val s = if (outside) context.getString(R.string.full_limit_range, l.text(l.range.start), l.withUnit(l.range.endInclusive)).replace(" -", " \u2212") else l.facts()
        if (facts.text.toString() != s) facts.text = s
    }

    private companion object {
        /** The height the title, the number and five rows of keys need. */
        const val ROOM = 356f
    }
}
