package com.obdreader.app.obd

/** How often a scrolling live chart needs redrawing to move smoothly. */
object ChartPace {
    /** The longest wait between redraws while a chart has data: it still redraws ten times a second. */
    const val MAX_FRAME_MS = 100L

    /**
     * How long the line takes to move one pixel across a chart [widthPx] wide showing [windowMs]:
     * 0 means the next frame. A 30-second chart about 1,000 pixels wide redraws every 30 ms.
     */
    fun frameMs(windowMs: Long, widthPx: Float): Long =
        if (widthPx <= 1f || windowMs <= 0L) MAX_FRAME_MS else (windowMs / widthPx).toLong().coerceIn(0L, MAX_FRAME_MS)
}
