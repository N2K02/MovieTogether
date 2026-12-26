package com.movietogether.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import com.movietogether.app.watch.PlaybackRules

/**
 * Typing stays as typed, spaces included; the saved name is the trimmed one. An empty box keeps the
 * previous name and shows it again once the person leaves the field.
 */
@Composable
internal fun DisplayNameField(displayName: String, setDisplayName: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(displayName) }
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(displayName, typing) { draft = PlaybackRules.nameInBox(typing, draft, displayName) }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it.take(30); if (draft.isNotBlank()) setDisplayName(draft) },
        label = { Text("Your name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().onFocusChanged { typing = it.isFocused },
    )
}
