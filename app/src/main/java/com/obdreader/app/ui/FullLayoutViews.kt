package com.obdreader.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.obd.FullDash
import kotlin.math.roundToInt

private fun View.dp(v: Float) = v * resources.displayMetrics.density

// The "Full screen layout" setting: the preview at its top and a card for each layout.

/**
 * The full screen dashboard in small: it's laid out as on a phone held sideways, then the whole
 * picture is scaled to the room there is, so what's previewed is what opens.
 */
@SuppressLint("ViewConstructor")
internal class FullPreviewView(context: Context, private val maxHeight: Int) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val phoneW = (PHONE_W * density).roundToInt()
    private val phoneH = (PHONE_H * density).roundToInt()
    private val corner = dp(12f)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1f); color = context.themeColor(R.attr.obdOutline) }

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** The layout shown. */
    var dash: FullDashLayout? = null
        set(v) {
            removeAllViews(); field = v
            if (v != null) {
                addView(v)
                // It moves all the time, so a screen reader gets only the layout's name.
                v.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                contentDescription = context.getString(R.string.full_preview, v.kind.title)
            }
        }

    /** Nor is it told each time a number in it changes. */
    override fun notifySubtreeAccessibilityStateChanged(child: View, source: View, changeType: Int) = Unit

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec)
        val w = minOf(room, (maxHeight * PHONE_W / PHONE_H).roundToInt())
        dash?.measure(MeasureSpec.makeMeasureSpec(phoneW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(phoneH, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, (w * PHONE_H / PHONE_W).roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val v = dash ?: return
        v.layout(0, 0, phoneW, phoneH)
        v.pivotX = 0f; v.pivotY = 0f
        val scale = (r - l) / phoneW.toFloat()
        v.scaleX = scale; v.scaleY = scale
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val half = edge.strokeWidth / 2f
        canvas.drawRoundRect(half, half, width - half, height - half, corner, corner, edge)
    }

    private companion object {
        /** A phone held sideways, in dp. */
        const val PHONE_W = 844f
        const val PHONE_H = 390f
    }
}

/** One layout to choose: a small diagram of it, its name and a line about it. The chosen one is outlined in the accent colour. */
@SuppressLint("ViewConstructor")
internal class FullLayoutCard(context: Context, val kind: FullDash.Layout) : LinearLayout(context) {
    private val accent = context.themeColor(R.attr.obdAccent)
    private val panel = context.themeColor(R.attr.obdSurfaceHigh)
    private val outline = context.themeColor(R.attr.obdOutline)
    private val glyph = FullGlyphView(context, kind)

    var chosen = false
        set(v) {
            field = v; glyph.chosen = v
            isSelected = v
            background = GradientDrawable().apply {
                cornerRadius = maxOf(context.themeDimen(R.attr.obdCardRadius), dp(8f))
                setColor(if (v) ColorUtils.blendARGB(panel, accent, 0.14f) else panel)
                setStroke(dp(if (v) 2f else 1f).roundToInt(), if (v) accent else outline)
            }
        }

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        isClickable = true; isFocusable = true
        val p = dp(12f).toInt(); setPadding(dp(14f).toInt(), p, p, p)
        minimumHeight = dp(64f).toInt()
        foreground = TypedValue().let { t -> context.theme.resolveAttribute(android.R.attr.selectableItemBackground, t, true); context.getDrawable(t.resourceId) }
        contentDescription = "${kind.title}. ${kind.detail}"
        addView(glyph, LayoutParams(dp(74f).toInt(), dp(36f).toInt()))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(TextView(context).apply {
                text = kind.title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = context.uiTypeface(600); setTextColor(context.themeColor(R.attr.obdTextPrimary))
            })
            addView(TextView(context).apply {
                text = kind.detail; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(context.themeColor(R.attr.obdTextSecondary))
            })
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f).toInt() })
        chosen = false
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.RadioButton::class.java.name
        info.isCheckable = true; info.isChecked = chosen
    }
}

/** The small diagram of a layout: its dials and where the readings go. */
@SuppressLint("ViewConstructor")
internal class FullGlyphView(context: Context, private val kind: FullDash.Layout) : View(context) {
    private val fg = context.themeColor(R.attr.obdTextPrimary)
    private val accent = context.themeColor(R.attr.obdAccent)
    private val quiet = ColorUtils.blendARGB(context.themeColor(R.attr.obdSurfaceHigh), context.themeColor(R.attr.obdTextSecondary), 0.45f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    var chosen = false
        set(v) { field = v; invalidate() }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / 74f, height / 36f) // drawn on a 74 by 36 grid
        fun dial(cx: Float, cy: Float, r: Float) { paint.color = if (chosen) accent else fg; canvas.drawCircle(cx, cy, r, paint) }
        fun tile(x: Float, y: Float, w: Float, h: Float, main: Boolean = false) {
            paint.color = if (!main) quiet else if (chosen) accent else fg
            box.set(x, y, x + w, y + h); canvas.drawRoundRect(box, 1.5f, 1.5f, paint)
        }
        fun small(cx: Float, cy: Float) { paint.color = quiet; canvas.drawCircle(cx, cy, 7.5f, paint) }
        when (kind) {
            FullDash.Layout.DIAL -> { for (r in 0..2) { tile(1f, 1f + r * 12f, 17f, 9f); tile(56f, 1f + r * 12f, 17f, 9f) }; dial(37f, 18f, 15f) }
            FullDash.Layout.WALL -> { dial(17f, 18f, 15f); for (r in 0..3) { tile(38f, 1f + r * 9f, 16f, 6.5f); tile(57f, 1f + r * 9f, 16f, 6.5f) } }
            FullDash.Layout.SPEED -> { tile(1f, 1f, 72f, 5f, main = true); tile(27f, 10f, 20f, 14f, main = true); for (i in 0..4) tile(1f + i * 14.7f, 28f, 13f, 7f) }
            FullDash.Layout.ROUND -> { dial(37f, 18f, 15f); for (y in listOf(9f, 27f)) { small(10f, y); small(64f, y) } }
            FullDash.Layout.TWIN -> { dial(15f, 18f, 14f); dial(59f, 18f, 14f); for (r in 0..3) tile(31.5f, 2f + r * 8.4f, 11f, 6.4f) }
        }
        canvas.restore()
    }
}
