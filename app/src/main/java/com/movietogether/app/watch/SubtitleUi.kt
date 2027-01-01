package com.movietogether.app.watch

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.movietogether.app.RoomPreferences
import dev.n2k02.theme.N2K02SettingsRow
import dev.n2k02.theme.N2K02SettingsDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** The line being said, over the lower edge of the picture. */
@Composable
internal fun SubtitleLine(cues: List<SubtitleCue>, playing: Boolean, position: () -> Long, style: TextStyle, modifier: Modifier) {
    var line by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(cues, playing) {
        // Also while paused: the host may choose another scene.
        while (isActive) { line = SubtitleWire.at(cues, position()); delay(if (playing) 150L else 500L) }
    }
    line?.let {
        Text(it, style = style, color = Color.White, textAlign = TextAlign.Center,
            modifier = modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

/** The host's part: write subtitles from the movie's sound, for everyone in the room. */
@Composable
internal fun HostSubtitles(movie: Uri) {
    val context = LocalContext.current
    val state by RoomSubtitles.state.collectAsState()
    var choosing by remember { mutableStateOf(false) }
    when {
        state.busy -> Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.phase == SubtitleState.Phase.DOWNLOADING) "Downloading ${state.language.label} · ${(state.progress * 100).toInt()}%"
                    else "Making subtitles · ${(state.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = RoomSubtitles::cancel) { Text("Cancel") }
            }
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        }
        state.phase == SubtitleState.Phase.DONE -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Subtitles made on this phone", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { RoomSubtitles.remove(context, movie) }) { Text("Remove") }
        }
        else -> {
            if (state.problem.isNotEmpty()) Text(state.problem,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { choosing = true }) {
                Icon(Icons.Rounded.Subtitles, null)
                Spacer(Modifier.width(8.dp))
                Text("Make subtitles from the sound")
            }
        }
    }
    if (choosing) LanguageDialog(movie, { choosing = false }) {
        choosing = false
        RoomPreferences.setSpeechLanguage(context, it)
        RoomSubtitles.make(context, movie, it)
    }
}

@Composable
private fun LanguageDialog(movie: Uri, close: () -> Unit, start: (SpeechLanguage) -> Unit) {
    val context = LocalContext.current
    val ready = remember { SpeechLanguage.entries.filter(SpeechModels(context)::ready).toSet() }
    var chosen by remember { mutableStateOf(RoomPreferences.speechLanguage(context)) }
    LaunchedEffect(movie) { chosen = withContext(Dispatchers.IO) { RoomSubtitles.suggestedLanguage(context, movie) } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Which language is spoken?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your phone listens to the movie and writes subtitles for everyone in the room. " +
                    "They will contain mistakes, most of all with music or noise.")
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    SpeechLanguage.entries.forEach { language ->
                        Row(
                            Modifier.fillMaxWidth().selectable(chosen == language, role = Role.RadioButton) { chosen = language }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = chosen == language, onClick = null)
                            Text(language.label, Modifier.weight(1f))
                            Text(if (language in ready) "Ready" else "${language.megabytes} MB",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { start(chosen) }) { Text(if (chosen in ready) "Make subtitles" else "Download and make") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** In Settings, under the switch: what the downloaded languages take, and a way to be rid of them. */
@Composable
internal fun DownloadedLanguages() {
    val context = LocalContext.current
    val models = remember { SpeechModels(context) }
    var ready by remember { mutableStateOf(SpeechLanguage.entries.filter(models::ready)) }
    ready.forEach { language ->
        N2K02SettingsDivider()
        N2K02SettingsRow(
            title = language.label,
            subtitle = "Downloaded for subtitles",
            icon = Icons.Rounded.Subtitles,
            showChevron = false,
        )
        // An independent action, outside the informational row's semantics.
        Row(Modifier.fillMaxWidth().padding(end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
                models.remove(language)
                ready = SpeechLanguage.entries.filter(models::ready)
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove") }
        }
    }
}
