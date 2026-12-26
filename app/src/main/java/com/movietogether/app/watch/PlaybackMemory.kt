package com.movietogether.app.watch

import android.content.Context
import android.content.SharedPreferences

/** Which positions are worth going back to. */
internal object ResumePolicy {
    private const val MIN_POSITION_MS = 60_000L
    private const val MIN_DURATION_MS = 5 * 60_000L
    private const val END_MARGIN_MS = 60_000L

    /** Songs and short clips simply start over; so does something watched to the credits. */
    fun worthKeeping(positionMs: Long, durationMs: Long): Boolean =
        durationMs >= MIN_DURATION_MS && positionMs >= MIN_POSITION_MS && positionMs < durationMs - END_MARGIN_MS
}

/** Remembers where each video was left. Newest first, limited so it can't grow forever. */
internal class PlaybackMemory(private val prefs: SharedPreferences) {
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    fun positionOf(uri: String): Long =
        if (enabled) decode(prefs.getString(KEY_POSITIONS, null)).firstOrNull { it.first == uri }?.second ?: 0L else 0L

    /** Saves the position if it is worth going back to. */
    fun save(uri: String, positionMs: Long, durationMs: Long) {
        val saved = decode(prefs.getString(KEY_POSITIONS, null))
        val next = updated(saved, uri, positionMs.takeIf { ResumePolicy.worthKeeping(positionMs, durationMs) })
        if (next != saved) prefs.edit().putString(KEY_POSITIONS, encode(next)).apply()
    }

    companion object {
        fun of(context: Context) = PlaybackMemory(context.getSharedPreferences("watching", Context.MODE_PRIVATE))

        private const val KEY_ENABLED = "resumeEnabled"
        private const val KEY_POSITIONS = "resumePositions"
        const val LIMIT = 50

        fun updated(saved: List<Pair<String, Long>>, uri: String, positionMs: Long?): List<Pair<String, Long>> {
            val others = saved.filter { it.first != uri }
            return if (positionMs == null) others else (listOf(uri to positionMs) + others).take(LIMIT)
        }

        // One "position uri" per line: a Uri never contains spaces or line breaks.
        fun encode(items: List<Pair<String, Long>>): String = items.joinToString("\n") { "${it.second} ${it.first}" }

        fun decode(text: String?): List<Pair<String, Long>> = text.orEmpty().lineSequence().mapNotNull { line ->
            val position = line.substringBefore(' ').toLongOrNull()
            val uri = line.substringAfter(' ', "")
            if (position == null || uri.isEmpty()) null else uri to position
        }.toList()
    }
}
