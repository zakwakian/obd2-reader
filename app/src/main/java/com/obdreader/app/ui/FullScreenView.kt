package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R

private fun View.dp(v: Float) = v * resources.displayMetrics.density

/**
 * The full screen dashboard with everything that goes over it: the controls a tap brings up, the
 * hint when it opens, the message while the car isn't answering, and the bar and list for choosing
 * the readings. MainFullScreen.kt opens it and answers its buttons.
 */
internal class FullScreenView(context: Context, dash: FullDashLayout) : FrameLayout(context) {

    /** A reading in the list for one place: its name, what it says now, and whether it's shown already. */
    class Choice(val key: String, val label: CharSequence, val value: String, val chosen: Boolean, val swaps: Boolean)

    var onExit: () -> Unit = {}
    var onCompass: () -> Unit = {}
    var onReset: () -> Unit = {}
    /** Asked for the list when a reading is tapped. */
    var onPick: (slot: Int) -> Unit = {}
    var onChosen: (slot: Int, key: String) -> Unit = { _, _ -> }
    /** A reading's limit was set, or turned off (null). In the units shown. */
    var onLimit: (key: String, limit: Double?) -> Unit = { _, _ -> }

    private val fg = context.themeColor(R.attr.obdTextPrimary)
    private val muted = context.themeColor(R.attr.obdTextSecondary)
    private val bg = context.themeColor(R.attr.obdBg)
    private val high = context.themeColor(R.attr.obdSurfaceHigh)
    private val outline = context.themeColor(R.attr.obdOutline)
    private val round = context.dashLayout().let { it == DashLayout.COCKPIT || it == DashLayout.HAIRLINE || it == DashLayout.ATOMIC }
    private val radius = maxOf(context.themeDimen(R.attr.obdButtonRadius), dp(6f))
    private fun px(v: Float) = dp(v).toInt()

    private val controls = LinearLayout(context)
    private val compassButton = SkewButton(context)
    private val hint = pill(R.string.full_hint, 14f)
    private val banner = LinearLayout(context)
    private val bannerText = TextView(context)
    private val spinner = ProgressBar(context)
    private val editBar = LinearLayout(context)
    private val shade = Shade(context)
    private val list = LinearLayout(context)
    private val listTitle = TextView(context)
    private val limitBox = FullLimitBox(context)
    private val limitPad = FullLimitPad(context)
    private var limit: FullLimit? = null
    private val listScroll = ScrollView(context)
    private val listRows = LinearLayout(context)
    private val values = mutableMapOf<String, TextView>()
    private var listSlot: Int? = null

    var dash: FullDashLayout = dash
        set(v) {
            removeView(field); field = v; wire(v)
            addView(v, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

    /** Kept clear at each side, in pixels: a camera cutout. */
    fun setClear(left: Int, right: Int) {
        dash.clearLeft = left; dash.clearRight = right
        clearLeft = left; clearRight = right
        placeSides()
    }
    private var clearLeft = 0
    private var clearRight = 0

    init {
        id = R.id.fullView
        isClickable = true; isFocusable = true
        contentDescription = context.getString(R.string.full_spoken)
        setOnClickListener { if (!editing) showControls(!controlsShown) }
        buildControls(); buildBanner(); buildEditBar(); buildList()
        val match = LayoutParams.MATCH_PARENT; val wrap = LayoutParams.WRAP_CONTENT
        addView(dash, LayoutParams(match, match)); wire(dash)
        addView(banner, LayoutParams(wrap, wrap, Gravity.CENTER).apply { marginStart = px(24f); marginEnd = px(24f) })
        addView(hint, LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(18f) })
        addView(controls, LayoutParams(match, wrap, Gravity.BOTTOM))
        addView(editBar, LayoutParams(match, wrap, Gravity.BOTTOM))
        addView(shade, LayoutParams(match, match))
        addView(list, LayoutParams(px(390f), match, Gravity.END))
        listOf(banner, hint, controls, editBar, shade, list).forEach { it.visibility = GONE }
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    /** The screen is in front again: after another window, or newly drawn. */
    var onFront: () -> Unit = {}
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) onFront()
    }

    private fun wire(d: FullDashLayout) {
        d.onPick = { slot -> onPick(slot) }
        d.editing = editing
        d.clearLeft = clearLeft; d.clearRight = clearRight
    }

    private fun pill(words: Int, sp: Float) = TextView(context).apply {
        setText(words); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(bg); typeface = context.uiTypeface(500)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(fg); cornerRadius = dp(22f) }
        setPadding(px(18f), px(10f), px(18f), px(10f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The list leaves the reading being changed in sight; on a narrow window it takes nearly all the width.
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val wide = w > MeasureSpec.getSize(heightMeasureSpec)
        val side = if (listLeft) clearLeft else clearRight
        list.layoutParams.width = minOf(px(390f), (w * if (wide) 0.58f else 0.86f).toInt()) + side
        shareWidth(w < dp(600f))
        // The dashboard gives up the height of the bar while it's there.
        if (editing) measureChildWithMargins(editBar, widthMeasureSpec, 0, heightMeasureSpec, 0)
        dash.clearBottom = if (editing) editBar.measuredHeight else 0
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // ---------- Controls ----------

    private var controlsShown = false
    private var sharing = false
    private val hideControls = Runnable { showControls(false) }
    private val hideHint = Runnable { fade(hint, false) }

    private fun buildControls() = controls.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        setPadding(px(16f), px(28f), px(16f), px(14f))
        // Fades the dashboard out behind the buttons, so they stand on something plain.
        val solid = ColorUtils.setAlphaComponent(bg, 225)
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ColorUtils.setAlphaComponent(bg, 0), solid, solid))
        fun button(b: SkewButton, words: Int, picture: Int, main: Boolean, tap: () -> Unit) {
            b.text = context.getString(words); b.icon = picture
            b.kind = if (main) SkewButton.Kind.PRIMARY else SkewButton.Kind.OUTLINE
            if (!main || context.dashLayout() == DashLayout.HAIRLINE) b.fillColour = high
            b.setOnClickListener { tap() }
            addView(b, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, px(48f)).apply { if (childCount > 0) marginStart = px(10f) })
        }
        button(SkewButton(context).apply { id = R.id.fullExit }, R.string.full_exit, R.drawable.ic_fullscreen_exit, true) { onExit() }
        button(SkewButton(context).apply { id = R.id.fullChoose }, R.string.full_choose, R.drawable.ic_tune, false) { edit(true) }
        button(compassButton.apply { id = R.id.fullCompass }, R.string.full_compass_hide, R.drawable.ic_compass, false) { onCompass(); showControls(true) }
    }

    /** On a narrow window the three buttons share the width, with their words on two lines. */
    private fun shareWidth(narrow: Boolean) {
        if (narrow == sharing) return
        sharing = narrow
        for (i in 0 until controls.childCount) {
            val b = controls.getChildAt(i) as SkewButton
            b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (narrow) 0 else LayoutParams.WRAP_CONTENT; weight = if (narrow) 1f else 0f; height = px(if (narrow) 56f else 48f)
            }
        }
    }

    fun setCompassShown(on: Boolean) {
        dash.showCompass = on
        compassButton.text = context.getString(if (on) R.string.full_compass_hide else R.string.full_compass_show)
    }

    /** Shows the buttons for a few seconds. With a screen reader on they stay until they're used. */
    fun showControls(on: Boolean) {
        removeCallbacks(hideControls)
        if (on) { removeCallbacks(hideHint); fade(hint, false) }
        if (on != controlsShown) { controlsShown = on; fade(controls, on) }
        if (!on) return
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am?.isTouchExplorationEnabled == true) return
        val stay = if (Build.VERSION.SDK_INT >= 29 && am != null) am.getRecommendedTimeoutMillis(CONTROLS_MS, AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_ICONS) else CONTROLS_MS
        postDelayed(hideControls, stay.toLong())
    }

    /** "Tap for controls", for a few seconds after opening. */
    fun showHint() {
        fade(hint, true)
        postDelayed(hideHint, HINT_MS)
    }

    private fun fade(v: View, on: Boolean) {
        v.animate().cancel()
        if (on) {
            if (v.visibility != VISIBLE) { v.alpha = 0f; v.visibility = VISIBLE }
            v.animate().alpha(1f).setDuration(200).withEndAction(null).start()
        } else if (v.visibility == VISIBLE) v.animate().alpha(0f).setDuration(200).withEndAction { v.visibility = GONE }.start()
    }

    // ---------- Connection ----------

    private fun buildBanner() = banner.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { setColor(fg); cornerRadius = maxOf(context.themeDimen(R.attr.obdButtonRadius), dp(8f)) }
        setPadding(px(20f), px(13f), px(20f), px(13f))
        spinner.indeterminateTintList = android.content.res.ColorStateList.valueOf(bg)
        spinner.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(spinner, LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginEnd = px(12f) })
        bannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); bannerText.setTextColor(bg); bannerText.typeface = context.uiTypeface(600)
        bannerText.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(bannerText, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private var message: String? = null

    /** What's wrong with the connection, over the faded dashboard, or null when the car is answering. [busy]: the app is working on it. */
    fun setMessage(words: String?, busy: Boolean) {
        if (words != message) { message = words; if (words != null) bannerText.text = words }
        val turning = if (busy) VISIBLE else GONE
        if (spinner.visibility != turning) spinner.visibility = turning
        dash.faded = words != null
        placeBanner()
    }

    private fun placeBanner() {
        val want = if (message != null && !editing) VISIBLE else GONE
        if (banner.visibility != want) banner.visibility = want
    }

    // ---------- Choosing the readings ----------

    var editing = false
        private set

    private fun buildEditBar() = editBar.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(fg); isClickable = true
        addView(TextView(context).apply {
            setText(R.string.full_edit); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setTextColor(bg); typeface = context.uiTypeface(500)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        fun button(name: Int, words: Int, ink: Int, fill: Int?, tap: () -> Unit) = addView(FrameLayout(context).apply {
            id = name
            // 48dp to touch, 40dp to look at.
            isClickable = true; isFocusable = true; contentDescription = context.getString(words)
            minimumHeight = px(48f); minimumWidth = px(48f)
            addView(TextView(context).apply {
                setText(words); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setTextColor(ink); typeface = context.uiTypeface(600); gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                minimumHeight = px(40f); setPadding(px(18f), px(4f), px(18f), px(4f))
                if (fill != null) background = GradientDrawable().apply { setColor(fill); cornerRadius = if (round) dp(20f) else radius }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            accessibilityDelegate = asButton
            setOnClickListener { tap() }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        button(R.id.fullReset, R.string.reset, bg, null) { onReset() }
        button(R.id.fullDone, R.string.done, fg, bg) { edit(false) }
    }

    private val asButton = object : AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
        }
    }

    fun edit(on: Boolean) {
        editing = on
        closeList()
        showControls(false)
        editBar.visibility = if (on) VISIBLE else GONE
        dash.editing = on
        isClickable = !on
        placeSides(); placeBanner()
    }

    private var listLeft = false

    private fun buildList() {
        shade.setOnClickListener { closeList() }
        shade.contentDescription = context.getString(R.string.full_close_list)
        list.id = R.id.fullList
        list.orientation = LinearLayout.VERTICAL
        list.setBackgroundColor(high); list.isClickable = true; list.elevation = dp(12f)
        listTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); listTitle.typeface = context.titleTypeface(); listTitle.setTextColor(fg)
        listTitle.setPadding(0, px(16f), 0, px(8f))
        if (Build.VERSION.SDK_INT >= 28) listTitle.isAccessibilityHeading = true
        list.addView(listTitle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.addView(limitBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(6f) })
        limitBox.onChange = { v -> limit?.let { onLimit(it.reading.key, v) } }
        limitBox.onType = { typeLimit(true) }
        limitPad.onBack = { typeLimit(false) }
        limitPad.onSave = { v -> limit?.let { it.value = v; onLimit(it.reading.key, v) }; typeLimit(false) }
        listRows.orientation = LinearLayout.VERTICAL
        listRows.setPadding(0, 0, 0, px(16f))
        listScroll.addView(listRows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.addView(listScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        limitPad.visibility = GONE
        list.addView(limitPad, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** The number pad takes the list's place, or gives it back. */
    private fun typeLimit(on: Boolean) {
        val l = limit ?: return
        if (on) limitPad.show(l) else limitBox.show(l)
        limitPad.visibility = if (on) VISIBLE else GONE
        listOf(listTitle, limitBox, listScroll).forEach { it.visibility = if (on) GONE else VISIBLE }
    }

    /** Keeps the bar's words, the buttons and the list clear of a camera cutout. */
    private fun placeSides() {
        val side = px(20f)
        editBar.setPadding(maxOf(side, clearLeft + px(8f)), px(4f), maxOf(px(16f), clearRight + px(8f)), px(4f))
        list.setPadding(side + if (listLeft) clearLeft else 0, 0, side + if (listLeft) 0 else clearRight, 0)
    }

    /** Opens the list for one place, on the side away from it so the reading being changed stays in sight. */
    fun openList(slot: Int, title: String, limit: FullLimit, choices: List<Choice>) {
        listSlot = slot
        this.limit = limit
        typeLimit(false)
        listLeft = dash.kind.opensLeft(slot)
        list.layoutParams = (list.layoutParams as LayoutParams).apply { gravity = if (listLeft) Gravity.START else Gravity.END }
        placeSides()
        listTitle.text = title
        listRows.removeAllViews(); values.clear()
        var current: View? = null
        for (c in choices) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(48f); isClickable = true; isFocusable = true
                foreground = TypedValue().let { t -> context.theme.resolveAttribute(android.R.attr.selectableItemBackground, t, true); context.getDrawable(t.resourceId) }
                setPadding(0, px(6f), 0, px(6f))
                accessibilityDelegate = object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = android.widget.RadioButton::class.java.name; info.isCheckable = true; info.isChecked = c.chosen
                    }
                }
                setOnClickListener { closeList(); onChosen(slot, c.key) }
            }
            row.addView(TextView(context).apply {
                text = c.label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(if (c.chosen) context.themeColor(R.attr.obdAccentText) else fg); typeface = context.uiTypeface(if (c.chosen) 600 else 500)
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (c.swaps) row.addView(TextView(context).apply {
                setText(R.string.full_swaps); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(muted)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = px(8f) })
            row.addView(TextView(context).apply {
                text = c.value; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setTextColor(muted); fontFeatureSettings = "tnum"
                gravity = Gravity.END; values[c.key] = this
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = px(12f) })
            listRows.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            listRows.addView(View(context).apply { setBackgroundColor(outline) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 1))
            if (c.chosen) current = row
        }
        dash.markPicked(slot)
        shade.hole = { dash.bounds(slot) }
        shade.visibility = VISIBLE; list.visibility = VISIBLE
        requestLayout()
        listScroll.post { listScroll.scrollTo(0, ((current?.top ?: 0) - listScroll.height / 3).coerceAtLeast(0)) }
        if (Build.VERSION.SDK_INT >= 28) list.accessibilityPaneTitle = title
    }

    /** The place whose list is open, or null. */
    val openSlot: Int? get() = listSlot

    /** What each reading in the open list says now. */
    fun updateList(valueOf: (String) -> String) {
        values.forEach { (key, view) -> valueOf(key).let { if (view.text.toString() != it) view.text = it } }
        if (limitPad.visibility == VISIBLE) limitPad.updateFacts() else limitBox.updateFacts()
    }

    fun closeList() {
        if (listSlot == null) return
        listSlot = null
        dash.markPicked(null)
        shade.visibility = GONE; list.visibility = GONE
    }

    /** Back: from the number pad to the list, closes the list, then ends choosing; false when there's only the dashboard left to close. */
    fun back(): Boolean = when {
        listSlot != null && limitPad.visibility == VISIBLE -> { typeLimit(false); true }
        listSlot != null -> { closeList(); true }
        editing -> { edit(false); true }
        else -> false
    }

    /** Darkens the screen beside the list, but not the reading being changed. */
    private class Shade(context: Context) : View(context) {
        var hole: () -> RectF? = { null }
            set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
        private val path = Path()
        override fun onDraw(canvas: Canvas) {
            path.reset(); path.fillType = Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            hole()?.let { path.addRoundRect(it, dp(8f), dp(8f), Path.Direction.CW) }
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val CONTROLS_MS = 4_000
        const val HINT_MS = 3_500L
    }
}
