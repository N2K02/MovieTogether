package com.movietogether.app.watch

import java.util.ArrayDeque
import java.util.concurrent.Executor

/**
 * Sends one viewer's room events in order, away from the caller's thread.
 *
 * Playback updates come from the host's screen, and Android refuses network writes there: the write
 * failed and the viewer was dropped from the room. Each viewer also gets its own queue, so one slow
 * phone never delays the others. Only the newest playback position is kept, chat is never skipped.
 */
internal class ViewerOutbox(
    private val executor: Executor,
    private val write: (String) -> Unit,
    private val onFailure: () -> Unit,
) {
    private val messages = ArrayDeque<String>()
    private var playback: String? = null
    private var draining = false
    private var closed = false

    fun postPlayback(payload: String) = post { playback = payload }

    fun postMessage(payload: String) = post { messages.add(payload) }

    private inline fun post(add: () -> Unit) {
        val overflow = synchronized(this) {
            if (closed) return
            add()
            if (messages.size > MAX_WAITING) { closeLocked(); true }
            else {
                if (draining) return
                draining = true
                false
            }
        }
        if (overflow) onFailure() else runCatching { executor.execute(::drain) }.onFailure { fail() }
    }

    private fun drain() {
        while (true) {
            val next = synchronized(this) {
                val value = messages.poll() ?: playback.also { playback = null }
                if (value == null || closed) { draining = false; return }
                value
            }
            try { write(next) } catch (_: Exception) { fail(); return }
        }
    }

    private fun fail() {
        synchronized(this) { if (closed) return; closeLocked() }
        onFailure()
    }

    fun close() = synchronized(this) { closeLocked() }

    private fun closeLocked() { closed = true; messages.clear(); playback = null }

    private companion object { const val MAX_WAITING = 200 }
}
