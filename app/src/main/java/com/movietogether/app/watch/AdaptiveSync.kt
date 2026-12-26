package com.movietogether.app.watch

import kotlin.math.abs

/**
 * Keeps a viewer in step with the host without visible jumps, and learns this phone and network.
 *
 * Small differences are closed by playing a few percent faster or slower. Large ones still need a
 * jump; the time this phone needs to resume after a jump is learned and added to the next one, so the
 * picture lands where the host is and not where the host was. Everything stays on the phone.
 */
class AdaptiveSync {
    sealed interface Action {
        data object None : Action
        data class Speed(val speed: Float) : Action
        data class Jump(val positionMs: Long) : Action
    }

    /** How far ahead a jump aims, learned from where earlier jumps ended up. */
    var resumeDelayMs: Long = 0L
        private set

    var speed: Float = 1f
        private set

    private var measuring = false
    private var lastJumpAtMs = Long.MIN_VALUE / 2

    /**
     * @param positionMs where this phone is, [targetMs] where the host is now, network delay included.
     * Call only while the player is ready and the room is playing.
     */
    fun update(positionMs: Long, targetMs: Long, nowMs: Long): Action {
        val ahead = positionMs - targetMs
        if (measuring) {
            // First reading after a jump: what is left is this phone's own resume delay.
            measuring = false
            if (abs(ahead) < MAX_RESUME_DELAY_MS) {
                resumeDelayMs = (resumeDelayMs - ahead * LEARNING_RATE).toLong().coerceIn(0L, MAX_RESUME_DELAY_MS)
            }
        }
        if (abs(ahead) >= JUMP_MS && nowMs - lastJumpAtMs >= MIN_JUMP_GAP_MS) {
            lastJumpAtMs = nowMs
            measuring = true
            speed = 1f
            return Action.Jump((targetMs + resumeDelayMs).coerceAtLeast(0L))
        }
        val correcting = speed != 1f
        val wanted = when {
            abs(ahead) < (if (correcting) SETTLED_MS else NOTICEABLE_MS) -> 1f
            else -> (1f - ahead / CLOSE_WITHIN_MS).coerceIn(1f - MAX_SPEED_CHANGE, 1f + MAX_SPEED_CHANGE)
        }
        // Changing speed resets the audio path, so tiny changes are not worth it.
        if (wanted == speed || (wanted != 1f && abs(wanted - speed) < MIN_SPEED_STEP)) return Action.None
        speed = wanted
        return Action.Speed(wanted)
    }

    /** Pausing, rejoining or loading a new video starts from normal speed. What was learned stays. */
    fun reset() { speed = 1f; measuring = false }

    companion object {
        const val JUMP_MS = 1_500L
        const val NOTICEABLE_MS = 80L
        const val SETTLED_MS = 25L
        const val MAX_SPEED_CHANGE = 0.06f
        const val MAX_RESUME_DELAY_MS = 3_000L
        const val MIN_JUMP_GAP_MS = 4_000L
        private const val CLOSE_WITHIN_MS = 5_000f
        private const val MIN_SPEED_STEP = 0.01f
        private const val LEARNING_RATE = 0.7f
    }
}

/** Learns how old a host message is on arrival from the quickest recent round trips. */
class RoomLatency {
    private val roundTrips = ArrayDeque<Long>()

    @Synchronized fun record(roundTripMs: Long) {
        if (roundTripMs !in 0..MAX_ROUND_TRIP_MS) return
        roundTrips.addLast(roundTripMs)
        if (roundTrips.size > KEPT) roundTrips.removeFirst()
    }

    /** Slow replies are usually a busy Wi-Fi moment, not distance, so the quickest one counts. */
    @get:Synchronized val oneWayMs: Long get() = (roundTrips.minOrNull() ?: 0L) / 2

    @Synchronized fun clear() = roundTrips.clear()

    private companion object { const val KEPT = 8; const val MAX_ROUND_TRIP_MS = 4_000L }
}
