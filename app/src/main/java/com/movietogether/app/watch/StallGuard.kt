package com.movietogether.app.watch

/**
 * Pauses the room for a viewer whose video ran out of data and starts it again once they caught up.
 *
 * It learns whom waiting helps: a viewer who keeps stalling has a connection that is simply too slow
 * for this movie, so after [MAX_WAITS] stalls in [WINDOW_MS] the room stops waiting for them for a while.
 */
internal class StallGuard(private val nativeEnabled: Boolean = true) {
    private val waiting = LinkedHashSet<Int>()
    private val stalls = HashMap<Int, LongArray>()

    /** True while the room is paused by this guard and not by a person. */
    val active: Boolean get() = waiting.isNotEmpty()

    /** @return true when the room should pause for this viewer. */
    fun stalled(viewer: Int, playing: Boolean, nowMs: Long): Boolean {
        if (viewer in waiting || (!playing && !active)) return false
        val recent = stalls.getOrPut(viewer) { LongArray(MAX_WAITS + 1) }
        val native = if (nativeEnabled) RoomNative.stall(recent, nowMs) else -1
        if (native == 0) return false
        if (native < 0) {
            val n = recent[0].toInt()
            var first = 0
            while (first < n && nowMs - recent[1 + first] > WINDOW_MS) first++
            val count = n - first
            recent.copyInto(recent, 1, 1 + first, 1 + n)
            if (count >= MAX_WAITS) return false
            recent[1 + count] = nowMs
            recent[0] = (count + 1).toLong()
        }
        waiting.add(viewer)
        return waiting.size == 1
    }

    /** The viewer caught up or left. @return true when nobody is left to wait for. */
    fun caughtUp(viewer: Int): Boolean = waiting.remove(viewer) && waiting.isEmpty()

    /** Somebody pressed play or pause, or the wait took too long. @return true if it was waiting. */
    fun stopWaiting(): Boolean = active.also { waiting.clear() }

    fun reset() { waiting.clear(); stalls.clear() }

    companion object {
        const val MAX_WAITS = 3
        const val WINDOW_MS = 180_000L
        const val LONGEST_WAIT_MS = 20_000L
    }
}
