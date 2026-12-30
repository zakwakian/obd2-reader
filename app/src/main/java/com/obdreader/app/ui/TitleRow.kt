package com.obdreader.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * A page's title with a button at its end. The row is as tall as the title (with the space above it),
 * so the button never pushes the page down. The button reaches up into that space to keep its whole
 * size, and its picture still sits level with the title's words.
 */
class TitleRow(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val title: View get() = getChildAt(0)
    private val button: View get() = getChildAt(1)
    private var buttonTop = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureChildWithMargins(title, widthMeasureSpec, 0, heightMeasureSpec, 0)
        val size = button.layoutParams.height
        val high = maxOf(title.measuredHeight, size)
        val level = (title.paddingTop + title.measuredHeight - title.paddingBottom) / 2 - size / 2
        buttonTop = level.coerceIn(0, high - size)
        // The picture is centred in what the padding leaves, so twice the distance moves it by one.
        val lower = 2 * (level - buttonTop)
        val up = maxOf(-lower, 0); val down = maxOf(lower, 0)
        if (button.paddingTop != down || button.paddingBottom != up) button.setPadding(0, down, 0, up)
        measureChildWithMargins(button, widthMeasureSpec, 0, heightMeasureSpec, 0)
        setMeasuredDimension(getDefaultSize(title.measuredWidth + size, widthMeasureSpec), high)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL; val w = right - left
        title.layout(if (rtl) w - title.measuredWidth else 0, 0, if (rtl) w else title.measuredWidth, title.measuredHeight)
        val x = if (rtl) 0 else w - button.measuredWidth
        button.layout(x, buttonTop, x + button.measuredWidth, buttonTop + button.measuredHeight)
    }
}
