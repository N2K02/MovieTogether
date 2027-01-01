package com.movietogether.app.watch

import kotlin.math.abs

/**
 * Keeps a viewer in step with the host without visible jumps, and learns this phone and network.
 *
 * Small differences are closed by playing a few percent faster or slower. Large ones still need a
 * jump; the time this phone needs to resume after a jump is learned and added to the next one, so the
 * picture lands where the host is and not where the host was. Everything stays on the phone.
 */
class AdaptiveSync(private val nativeEnabled: Boolean = true) {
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
    private val nativeState = LongArray(6)
    var lastUsedNative = false
        private set

    /**
     * @param positionMs where this phone is, [targetMs] where the host is now, network delay included.
     * Call only while the player is ready and the room is playing.
     */
    fun update(positionMs: Long, targetMs: Long, nowMs: Long): Action {
        lastUsedNative = false
        if (nativeEnabled) {
            nativeState[0] = resumeDelayMs
            nativeState[1] = speed.toRawBits().toLong()
            nativeState[2] = if (measuring) 1 else 0
            nativeState[3] = lastJumpAtMs
            if (RoomNative.adapt(nativeState, positionMs, targetMs, nowMs)) {
                val nextSpeed = Float.fromBits(nativeState[1].toInt())
                val action = when (nativeState[4]) {
                    0L -> Action.None
                    1L -> Action.Speed(Float.fromBits(nativeState[5].toInt()))
                    2L -> Action.Jump(nativeState[5])
                    else -> null
                }
                if (action != null && nativeState[0] in 0L..MAX_RESUME_DELAY_MS &&
                    nextSpeed in (1f - MAX_SPEED_CHANGE)..(1f + MAX_SPEED_CHANGE) &&
                    nativeState[2] in 0L..1L &&
                    (action !is Action.Speed || action.speed == nextSpeed) &&
                    (action !is Action.Jump || action.positionMs >= 0)) {
                    resumeDelayMs = nativeState[0]
                    speed = nextSpeed
                    measuring = nativeState[2] == 1L
                    lastJumpAtMs = nativeState[3]
                    lastUsedNative = true
                    return action
                }
            }
        }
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
class RoomLatency(private val nativeEnabled: Boolean = true) {
    // count, eight round-trips and cached one-way latency. JNI borrows only
    // this fixed state under the original monitor; no native handle.
    private val values = LongArray(10)

    @Synchronized fun record(roundTripMs: Long) {
        if (roundTripMs !in 0..MAX_ROUND_TRIP_MS) return
        if (nativeEnabled && RoomNative.latency(values, roundTripMs)) return
        val count = values[0].toInt()
        if (count == KEPT) {
            values.copyInto(values, 1, 2, 9)
            values[8] = roundTripMs
        } else {
            values[count + 1] = roundTripMs
            values[0]++
        }
        var least = Long.MAX_VALUE
        for (i in 1..values[0].toInt()) least = minOf(least, values[i])
        values[9] = least / 2
    }

    @get:Synchronized val oneWayMs: Long get() = values[9]
    @Synchronized fun clear() { values.fill(0) }

    private companion object { const val KEPT = 8; const val MAX_ROUND_TRIP_MS = 4_000L }
}
