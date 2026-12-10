package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Test

class ChartPaceTest {
    @Test fun aShortWindowRedrawsEveryFrame() {
        // 10 seconds over 1,000 pixels: 10 ms a pixel, less than a frame, so every frame.
        assertEquals(10L, ChartPace.frameMs(10_000L, 1000f))
    }

    @Test fun longerWindowsRedrawLessOften() {
        assertEquals(30L, ChartPace.frameMs(30_000L, 1000f))
        assertEquals(60L, ChartPace.frameMs(60_000L, 1000f))
    }

    @Test fun neverWaitsLongerThanATenthOfASecond() {
        assertEquals(ChartPace.MAX_FRAME_MS, ChartPace.frameMs(60_000L, 200f))
    }

    @Test fun aChartNotLaidOutYetWaitsTheLongest() {
        assertEquals(ChartPace.MAX_FRAME_MS, ChartPace.frameMs(30_000L, 0f))
        assertEquals(ChartPace.MAX_FRAME_MS, ChartPace.frameMs(0L, 1000f))
    }
}
