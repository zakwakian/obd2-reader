package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Test

class LogWindowTest {
    @Test fun addsUntilFull() {
        assertEquals(listOf("a"), LogWindow.append(emptyList(), "a", 3))
        assertEquals(listOf("a", "b", "c"), LogWindow.append(listOf("a", "b"), "c", 3))
    }

    @Test fun dropsTheOldestOnceFull() {
        assertEquals(listOf("b", "c", "d"), LogWindow.append(listOf("a", "b", "c"), "d", 3))
    }

    @Test fun trimsALongerListToTheLimit() {
        assertEquals(listOf("d", "e"), LogWindow.append(listOf("a", "b", "c", "d"), "e", 2))
    }

    @Test fun matchesAddingThenTrimming() {
        var fast = emptyList<String>()
        var slow = emptyList<String>()
        for (i in 0 until 500) {
            fast = LogWindow.append(fast, "line $i", 200)
            slow = (slow + "line $i").takeLast(200)
        }
        assertEquals(slow, fast)
    }

    @Test fun leavesTheInputAlone() {
        val before = listOf("a", "b")
        LogWindow.append(before, "c", 2)
        assertEquals(listOf("a", "b"), before)
    }

    @Test fun joinsCodesAboveTheLog() {
        assertEquals(listOf("x", "y"), LogWindow.join(emptyList(), listOf("x", "y")))
        assertEquals(listOf("P0300", "", "x"), LogWindow.join(listOf("P0300"), listOf("x")))
    }
}
