package com.movietogether.app.watch

/** Numeric-only room state transitions. Snapshot/clock/wire ownership stay in Kotlin. */
internal object RoomNative {
    val available = try { System.loadLibrary("n2k02_speech_pcm"); true }
        catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    @JvmStatic private external fun hostNative(op: Int, pos: Long, revision: Long, flags: Int,
        wanted: Int, input: Long, out: LongArray): Int
    @JvmStatic private external fun adaptNative(state: LongArray, position: Long, target: Long, now: Long): Int
    @JvmStatic private external fun stallNative(state: LongArray, now: Long): Int
    @JvmStatic private external fun latencyNative(state: LongArray, value: Long): Int

    private val hostScratch = ThreadLocal.withInitial { LongArray(3) }
    private val unchanged = HostResult(null)
    @Volatile var hostUsed = false
        private set
    @Volatile var adaptiveUsed = false
        private set
    @Volatile var stallUsed = false
        private set
    @Volatile var latencyUsed = false
        private set

    /** null means native unavailable/invalid, 0 means intentionally no change. */
    fun host(op: Int, current: PlaybackSnapshot, wanted: Boolean, position: Long,
             actor: String? = null): HostResult? {
        if (!available) return null
        val flags = (if (current.playing) 1 else 0) or
            (if (current.change == "waiting") 2 else 0) or (if (current.change == "resumed") 4 else 0)
        val out = hostScratch.get()!!
        val result = try { hostNative(op, current.positionMs, current.revision, flags,
            if (wanted) 1 else 0, position, out) } catch (_: LinkageError) { -1 }
        if (result == 0) { hostUsed = true; return unchanged }
        if (result != 1 || out[0] < 0 || current.revision == Long.MAX_VALUE ||
            out[1] != current.revision + 1 || out[2] !in 0L..1L) return null
        val playing = out[2] == 1L
        val base = current.copy(positionMs = out[0], revision = out[1], playing = playing)
        val snapshot = when (op) {
            0 -> base.copy(changedBy = PlaybackRules.displayName(actor.orEmpty()), change = if (playing) "resumed" else "paused")
            1, 4 -> base
            2 -> base.copy(changedBy = actor, change = if (playing) null else "waiting")
            3 -> base.copy(changedBy = null, change = "finished")
            else -> return null
        }
        hostUsed = true
        return HostResult(snapshot)
    }
    data class HostResult(val value: PlaybackSnapshot?)

    fun adapt(state: LongArray, position: Long, target: Long, now: Long): Boolean {
        if (!available) return false
        val ok = try { adaptNative(state, position, target, now) == 1 } catch (_: LinkageError) { false }
        if (ok) adaptiveUsed = true
        return ok
    }

    fun stall(state: LongArray, now: Long): Int {
        if (!available) return -1
        val result = try { stallNative(state, now) } catch (_: LinkageError) { -1 }
        if (result in 0..1) stallUsed = true
        return result
    }

    fun latency(state: LongArray, value: Long): Boolean {
        if (!available) return false
        val ok = try { latencyNative(state, value) == 1 } catch (_: LinkageError) { false }
        if (ok) latencyUsed = true
        return ok
    }
}
