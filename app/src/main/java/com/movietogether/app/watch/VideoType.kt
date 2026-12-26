package com.movietogether.app.watch

/** The type announced to viewers for the chosen video. */
internal object VideoType {
    fun of(reported: String?, name: String): String {
        val type = reported?.lowercase()?.substringBefore(';')?.trim()
        if (type != null && type.startsWith("video/") && type != "video/*") return type
        return when (name.substringAfterLast('.', "").lowercase()) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts", "m2ts", "mts" -> "video/mp2t"
            "avi" -> "video/x-msvideo"
            "3gp" -> "video/3gpp"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }
    }
}

/** "1:02:03" for long movies, "2:03" for short ones. */
internal fun watchTime(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1_000L
    val h = total / 3_600; val m = total % 3_600 / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, h, m, s)
    else "%d:%02d".format(java.util.Locale.ROOT, m, s)
}
