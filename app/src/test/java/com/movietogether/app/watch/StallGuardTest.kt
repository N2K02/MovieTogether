package com.movietogether.app.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallGuardTest {
    @Test fun theRoomWaitsForEveryoneWhoStalled() {
        val guard = StallGuard()
        assertTrue(guard.stalled(1, playing = true, nowMs = 0))
        assertFalse("already waiting", guard.stalled(2, playing = false, nowMs = 10))
        assertFalse(guard.caughtUp(1))
        assertTrue(guard.caughtUp(2))
        assertFalse(guard.active)
    }

    @Test fun aStallWhileSomeonePausedTheRoomChangesNothing() {
        val guard = StallGuard()
        assertFalse(guard.stalled(1, playing = false, nowMs = 0))
        assertFalse("must not start a room a person paused", guard.caughtUp(1))
    }

    @Test fun aHopelessConnectionStopsHoldingEveryoneUp() {
        val guard = StallGuard()
        repeat(StallGuard.MAX_WAITS) {
            assertTrue(guard.stalled(1, true, it * 1_000L)); assertTrue(guard.caughtUp(1))
        }
        assertFalse(guard.stalled(1, true, 5_000L))
        assertTrue("others are still waited for", guard.stalled(2, true, 5_000L))
        guard.caughtUp(2)
        assertTrue("and later it gets another chance", guard.stalled(1, true, StallGuard.WINDOW_MS + 5_000L))
    }

    @Test fun aPersonsChoiceEndsTheWait() {
        val guard = StallGuard()
        guard.stalled(1, true, 0)
        assertTrue(guard.stopWaiting())
        assertFalse("the late reply must not press play", guard.caughtUp(1))
        assertFalse(guard.stopWaiting())
    }

    @Test fun automaticPauseNamesWhoItIsForAndResumesCleanly() {
        val playing = PlaybackSnapshot(1_000, playing = true, revision = 4)
        val waiting = PlaybackRules.automatic(playing, false, 5_000, "Sam")!!
        assertEquals("waiting", waiting.change)
        assertEquals("Sam", waiting.changedBy)
        val going = PlaybackRules.automatic(waiting, true, 5_000, null)!!
        assertNull(going.changedBy)
        assertEquals(6L, going.revision)
        assertNull(PlaybackRules.automatic(going, true, 5_000, null))
    }

    @Test fun theEndOfTheMovieStopsTheRoomWithoutBlamingAnyone() {
        val end = PlaybackRules.finish(PlaybackSnapshot(1, playing = true, revision = 1, changedBy = "Sam"), 90_000)!!
        assertFalse(end.playing)
        assertNull(end.changedBy)
        assertEquals(90_000L, end.positionMs)
        assertNull(PlaybackRules.finish(end, 90_000))
    }
}
