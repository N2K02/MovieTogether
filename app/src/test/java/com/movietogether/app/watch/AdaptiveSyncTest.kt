package com.movietogether.app.watch

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveSyncTest {
    /** A pretend phone that needs [resumeMs] after every jump before the video moves again. */
    private class Phone(var position: Double, val resumeMs: Long, val clockError: Double = 0.0) {
        var speed = 1f; var stalledUntil = 0L; var jumps = 0
        fun advance(now: Long, step: Long) {
            val from = maxOf(now - step, stalledUntil)
            if (now > from) position += (now - from) * speed * (1 + clockError)
        }
    }

    /** Runs the room for [seconds] and returns how far apart both phones are in the last ten seconds. */
    private fun watch(phone: Phone, sync: AdaptiveSync, seconds: Int, hostJumps: Map<Int, Long> = emptyMap()): Long {
        var host = 60_000L
        var worst = 0L
        for (tick in 1..seconds * 2) {
            val now = tick * 500L
            host += 500L + (if (tick % 2 == 0) hostJumps[tick / 2] ?: 0L else 0L)
            phone.advance(now, 500L)
            if (tick > (seconds - 10) * 2) worst = maxOf(worst, abs(phone.position.toLong() - host))
            if (now < phone.stalledUntil) continue
            when (val action = sync.update(phone.position.toLong(), host, now)) {
                is AdaptiveSync.Action.Jump -> {
                    phone.position = action.positionMs.toDouble(); phone.speed = 1f
                    phone.jumps++; phone.stalledUntil = now + phone.resumeMs
                }
                is AdaptiveSync.Action.Speed -> phone.speed = action.speed
                AdaptiveSync.Action.None -> Unit
            }
        }
        return worst
    }

    @Test fun aSmallGapClosesWithoutAnyJump() {
        val phone = Phone(60_000.0 - 900, resumeMs = 700)
        assertTrue(watch(phone, AdaptiveSync(), 60) < 100)
        assertEquals(0, phone.jumps)
        assertEquals(1f, phone.speed)
    }

    @Test fun aheadIsClosedBySlowingDown() {
        val sync = AdaptiveSync()
        val action = sync.update(61_000, 60_000, 1_000)
        assertTrue(action is AdaptiveSync.Action.Speed && action.speed < 1f)
        assertTrue(sync.speed >= 1f - AdaptiveSync.MAX_SPEED_CHANGE)
    }

    @Test fun joiningLateLandsInStepAfterOneJump() {
        val phone = Phone(0.0, resumeMs = 900)
        assertTrue(watch(phone, AdaptiveSync(), 60) < 100)
        assertEquals(1, phone.jumps)
    }

    @Test fun itLearnsHowLongThisPhoneNeedsAfterAJump() {
        val sync = AdaptiveSync()
        val phone = Phone(0.0, resumeMs = 1_200)
        val gap = watch(phone, sync, 180, hostJumps = mapOf(30 to 600_000L, 60 to -300_000L, 90 to 900_000L))
        assertTrue("gap $gap", gap < 100)
        assertTrue("learned ${sync.resumeDelayMs}", sync.resumeDelayMs in 900L..1_700L)
        assertEquals(4, phone.jumps)
    }

    @Test fun aSlowClockIsCorrectedForGood() {
        val phone = Phone(60_000.0, resumeMs = 500, clockError = -0.002)
        assertTrue(watch(phone, AdaptiveSync(), 600) < 120)
        assertEquals(0, phone.jumps)
    }

    @Test fun itDoesNotKeepJumpingOnAPhoneThatCannotFollow() {
        val sync = AdaptiveSync()
        var jumps = 0
        for (tick in 1..20) if (sync.update(0L, 100_000L, tick * 500L) is AdaptiveSync.Action.Jump) jumps++
        assertTrue("jumps $jumps", jumps <= 3)
    }

    @Test fun pausingGoesBackToNormalSpeed() {
        val sync = AdaptiveSync()
        sync.update(59_000, 60_000, 1_000)
        sync.reset()
        assertEquals(1f, sync.speed)
    }

    @Test fun latencyUsesTheQuickestRecentReply() {
        val latency = RoomLatency()
        assertEquals(0L, latency.oneWayMs)
        listOf(300L, 40L, 900L, -5L, 60_000L).forEach(latency::record)
        assertEquals(20L, latency.oneWayMs)
        repeat(8) { latency.record(200L) } // The phone moved to a slower network.
        assertEquals(100L, latency.oneWayMs)
        latency.clear()
        assertEquals(0L, latency.oneWayMs)
    }
}
