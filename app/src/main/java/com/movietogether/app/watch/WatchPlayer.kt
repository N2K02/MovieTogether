package com.movietogether.app.watch

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.movietogether.app.RoomPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

/** True while the video fills the screen inside the app, as opposed to picture-in-picture. */
val LocalFullscreen = staticCompositionLocalOf { false }

/**
 * Play/pause controls are shared for every participant; the host serializes changes.
 * Seek controls stay on the host. Display names aren't authenticated identities.
 */
@OptIn(UnstableApi::class)
@Composable
fun WatchPlayer(uri: Uri, isHost: Boolean, address: RoomAddress?, displayName: String,
    inPictureInPicture: Boolean = false, onFullscreen: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val fullscreen = LocalFullscreen.current
    val snapshot by RoomRuntime.playback.collectAsState()
    val memory = remember(context) { PlaybackMemory.of(context) }
    val sync = remember(uri, address) { AdaptiveSync() }
    val player = remember(uri, isHost, address) {
        val instance = ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        if (!isHost && address != null) {
            val factory = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(8_000)
                .setReadTimeoutMs(15_000)
                .setDefaultRequestProperties(mapOf("Authorization" to "Bearer ${address.token}"))
            instance.setMediaSource(
                ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(uri)),
            )
        } else {
            instance.setMediaItem(MediaItem.fromUri(uri))
        }
        instance.prepare()
        instance
    }
    var playbackState by remember(player) { mutableIntStateOf(player.playbackState) }
    var problem by remember(player) { mutableStateOf<PlaybackException?>(null) }
    var positionMs by remember(player) { mutableLongStateOf(0L) }
    var durationMs by remember(player) { mutableLongStateOf(0L) }
    var ratio by remember(player) { mutableFloatStateOf(16f / 9f) }

    val currentDisplayName by rememberUpdatedState(displayName)
    fun savePlace() {
        if (isHost && player.duration > 0) memory.save(uri.toString(), player.currentPosition, player.duration)
    }
    fun jumpTo(target: Long) {
        val safe = target.coerceIn(0L, if (durationMs > 0) durationMs else Long.MAX_VALUE)
        player.seekTo(safe)
        positionMs = safe
        RoomRuntime.hostSeekTo(safe)
    }

    DisposableEffect(player) {
        // Someone took a call or unplugged their headphones: pause everyone instead of losing a scene.
        fun pauseForEveryone() {
            if (RoomRuntime.playback.value.playing) {
                RoomRuntime.requestPlayback(false, currentDisplayName, if (isHost) player.currentPosition else null)
            }
        }
        val listener = object : Player.Listener {
            override fun onEvents(source: Player, events: Player.Events) {
                playbackState = source.playbackState
                positionMs = source.currentPosition
                durationMs = source.duration.coerceAtLeast(0L)
            }
            override fun onPlayerErrorChanged(error: PlaybackException?) { problem = error }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    ratio = (size.width * size.pixelWidthHeightRatio / size.height).coerceIn(0.8f, 2.4f)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (isHost && state == Player.STATE_ENDED) {
                    savePlace()
                    RoomRuntime.hostFinished(player.duration)
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) pauseForEveryone()
            }
            override fun onPlaybackSuppressionReasonChanged(reason: Int) {
                if (reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) pauseForEveryone()
            }
        }
        player.addListener(listener)
        // Continue where this movie was left, but only before the room has a position of its own.
        if (isHost && RoomRuntime.playback.value.revision == 0L) {
            memory.positionOf(uri.toString()).takeIf { it > 0 }?.let(::jumpTo)
        }
        onDispose {
            savePlace()
            player.removeListener(listener)
            // Don't let guests carry on playing after the host leaves the player screen.
            if (isHost && RoomRuntime.playback.value.playing) {
                RoomRuntime.requestPlayback(false, currentDisplayName, player.currentPosition)
            }
            player.release()
        }
    }

    // Shared pause/play controls already broadcast immediately. Only send
    // periodic clock corrections while playback is actually advancing.
    if (isHost && snapshot.playing) {
        LaunchedEffect(player) {
            var ticks = 0
            while (isActive) {
                RoomRuntime.hostPlayback(player.currentPosition)
                if (++ticks % 15 == 0) savePlace()
                delay(1_000)
            }
        }
    }

    LaunchedEffect(player, snapshot.revision) {
        if (snapshot.revision > 0) {
            if (isHost) {
                // As it is now, not as last drawn: the movie may have ended in between.
                if (PlaybackRules.startsOver(RoomRuntime.playback.value, player.playbackState == Player.STATE_ENDED)) {
                    jumpTo(0L) // "Play all" after the end starts the movie again.
                } else if (abs(player.currentPosition - snapshot.positionMs) >= PlaybackSyncPolicy.DRIFT_TOLERANCE_MS) {
                    player.seekTo(snapshot.positionMs)
                }
            } else if (!snapshot.playing) {
                sync.reset()
                player.setPlaybackSpeed(1f)
                // Everyone looks at the same picture while paused.
                if (abs(player.currentPosition - snapshot.positionMs) >= PAUSED_TOLERANCE_MS) {
                    player.seekTo(snapshot.positionMs)
                }
            }
            if (player.playWhenReady != snapshot.playing) {
                player.playWhenReady = snapshot.playing
            }
        }
    }

    // Keeps this phone in step between host messages. Small differences are closed by playing slightly
    // faster or slower; jumps are only for large ones, and never while the video is still loading.
    if (!isHost && snapshot.playing) {
        LaunchedEffect(player) {
            var loggedNativeSync = false
            while (isActive) {
                val current = RoomRuntime.playback.value
                if (current.revision > 0 && RoomRuntime.guest.value.connected) {
                    val now = SystemClock.elapsedRealtime()
                    val target = PlaybackSyncPolicy.targetPosition(current, now) + RoomRuntime.latency.oneWayMs
                    if (player.playbackState == Player.STATE_READY) {
                        if (player.playWhenReady != current.playing) player.playWhenReady = current.playing
                        if (player.isPlaying) {
                            val action = sync.update(player.currentPosition, target, now)
                            if (!loggedNativeSync && sync.lastUsedNative) {
                                loggedNativeSync = true
                                android.util.Log.i("RoomNative", "Rust adaptive viewer reducer used")
                            }
                            when (action) {
                                is AdaptiveSync.Action.Jump -> {
                                    player.setPlaybackSpeed(1f)
                                    player.seekTo(action.positionMs)
                                }
                                is AdaptiveSync.Action.Speed -> player.setPlaybackSpeed(action.speed)
                                AdaptiveSync.Action.None -> Unit
                            }
                        }
                    } else if (player.playbackState == Player.STATE_ENDED && target < player.duration - 2_000L) {
                        player.seekTo(target) // The host started again.
                    }
                }
                delay(500L)
            }
        }
        // Tell the room when this phone runs out of video, so it can wait.
        var started by remember(player) { mutableStateOf(false) }
        LaunchedEffect(player, playbackState) {
            if (playbackState == Player.STATE_READY) started = true
            if (started && playbackState == Player.STATE_BUFFERING) {
                delay(1_500L)
                RoomRuntime.reportStall(true, currentDisplayName)
            }
        }
    }
    if (!isHost) LaunchedEffect(player, playbackState) {
        // At the end there is nothing left to load either.
        if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) {
            RoomRuntime.reportStall(false, currentDisplayName)
        }
    }

    // A dropped connection to the host fixes itself; a video this phone can't play doesn't.
    val streamLost = problem?.errorCode in 2_000..2_999
    LaunchedEffect(problem) {
        if (problem != null && !isHost && streamLost) {
            var attempt = 1
            while (isActive) {
                delay(PlaybackSyncPolicy.reconnectDelayMs(attempt++))
                player.prepare()
                delay(8_000L)
            }
        }
    }

    // The clock on screen only needs to move while something is playing and visible.
    if (snapshot.playing && (!inPictureInPicture || fullscreen)) LaunchedEffect(player) {
        while (isActive) { positionMs = player.currentPosition; delay(500L) }
    }

    val subtitles by RoomSubtitles.state.collectAsState()
    var showSubtitles by remember { mutableStateOf(RoomPreferences.showSubtitles(context)) }

    var showControls by remember { mutableStateOf(true) }
    if (fullscreen && showControls && snapshot.playing) LaunchedEffect(Unit) { delay(3_500L); showControls = false }

    Box(
        contentAlignment = Alignment.Center,
        modifier = (if (inPictureInPicture) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().aspectRatio(ratio.coerceAtLeast(1f)))
            .background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, null, enabled = fullscreen) { showControls = !showControls },
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = false
                    isClickable = false
                }
            },
            update = {
                if (it.player !== player) it.player = player
                if (it.useController) it.useController = false
                it.keepScreenOn = snapshot.playing
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (showSubtitles && subtitles.cues.isNotEmpty()) SubtitleLine(
            subtitles.cues, snapshot.playing, { player.currentPosition },
            when {
                fullscreen -> MaterialTheme.typography.titleLarge
                inPictureInPicture -> MaterialTheme.typography.labelSmall
                else -> MaterialTheme.typography.bodyMedium
            },
            Modifier.align(Alignment.BottomCenter).padding(bottom = if (fullscreen && showControls) 72.dp else 8.dp),
        )
        if (playbackState == Player.STATE_BUFFERING && problem == null) CircularProgressIndicator(color = Color.White)
        if (fullscreen && showControls) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                IconButton(onClick = {
                    RoomRuntime.requestPlayback(!snapshot.playing, displayName, if (isHost) player.currentPosition else null)
                }) {
                    Icon(if (snapshot.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (snapshot.playing) "Pause all" else "Play all")
                }
                Text(watchTime(positionMs), style = MaterialTheme.typography.labelMedium)
                SeekBar(positionMs, durationMs, isHost, ::jumpTo, Modifier.weight(1f))
                Text(watchTime(durationMs), style = MaterialTheme.typography.labelMedium)
                IconButton(onClick = { onFullscreen(false) }) {
                    Icon(Icons.Rounded.FullscreenExit, contentDescription = "Leave full screen")
                }
            }
        }
    }
    if (!inPictureInPicture) Column {
        SeekBar(positionMs, durationMs, isHost, ::jumpTo, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(watchTime(positionMs), style = MaterialTheme.typography.labelMedium)
            Text(if (durationMs > 0) watchTime(durationMs) else "", style = MaterialTheme.typography.labelMedium)
        }
    }
    if (!inPictureInPicture) Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isHost) {
            IconButton(onClick = { jumpTo(player.currentPosition - 10_000L) }) {
                Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 seconds")
            }
        }
        Button(onClick = {
            RoomRuntime.requestPlayback(!snapshot.playing, displayName,
                if (isHost) player.currentPosition else null)
        }) {
            Icon(
                if (snapshot.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
            )
            Spacer(Modifier.width(6.dp))
            Text(if (snapshot.playing) "Pause all" else "Play all")
        }
        if (isHost) {
            IconButton(onClick = { jumpTo(player.currentPosition + 10_000L) }) {
                Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds")
            }
        }
        if (subtitles.cues.isNotEmpty()) IconButton(onClick = {
            showSubtitles = !showSubtitles
            RoomPreferences.setShowSubtitles(context, showSubtitles)
        }) {
            Icon(if (showSubtitles) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
                contentDescription = if (showSubtitles) "Hide subtitles" else "Show subtitles")
        }
        IconButton(onClick = { showControls = true; onFullscreen(true) }) {
            Icon(Icons.Rounded.Fullscreen, contentDescription = "Full screen")
        }
    }
    if (!inPictureInPicture) problem?.let {
        Text(
            if (streamLost && !isHost) "The video connection dropped. Trying again…"
            else if (streamLost) "The video file can't be read any more."
            else "This phone can't play this video format.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = { player.prepare() }) { Text("Try again") }
    }
    if (!inPictureInPicture) Text(
        when {
            snapshot.change == "waiting" && !snapshot.playing -> "Waiting for ${snapshot.changedBy} to catch up"
            snapshot.change == "finished" && !snapshot.playing -> "The movie has ended"
            snapshot.changedBy != null && snapshot.playing -> "Resumed by ${snapshot.changedBy}"
            snapshot.changedBy != null && !snapshot.playing -> "Paused by ${snapshot.changedBy}"
            snapshot.playing -> "Playing together"
            else -> "Ready to watch"
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!isHost && !inPictureInPicture) Text(
        "Anyone can pause or resume. The host chooses the scene.",
        style = MaterialTheme.typography.bodySmall,
    )
}

private const val PAUSED_TOLERANCE_MS = 150L

/** The host drags it to move everyone; viewers only see how far the movie is. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, enabled: Boolean, onSeek: (Long) -> Unit, modifier: Modifier) {
    val length = durationMs.coerceAtLeast(1L).toFloat()
    var dragged by remember { mutableStateOf<Float?>(null) }
    if (enabled) Slider(
        value = (dragged ?: (positionMs / length)).coerceIn(0f, 1f),
        onValueChange = { dragged = it },
        onValueChangeFinished = { dragged?.let { onSeek((it * length).toLong()) }; dragged = null },
        enabled = durationMs > 0,
        modifier = modifier,
    ) else LinearProgressIndicator(
        progress = { (positionMs / length).coerceIn(0f, 1f) },
        modifier = modifier.padding(vertical = 8.dp),
    )
}
