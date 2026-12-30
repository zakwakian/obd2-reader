package com.obdreader.app.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.MetricAffectingSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.obdreader.app.R
import com.obdreader.app.obd.SettingsSearch
import com.obdreader.app.obd.SettingsSearch.Entry

private fun View.dp(v: Float) = (v * resources.displayMetrics.density).toInt()
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/**
 * The search over Diagnostics, on a screen of its own: a box along the top and what it finds
 * below, redrawn with every letter from the second on. Before that it offers the settings opened
 * last and a few that are asked for most. What each thing says right now (its value, or whether
 * its switch is on) is asked for as it's drawn, so it's never out of date.
 */
@SuppressLint("ViewConstructor")
internal class SearchScreen(
    context: Context,
    private val entries: List<Entry>,
    private val now: (Entry) -> Now,
) : LinearLayout(context) {

    /** What an entry shows at its end: its current [value], or whether its switch is [on] (null when it has none). */
    class Now(val value: String = "", val on: Boolean? = null)

    /** A result was tapped. */
    var onOpen: (Entry) -> Unit = {}
    /** A switch in the results was tapped; the setting itself is changed there. */
    var onSwitch: (Entry) -> Unit = {}
    var onClose: () -> Unit = {}
    /** The results are being scrolled, so the keyboard can make room for them. */
    var onScrolled: () -> Unit = {}
    /** How many things were found, whenever that changes (null: not looking yet). */
    var onFound: (Int?) -> Unit = {}
    /** The ids opened last, newest first. */
    var recent: List<String> = emptyList()

    private val fg = context.themeColor(R.attr.obdTextPrimary)
    private val muted = context.themeColor(R.attr.obdTextSecondary)
    private val accentText = context.themeColor(R.attr.obdAccentText)
    private val line = context.themeColor(R.attr.obdOutline)
    /** Hairline and Rally stage have no accent colour to pick letters out with, so they're underlined there. */
    private val underline = ColorUtils.calculateContrast(accentText or OPAQUE, fg or OPAQUE) < 1.3

    private val box = EditText(context)
    private val clear = icon(R.drawable.ic_close, R.string.search_clear) { query = ""; box.requestFocus(); onType() }
    private val top = LinearLayout(context)
    private val list = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(16f), dp(14f), dp(16f), dp(28f)) }
    /** The first heading stays the same view, so a screen reader says the number of results when it changes. */
    private val first = heading("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val scroll = object : ScrollView(context) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_MOVE) onScrolled(); return super.onTouchEvent(e) }
    }
    /** After "Clear search", the keyboard is wanted again. */
    var onType: () -> Unit = {}

    var query: String
        get() = box.text.toString()
        set(v) { box.setText(v); box.setSelection(box.length()) }

    /** The box typed into, for the keyboard. */
    val typing: View get() = box

    init {
        id = R.id.searchScreen
        orientation = VERTICAL
        // The page's own colour. The styles with a glow behind the page pass it in through the background.
        setBackgroundColor(context.themeColor(R.attr.obdBg))
        isClickable = true // nothing behind it is tapped by mistake
        isFocusableInTouchMode = true // takes the cursor's place, so the keyboard stays away once it's put away
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        accessibilityPaneTitleIfAble(context.getString(R.string.search_diagnostics))

        box.apply {
            id = R.id.searchBox
            background = null
            hint = context.getString(R.string.search_diagnostics)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); typeface = context.uiTypeface()
            setTextColor(fg); setHintTextColor(muted)
            setSingleLine()
            setPadding(dp(6f), 0, dp(6f), 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            // The keyboard isn't asked to learn from what's typed here.
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            filters = arrayOf(InputFilter.LengthFilter(MAX_CHARS))
            if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = GradientDrawable().apply { setColor(context.themeColor(R.attr.obdAccent)); setSize(dp(2f), dp(22f)) }
            setOnEditorActionListener { _, _, _ -> onScrolled(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { draw(); scroll.scrollTo(0, 0) }
            })
        }
        top.apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon(R.drawable.ic_arrow_back, R.string.search_close) { onClose() }.apply { id = R.id.searchClose }, LayoutParams(dp(48f), dp(56f)))
            addView(box, LayoutParams(0, MATCH, 1f))
            addView(clear.apply { id = R.id.searchClear }, LayoutParams(dp(48f), dp(56f)))
        }
        addView(top, LayoutParams(MATCH, dp(56f)))
        addView(View(context).apply { setBackgroundColor(line) }, LayoutParams(MATCH, dp(1f).coerceAtLeast(1)))
        addView(scroll.apply { clipToPadding = false; addView(list) }, LayoutParams(MATCH, 0, 1f))
    }

    /** Keeps clear of the phone's bars, a camera cutout and the keyboard. */
    fun setClear(left: Int, top: Int, right: Int, bottom: Int) {
        setPadding(left, top, right, 0)
        scroll.setPadding(0, 0, 0, bottom)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // Back from a menu: what was changed there shows in the results.
        if (hasWindowFocus) draw()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && oldw > 0) post { draw() }
    }

    // ---------- What's listed ----------

    /** Draws the list for what's typed, as things are now. */
    fun draw() {
        val q = query
        clear.visibility = if (q.isEmpty()) INVISIBLE else VISIBLE
        list.removeAllViews()
        list.addView(first)
        val results = SettingsSearch.results(q, entries)
        when {
            results == null -> beforeTyping()
            results.best == null -> nothing(q)
            else -> found(results, q)
        }
        onFound(results?.count)
    }

    private fun beforeTyping() {
        val rows = entries.filter { it.parent == null }
        val last = recent.mapNotNull { id -> rows.firstOrNull { it.id == id } }
        val quick = SettingsSearch.QUICK.mapNotNull { id -> rows.firstOrNull { it.id == id } } - last.toSet()
        title(context.getString(if (last.isEmpty()) R.string.search_quick else R.string.search_recent))
        last.forEach { row(it) }
        if (last.isNotEmpty() && quick.isNotEmpty()) list.addView(heading(context.getString(R.string.search_quick)))
        quick.forEach { row(it) }
    }

    private fun nothing(q: String) {
        val said = context.getString(R.string.search_none, q.trim())
        title("", said)
        list.addView(words(said, 16f, 600, fg).apply { gravity = Gravity.CENTER_HORIZONTAL; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; setPadding(0, dp(20f), 0, 0) }, LayoutParams(MATCH, WRAP))
        list.addView(words(context.getString(R.string.search_none_help), 14f, 400, muted).apply { gravity = Gravity.CENTER_HORIZONTAL; setLineSpacing(0f, 1.15f); setPadding(0, dp(4f), 0, dp(4f)) }, LayoutParams(MATCH, WRAP))
        list.addView(words(context.getString(R.string.search_clear), 14f, 600, accentText).apply {
            gravity = Gravity.CENTER; minHeight = dp(48f); setPadding(dp(16f), 0, dp(16f), 0); background = press()
            asButton(this) { clear.performClick() }
        }, LayoutParams(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun found(r: SettingsSearch.Results, q: String) {
        val best = r.best ?: return
        title(context.getString(R.string.search_best), context.resources.getQuantityString(R.plurals.search_results, r.count, r.count))
        list.addView(card(best, q), LayoutParams(MATCH, WRAP).apply { topMargin = dp(4f) })
        for (s in r.sections) {
            list.addView(heading(s.name))
            for (l in s.lines) {
                val hit = l.hit
                if (hit == null) row(l.entry, more = context.getString(R.string.search_more, l.more, l.entry.name))
                else row(l.entry, q, l.entry.parent?.let { context.getString(R.string.search_in, it.name) } ?: SettingsSearch.why(hit, q))
            }
        }
    }

    /** The first heading's words, and what a screen reader says when they change. */
    private fun title(text: String, spoken: String = "") {
        if (first.text.toString() != text) first.text = text
        val said = listOf(spoken, text).filter { it.isNotEmpty() }.joinToString(". ")
        if (first.contentDescription != said) first.contentDescription = said
    }

    /** The best match, on a panel: its value or switch, where it is, what it does, and a button to open it. */
    private fun card(hit: SettingsSearch.Hit, q: String): View {
        val e = hit.entry; val now = now(e)
        return LinearLayout(context).apply {
            id = R.id.searchBest
            orientation = VERTICAL
            background = context.panelBackground(stroke = true)
            foreground = press()
            setPadding(dp(16f), dp(14f), dp(16f), dp(16f))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(named(words(marked(e.name, q), 18f, 600, fg), now, 15f), LayoutParams(0, WRAP, 1f))
                end(this, e, now, chevron = false)
            }, LayoutParams(MATCH, WRAP))
            addView(words(e.path, 13f, 400, muted).apply { setPadding(0, dp(2f), 0, 0) })
            if (e.help.isNotEmpty()) addView(words(if (SettingsSearch.marks(e.name, q).isEmpty()) marked(e.help, q) else e.help, 13f, 400, muted).apply {
                maxLines = if (hit.byHelp) 4 else 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(2f), 0, 0)
            })
            if (now.on == null) addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = context.getString(if (e.id in SettingsSearch.PAGE || e.id == LOG) R.string.search_go else R.string.search_open, (e.parent ?: e).name)
                // The whole panel is one button to a screen reader.
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                // Without its own space above and below, so the panel's edges are even.
                insetTop = 0; insetBottom = 0; minHeight = dp(44f); minimumHeight = dp(44f)
                setOnClickListener { onOpen(e) }
            }, LayoutParams(MATCH, WRAP).apply { topMargin = dp(12f) })
            asButton(this) { onOpen(e) }
        }
    }

    /** One line: its name with the letters typed picked out, [under] it where it is or why it was found, then its value or switch. */
    private fun row(e: Entry, q: String = "", under: String = "", more: String? = null) {
        val now = if (more == null) now(e) else Now()
        list.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52f); setPadding(0, dp(8f), 0, dp(8f)); background = press()
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                if (more != null) addView(words(more, 13f, 400, muted))
                else {
                    addView(named(words(marked(e.name, q), 15f, 500, fg), now, 14f), LayoutParams(MATCH, WRAP))
                    if (under.isNotEmpty()) addView(words(if (e.parent == null) marked(under, q) else under, 13f, 400, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(1f), 0, 0) })
                }
            }, LayoutParams(0, WRAP, 1f))
            end(this, e, now, chevron = true)
            asButton(this) { onOpen(e) }
        }, LayoutParams(MATCH, WRAP))
        list.addView(View(context).apply { setBackgroundColor(line) }, LayoutParams(MATCH, 1))
    }

    /** A setting's name with its current value at the end of the line, or on a line of its own when both don't fit. */
    private fun named(name: TextView, now: Now, size: Float): View =
        if (now.on != null || now.value.isEmpty()) name else NameAndValue(context, name, words(now.value, size, 400, accentText), dp(12f))

    private class NameAndValue(context: Context, private val name: TextView, private val value: TextView, private val gap: Int) : LinearLayout(context) {
        init {
            addView(name, LayoutParams(0, WRAP, 1f)); addView(value, LayoutParams(WRAP, WRAP))
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            name.measure(free, free); value.measure(free, free)
            val beside = name.measuredWidth + gap + value.measuredWidth <= MeasureSpec.getSize(widthMeasureSpec)
            orientation = if (beside) HORIZONTAL else VERTICAL
            gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.START
            (name.layoutParams as LayoutParams).apply { width = if (beside) 0 else MATCH; weight = if (beside) 1f else 0f }
            (value.layoutParams as LayoutParams).marginStart = if (beside) gap else 0
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** The end of a line: the setting's own switch, or an arrow. */
    private fun end(row: LinearLayout, e: Entry, now: Now, chevron: Boolean) {
        if (now.on != null) {
            row.addView(MaterialSwitch(context).apply {
                isChecked = now.on; contentDescription = e.name; minHeight = dp(48f)
                setOnClickListener { onSwitch(e); isChecked = now(e).on == true }
            }, LayoutParams(WRAP, WRAP).apply { marginStart = dp(12f) })
            return
        }
        if (chevron) row.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right); imageTintList = ColorStateList.valueOf(muted)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(20f), dp(20f)).apply { marginStart = dp(4f) })
    }

    // ---------- What it's made of ----------

    private fun words(text: CharSequence, sp: Float, weight: Int, ink: Int) = TextView(context).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(ink); typeface = context.uiTypeface(weight)
    }

    private fun heading(text: String) = words(text, 15f, 600, fg).apply {
        setPadding(0, dp(if (text.isEmpty()) 0f else 18f), 0, dp(4f))
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun icon(picture: Int, spoken: Int, tap: () -> Unit) = ImageButton(context).apply {
        setImageResource(picture); imageTintList = ColorStateList.valueOf(fg)
        background = attr(android.R.attr.selectableItemBackgroundBorderless); contentDescription = context.getString(spoken)
        setOnClickListener { tap() }
    }

    private fun press() = attr(android.R.attr.selectableItemBackground)
    private fun attr(a: Int) = TypedValue().let { context.theme.resolveAttribute(a, it, true); context.getDrawable(it.resourceId) }

    private fun asButton(v: View, tap: () -> Unit) {
        v.isClickable = true; v.isFocusable = true
        v.setOnClickListener { tap() }
        v.accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
            }
        }
    }

    private fun accessibilityPaneTitleIfAble(title: String) { if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title }

    /** [text] with the words typed picked out: heavier, and in the accent colour. */
    private fun marked(text: String, q: String): CharSequence {
        val at = if (q.isEmpty()) emptyList() else SettingsSearch.marks(text, q)
        if (at.isEmpty()) return text
        return SpannableString(text).apply { at.forEach { setSpan(Picked(context, accentText, underline), it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
    }

    private class Picked(context: Context, private val ink: Int, private val line: Boolean) : MetricAffectingSpan() {
        private val face = context.uiTypeface(600)
        override fun updateMeasureState(p: TextPaint) { p.typeface = face }
        override fun updateDrawState(p: TextPaint) { p.typeface = face; p.color = ink; p.isUnderlineText = line }
    }

    private companion object {
        const val MAX_CHARS = 60
        const val OPAQUE = 0xFF000000.toInt()
        /** The adapter log opens on the page, not in a menu of its own. */
        const val LOG = "logCard"
    }
}

/**
 * Outlines the setting a search result led to, for a moment: steady, then fading away. [others]
 * are outlined with it in one go (a heading's choices). With the phone's animations off it only
 * stays, then goes.
 */
internal fun outlineFound(view: View, vararg others: View) {
    val parent = view.parent as? ViewGroup ?: return
    val density = view.resources.displayMetrics.density
    val at = Rect(view.left, view.top, view.right, view.bottom)
    others.forEach { at.union(it.left, it.top, it.right, it.bottom) }
    val room = (6 * density).toInt()
    if (others.isNotEmpty()) at.inset(-room, -room)
    if (!at.intersect(0, 0, parent.width, parent.height)) return
    val ring = GradientDrawable().apply {
        cornerRadius = maxOf(view.context.themeDimen(R.attr.obdCardRadius), 4 * density)
        setStroke((3 * density).toInt(), view.context.themeColor(R.attr.obdAccent))
        bounds = at
    }
    parent.overlay.add(ring)
    val gone = Runnable { parent.overlay.remove(ring) }
    if (!ValueAnimator.areAnimatorsEnabled()) { parent.postDelayed(gone, FOUND_MS); return }
    ValueAnimator.ofInt(255, 0).apply {
        startDelay = FOUND_MS * 6 / 10; duration = FOUND_MS * 4 / 10
        addUpdateListener { ring.alpha = it.animatedValue as Int; parent.invalidate() }
        start()
    }
    parent.postDelayed(gone, FOUND_MS + 100)
}

private const val FOUND_MS = 2_400L
