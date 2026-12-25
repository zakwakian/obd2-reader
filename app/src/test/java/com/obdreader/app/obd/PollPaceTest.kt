package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PollPaceTest {
    @Test fun rushesWhileATabShowsChosenReadings() {
        assertEquals(PollPace.FOCUSED_REST_MS, PollPace.restMs(focused = true, watched = true, recording = false, roundMs = 50))
    }

    @Test fun usualRestWhileWatchedWithoutAFocus() {
        assertEquals(PollPace.REST_MS, PollPace.restMs(focused = false, watched = true, recording = false, roundMs = 50))
    }

    @Test fun aFocusLeftBehindDoesNotRushWhenNobodyWatches() {
        // The app went to the background on the Graphs tab: nobody sees the graphs, so no rush.
        assertEquals(150L, PollPace.restMs(focused = true, watched = false, recording = false, roundMs = 50))
    }

    @Test fun recordingKeepsTheUsualPaceWithTheScreenOff() {
        assertEquals(PollPace.REST_MS, PollPace.restMs(focused = false, watched = false, recording = true, roundMs = 50))
    }

    @Test fun easesOffToAboutFiveRoundsASecondWhenNobodyWatches() {
        assertEquals(150L, PollPace.restMs(focused = false, watched = false, recording = false, roundMs = 50))
        assertEquals(120L, PollPace.restMs(focused = false, watched = false, recording = false, roundMs = 80))
    }

    @Test fun aSlowRoundStillGetsTheUsualRest() {
        // K-line cars take longer than the whole round already: never less rest than usual.
        assertEquals(PollPace.REST_MS, PollPace.restMs(focused = false, watched = false, recording = false, roundMs = 400))
        assertEquals(PollPace.REST_MS, PollPace.restMs(focused = false, watched = false, recording = false, roundMs = 180))
    }

    @Test fun aClockGoingBackwardsIsTreatedAsAnInstantRound() {
        assertEquals(PollPace.UNWATCHED_ROUND_MS, PollPace.restMs(focused = false, watched = false, recording = false, roundMs = -5))
    }

    @Test fun aTimedRunAsksTheSpeedEveryRound() {
        val all = Pids.dashboard
        val rounds = (0 until all.size - 1).map { PollPace.timedRound(all, it)!! }
        assertTrue(rounds.all { it.size == 2 && it[0].number == Pids.SPEED && it[1].number != Pids.SPEED })
        // Every other reading still gets its turn.
        assertEquals(all.map { it.hex }.toSet(), rounds.flatten().map { it.hex }.toSet())
        assertEquals(null, PollPace.timedRound(all.filter { it.number != Pids.SPEED }, 0))
        assertEquals(1, PollPace.timedRound(all.filter { it.number == Pids.SPEED }, 3)!!.size)
    }

    private fun pids(vararg hex: String) = hex.map { Pids.byHex(it)!! }
    private val extras = pids("06", "07", "42", "5E")

    @Test fun extraReadingsOnTheCarsScreenAreReadWithoutBeingAFocus() {
        assertEquals(listOf("07"), PollPace.extrasNow(extras, emptyList(), emptySet(), setOf("0D", "0C", "07", "SCVT"), everyRound = true).map { it.hex })
        // A car that answers one at a time gets them on the slow turns only.
        assertTrue(PollPace.extrasNow(extras, emptyList(), emptySet(), setOf("07"), everyRound = false).isEmpty())
    }

    @Test fun extraReadingsOnThePhoneAreReadEveryRound() {
        assertEquals(listOf("42"), PollPace.extrasNow(extras, emptyList(), setOf("42", "0C"), emptySet(), everyRound = false).map { it.hex })
    }

    @Test fun anExtraReadingIsNeverAskedTwiceInARound() {
        val got = PollPace.extrasNow(extras, pids("06", "07"), setOf("06"), setOf("06", "07"), everyRound = true).map { it.hex }
        assertEquals(listOf("06", "07"), got)
        // Those taking turns still get theirs with nothing showing them.
        assertEquals(listOf("5E"), PollPace.extrasNow(extras, pids("5E"), emptySet(), emptySet(), everyRound = true).map { it.hex })
    }
}
