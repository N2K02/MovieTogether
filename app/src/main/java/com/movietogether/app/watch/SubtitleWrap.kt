package com.movietogether.app.watch

/** Two similar-length lines, preserving platform capitalization and exact UTF-16 midpoint. */
internal object SubtitleWrap {
    const val LINE = 42
    @JvmStatic private external fun cutNative(text: String): Int
    private val ready by lazy {
        try {
            System.loadLibrary("n2k02_speech_pcm")
            cutNative("a b") == 1
        } catch (_: LinkageError) { false } catch (_: SecurityException) { false }
    }

    /** null: native unsupported; -1: no space. */
    internal fun nativeCut(shown: String): Int? {
        if (shown.length > 16384 || !ready) return null
        val value = try { cutNative(shown) } catch (_: LinkageError) { return null }
            catch (_: SecurityException) { return null }
        return value.takeIf { it == -1 || it in shown.indices && shown[it] == ' ' }
    }

    fun wrap(text: String, nativeEnabled: Boolean = true): String {
        val shown = text.replaceFirstChar { it.uppercase() }
        if (shown.length <= LINE) return shown
        val cut = if (nativeEnabled) nativeCut(shown) else null
        val middle = shown.length / 2
        val position = cut ?: shown.indices.filter { shown[it] == ' ' }
            .minByOrNull { kotlin.math.abs(it - middle) } ?: return shown
        if (position < 0) return shown
        return shown.substring(0, position) + "\n" + shown.substring(position + 1)
    }
}
