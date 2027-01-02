package com.movietogether.app.watch

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class RoomNativeDomainTest {
    @Test fun hostRevisionTransitionsMatchManaged() {
        val rng = Random(413)
        var state = PlaybackSnapshot()
        repeat(8000) {
            val position = rng.nextLong(-10, 999999)
            val play = rng.nextBoolean()
            val op = rng.nextInt(5)
            fun apply(native: Boolean) = when (op) {
                0 -> PlaybackRules.control(state, play, " synthetic ", position, native)
                1 -> PlaybackRules.seek(state, position, native)
                2 -> PlaybackRules.automatic(state, play, position, "synthetic", native)
                3 -> PlaybackRules.finish(state, position, native)
                else -> PlaybackRules.periodic(state, position, native)
            }
            val expected = apply(false)
            assertEquals("op=$op state=$state", expected, apply(true))
            if (expected != null) state = expected
        }
        val max = PlaybackSnapshot(positionMs = 4, revision = Long.MAX_VALUE, playing = true)
        assertEquals(PlaybackRules.seek(max, 5, false), PlaybackRules.seek(max, 5, true))
        assertEquals(RoomNative.available, RoomNative.hostUsed)
    }

    @Test fun adaptiveActionsAndStateMatchManagedAcrossResetAndClock() {
        val rng = Random(175)
        val a = AdaptiveSync(); val b = AdaptiveSync(false)
        var now = 0L
        repeat(10000) {
            if (it % 123 == 0) { a.reset(); b.reset() }
            now += rng.nextLong(0, 1100)
            val target = rng.nextLong(10000, 1000000)
            val position = target + rng.nextLong(-4000, 4001)
            assertEquals(b.update(position,target,now), a.update(position,target,now))
            assertEquals(b.resumeDelayMs, a.resumeDelayMs)
            assertEquals(b.speed, a.speed, 0f)
            assertEquals(RoomNative.available,a.lastUsedNative)
        }
    }

    @Test fun stallsAndLatencyMatchManagedThroughMultipleViewers() {
        val rng = Random(173)
        val a = StallGuard(); val b = StallGuard(false)
        val la = RoomLatency(); val lb = RoomLatency(false)
        var now = 0L
        repeat(10000) {
            now += rng.nextLong(0,10000)
            val who = rng.nextInt(8); val playing = rng.nextBoolean()
            when (rng.nextInt(6)) {
                0,1,2 -> assertEquals(b.stalled(who,playing,now),a.stalled(who,playing,now))
                3 -> assertEquals(b.caughtUp(who),a.caughtUp(who))
                4 -> assertEquals(b.stopWaiting(),a.stopWaiting())
                5 -> {a.reset();b.reset()}
            }
            assertEquals(b.active,a.active)
            val trip = rng.nextLong(-5,4010)
            la.record(trip);lb.record(trip)
            if (it % 123 == 0) {la.clear();lb.clear()}
            assertEquals(lb.oneWayMs,la.oneWayMs)
        }
        assertEquals(RoomNative.available,RoomNative.stallUsed)
        assertEquals(RoomNative.available,RoomNative.latencyUsed)
    }
}
