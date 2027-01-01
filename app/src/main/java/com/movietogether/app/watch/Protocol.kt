package com.movietogether.app.watch

import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64

/** External infrastructure is deliberately not used. These addresses are NOT universal internet links. */
data class RoomAddress(val host: String, val port: Int, val token: String, val secure: Boolean = false) {
    init {
        require(host.matches(Regex("[a-zA-Z0-9.:-]{1,253}"))) { "Invalid host" }
        require(port in 1..65535) { "Invalid port" }
        require(token.matches(Regex("[A-Za-z0-9_-]{24,128}"))) { "Invalid room key" }
    }
    val baseUrl: String get() = (if (secure) "https://" else "http://") +
        (if (host.contains(':')) "[$host]:$port" else "$host:$port")
    val mediaUrl: String get() = "$baseUrl/media"
    val wsUrl: String get() = baseUrl.replaceFirst("https:", "wss:").replaceFirst("http:", "ws:") + "/ws"
    val browserUrl: String get() = "$baseUrl/join/$token"
    val appLink: String get() = "movietogether://join?host=$host&port=$port&key=$token" +
        if (secure) "&secure=1" else ""

    companion object {
        fun parse(text: String): RoomAddress {
            val uri = URI(text.trim())
            return when (uri.scheme?.lowercase()) {
                "movietogether" -> {
                    require(uri.host == "join") { "Invalid invitation" }
                    val pairs = uri.rawQuery.orEmpty().split('&').mapNotNull {
                        val ix = it.indexOf('=')
                        if (ix <= 0) null else it.substring(0, ix) to URLDecoder.decode(it.substring(ix + 1), "UTF-8")
                    }.toMap()
                    RoomAddress(pairs.getValue("host"), pairs["port"]?.toIntOrNull() ?: 8787,
                        pairs.getValue("key"), pairs["secure"] == "1")
                }
                "http", "https" -> {
                    require(uri.userInfo == null && uri.rawQuery.isNullOrEmpty() && uri.fragment == null) {
                        "Invalid invitation"
                    }
                    val part = uri.path?.split('/') ?: emptyList()
                    require(part.size == 3 && part[1] == "join") { "Not a MovieTogether invitation" }
                    val secure = uri.scheme.equals("https", ignoreCase = true)
                    RoomAddress(requireNotNull(uri.host),
                        if (uri.port > 0) uri.port else if (secure) 443 else 80,
                        part[2], secure)
                }
                else -> error("Use a MovieTogether invitation or direct HTTP room link")
            }
        }
        fun newToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}

data class PlaybackSnapshot(
    val positionMs: Long = 0,
    val playing: Boolean = false,
    val revision: Long = 0,
    val changedBy: String? = null,
    val change: String? = null,
    // Local monotonic time when this position was observed, never serialized over the wire.
    val observedAtElapsedMs: Long = 0L,
)

/** Deterministic, host-owned playback changes; names are display labels, not authenticated identities. */
object PlaybackRules {
    fun displayName(name: String): String = name.trim().take(30).ifBlank { "Guest" }

    /**
     * What the name box holds. While someone types, their letters count: the saved name follows a moment
     * later, and putting it back into the box would swallow the letters typed since.
     */
    fun nameInBox(typing: Boolean, typed: String, saved: String): String = if (typing) typed else saved

    fun control(current: PlaybackSnapshot, playing: Boolean, actor: String, positionMs: Long, nativeEnabled: Boolean = true): PlaybackSnapshot? {
        if (nativeEnabled) RoomNative.host(0, current, playing, positionMs, actor)?.let { return it.value }
        if (current.playing == playing) return null
        return current.copy(
            positionMs = positionMs.coerceAtLeast(0),
            playing = playing,
            revision = current.revision + 1,
            changedBy = displayName(actor),
            change = if (playing) RESUMED else "paused",
        )
    }

    fun seek(current: PlaybackSnapshot, positionMs: Long, nativeEnabled: Boolean = true): PlaybackSnapshot? {
        if (nativeEnabled) RoomNative.host(1, current, current.playing, positionMs)?.let { return it.value }
        val newPosition = positionMs.coerceAtLeast(0)
        if (current.positionMs == newPosition) return null
        // A seek should not overwrite who last paused/resumed the room.
        return current.copy(positionMs = newPosition, revision = current.revision + 1)
    }

    /** The room pauses or resumes by itself because a viewer's video ran out of data. */
    fun automatic(current: PlaybackSnapshot, playing: Boolean, positionMs: Long, waitingFor: String?, nativeEnabled: Boolean = true): PlaybackSnapshot? {
        if (nativeEnabled) RoomNative.host(2, current, playing, positionMs, waitingFor)?.let { return it.value }
        // It only takes back its own pause: a movie that ended or a person's pause stays as it is.
        return if (current.playing == playing || (playing && current.change != WAITING)) null else current.copy(
            positionMs = positionMs.coerceAtLeast(0), playing = playing,
            revision = current.revision + 1, changedBy = waitingFor,
            change = if (playing) null else WAITING,
        )
    }

    /** The movie ran out, perhaps just as the room paused for someone. Nobody paused it, so nobody is named. */
    fun finish(current: PlaybackSnapshot, positionMs: Long, nativeEnabled: Boolean = true): PlaybackSnapshot? {
        if (nativeEnabled) RoomNative.host(3, current, false, positionMs)?.let { return it.value }
        return if (!current.playing && current.change != WAITING) null else current.copy(
            positionMs = positionMs.coerceAtLeast(0), playing = false,
            revision = current.revision + 1, changedBy = null, change = "finished",
        )
    }

    /** Authoritative host position correction, preserving attribution and suppressing insignificant revisions. */
    fun periodic(current: PlaybackSnapshot, positionMs: Long, nativeEnabled: Boolean = true): PlaybackSnapshot? {
        if (nativeEnabled) RoomNative.host(4, current, current.playing, positionMs)?.let { return it.value }
        if (!current.playing) return null
        val next = positionMs.coerceAtLeast(0)
        if (kotlin.math.abs(next - current.positionMs) < 300L) return null
        return current.copy(positionMs = next, revision = current.revision + 1)
    }

    /** Only a person who presses Play after the end starts the movie again; the room never does so by itself. */
    fun startsOver(current: PlaybackSnapshot, ended: Boolean): Boolean =
        ended && current.playing && current.change == RESUMED

    private const val WAITING = "waiting"
    private const val RESUMED = "resumed"
}

data class ChatEntry(
    val sender: String,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val mine: Boolean = false,
)

data class HostStatus(
    val running: Boolean = false,
    val title: String = "",
    val address: RoomAddress? = null,
    val viewers: Int = 0,
    val error: String? = null,
)

data class GuestStatus(
    val connected: Boolean = false,
    /** The room was open and is being reopened: keep the video on screen meanwhile. */
    val reconnecting: Boolean = false,
    val error: String? = null,
)
