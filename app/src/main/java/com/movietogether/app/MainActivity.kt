package com.movietogether.app

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.util.Rational
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.movietogether.app.watch.*
import dev.n2k02.updater.N2K02UpdateScreen
import dev.n2k02.updater.hasPendingUpdate as hasSharedPendingUpdate

class MainActivity : ComponentActivity() {
    private val incomingInvitation = mutableStateOf<String?>(null)
    private val pipMode = mutableStateOf(false)
    private var canEnterPip = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveUpdater.init(this)
        AppLog.init(applicationContext)
        RoomChatBubbleNotifications.initialize(this)
        incomingInvitation.value = intent?.dataString
        enableEdgeToEdge()
        setContent {
            MovieTogetherTheme {
                MovieTogetherApp(incomingInvitation.value, pipMode.value)
            }
        }
    }

    /** Only opt in when a watch room is on-screen and the video is playing. */
    fun configurePictureInPicture(eligible: Boolean) {
        if (canEnterPip == eligible) return
        canEnterPip = eligible
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                params.setAutoEnterEnabled(eligible)
            }
            setPictureInPictureParams(params.build())
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ uses setAutoEnterEnabled for smooth gesture transitions.
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            canEnterPip && !isInPictureInPictureMode) {
            enterPictureInPictureMode(PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        pipMode.value = inPictureInPictureMode
        RoomChatBubbleNotifications.setAppForeground(!inPictureInPictureMode)
        if (inPictureInPictureMode) RoomChatBubbleNotifications.showRoomBubble()
    }

    override fun onStart() {
        super.onStart()
        RoomChatBubbleNotifications.setAppForeground(!isInPictureInPictureMode)
    }

    override fun onStop() {
        RoomChatBubbleNotifications.setAppForeground(false)
        if (!isInPictureInPictureMode) RoomChatBubbleNotifications.showRoomBubble()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingInvitation.value = intent.dataString
    }

    override fun onResume() {
        super.onResume()
        LiveUpdater.onResume(this)
    }
}

/** Android stops showing the permission question after two refusals; settings is then the only way. */
private fun openAppSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
    }
}

private enum class Screen { HOME, HOST, GUEST, SETTINGS, UPDATES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MovieTogetherApp(incomingInvitation: String?, inPictureInPicture: Boolean) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Screen.HOME) }
    var joinText by rememberSaveable { mutableStateOf("") }
    var advertisedHost by rememberSaveable { mutableStateOf("") }
    var advertisedPort by rememberSaveable { mutableStateOf("") }
    var useSecureProxy by rememberSaveable { mutableStateOf(false) }
    var selectedFileString by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedFile = selectedFileString?.let(Uri::parse)
    var currentGuestString by rememberSaveable { mutableStateOf<String?>(null) }
    val roomHistory = remember(context) {
        context.getSharedPreferences("last_room", android.content.Context.MODE_PRIVATE)
    }
    var lastJoinedString by rememberSaveable {
        mutableStateOf(roomHistory.getString("lastJoinedLink", null))
    }
    var showChat by rememberSaveable { mutableStateOf(false) }
    var lastSeenMessageCount by remember { mutableIntStateOf(0) }
    val currentGuest = remember(currentGuestString) {
        currentGuestString?.let { runCatching { RoomAddress.parse(it) }.getOrNull() }
    }
    var joinError by remember { mutableStateOf<String?>(null) }
    val profile = remember(context) {
        context.getSharedPreferences("room_profile", android.content.Context.MODE_PRIVATE)
    }
    var displayName by rememberSaveable {
        mutableStateOf(RoomProfile.getOrCreate(context))
    }
    DisposableEffect(profile) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "displayName") displayName = RoomProfile.getOrCreate(context)
        }
        profile.registerOnSharedPreferenceChangeListener(listener)
        onDispose { profile.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val host by RoomRuntime.host.collectAsState()
    val guest by RoomRuntime.guest.collectAsState()
    val chatMessages by RoomRuntime.messages.collectAsState()
    val unreadChat = (chatMessages.size - lastSeenMessageCount).coerceAtLeast(0)
    LaunchedEffect(showChat, chatMessages.size) {
        if (showChat) lastSeenMessageCount = chatMessages.size
    }
    val updaterState by LiveUpdater.controller.status.collectAsState()
    val cloudInvitation by FirebaseRoomDirectory.invitation.collectAsState()
    val cloudStatus by FirebaseRoomDirectory.status.collectAsState()
    val activity = androidx.activity.compose.LocalActivity.current
    val playerState by RoomRuntime.playback.collectAsState()
    val watchOnScreen = (page == Screen.HOST && host.running && selectedFile != null) ||
        (page == Screen.GUEST && guest.connected && currentGuest != null)
    LaunchedEffect(activity, watchOnScreen, playerState.playing) {
        (activity as? MainActivity)?.configurePictureInPicture(
            watchOnScreen && playerState.playing
        )
    }
    val chatPermissionRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Android may still require the user to allow bubbles in system settings. */ }
    var localNetworkGranted by remember { mutableStateOf(LocalNetworkAccess.granted(context)) }
    var localNetworkBlocked by remember { mutableStateOf(false) }
    val afterLocalNetwork = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val localNetworkRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        localNetworkGranted = LocalNetworkAccess.granted(context)
        val next = afterLocalNetwork[0]
        afterLocalNetwork[0] = null
        next?.invoke(granted)
    }
    fun withLocalNetwork(next: (Boolean) -> Unit) {
        afterLocalNetwork[0] = next
        localNetworkRequest.launch(LocalNetworkAccess.PERMISSION)
    }
    // The user may change the permission in Android settings and come back.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        localNetworkGranted = LocalNetworkAccess.granted(context)
        if (localNetworkGranted) localNetworkBlocked = false
        onPauseOrDispose { }
    }
    val quitCoordinator = remember(context, activity) {
        AppShutdownCoordinator(
            cleanupActions = listOf(
                { RoomChatBubbleNotifications.dismiss() },
                { RoomRuntime.leaveRoom() },
                { FirebaseRoomDirectory.endHosting() },
                { RoomRuntime.stopServer() },
                { HostService.stop(context) },
                { LiveUpdater.controller.cancel() },
            ),
            finishActivity = { activity?.finishAndRemoveTask() },
        )
    }

    fun connectInvitation(text: String) {
        if (host.running) {
            joinError = "End your hosted room before joining another"
            return
        }
        fun connect(address: RoomAddress) {
            if (!RoomTransportPolicy.mayConnect(address)) {
                joinError = RoomTransportPolicy.TLS_REQUIRED_MESSAGE
                return
            }
            // Ask before connecting: Android 17 silently blocks local rooms without this permission.
            if (LocalNetworkAccess.neededToJoin(context, address)) {
                withLocalNetwork { granted ->
                    localNetworkBlocked = !granted
                    if (granted) connect(address) else joinError = LocalNetworkAccess.BLOCKED_MESSAGE
                }
                return
            }
            RoomRuntime.leaveRoom()
            currentGuestString = address.appLink
            lastJoinedString = address.appLink
            roomHistory.edit().putString("lastJoinedLink", address.appLink).apply()
            showChat = false
            lastSeenMessageCount = 0
            selectedFileString = null
            RoomRuntime.joinRoom(address)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                chatPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            page = Screen.GUEST
            joinError = null
        }
        val code = FirebaseRoomDirectory.extractCode(text)
        if (code != null) {
            joinError = "Looking up Firebase room…"
            FirebaseRoomDirectory.resolve(context, code) { resolved ->
                resolved.onSuccess(::connect)
                    .onFailure { joinError = it.message ?: "Cloud room unavailable" }
            }
        } else {
            runCatching { RoomAddress.parse(text) }
                .onSuccess(::connect)
                .onFailure { joinError = "Invalid or unsupported room invitation" }
        }
    }

    fun hostMovie(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val title = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: "Selected movie"
        RoomRuntime.leaveRoom()
        showChat = false
        lastSeenMessageCount = 0
        HostService.start(context, uri, title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            chatPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        selectedFileString = uri.toString()
        page = Screen.HOST
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Hosting still starts after a refusal: the room page then explains why viewers cannot connect.
            if (LocalNetworkAccess.neededToHost(context)) withLocalNetwork { hostMovie(uri) } else hostMovie(uri)
        }
    }


    LaunchedEffect(incomingInvitation) {
        if (incomingInvitation != null) {
            joinText = incomingInvitation
            connectInvitation(incomingInvitation)
        }
    }
    BackHandler(enabled = page == Screen.UPDATES) { page = Screen.SETTINGS }

    Scaffold(
        topBar = {
            if (!inPictureInPicture) TopAppBar(
                title = {
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            when (page) {
                                Screen.HOME -> Icons.Rounded.Movie
                                Screen.HOST -> Icons.Rounded.Movie
                                Screen.GUEST -> Icons.Rounded.Groups
                                Screen.SETTINGS -> Icons.Rounded.Settings
                                Screen.UPDATES -> Icons.Rounded.Info
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            when (page) {
                                Screen.HOME -> "Home"
                                Screen.HOST -> "Host watch party"
                                Screen.GUEST -> "Watch together"
                                Screen.SETTINGS -> "Settings"
                                Screen.UPDATES -> "About & updates"
                            },
                            maxLines = 1,
                        )
                    }
                },
                actions = {
                    dev.n2k02.updater.N2K02AppIcon(Modifier.size(28.dp))
                    Text("MovieTogether", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 6.dp, end = 12.dp))
                },
            )
        },
        bottomBar = {
            if (!inPictureInPicture) NavigationBar {
                NavigationBarItem(
                    selected = page in listOf(Screen.HOME, Screen.HOST, Screen.GUEST),
                    onClick = {
                        page = if (host.running) Screen.HOST
                            else if (currentGuest != null) Screen.GUEST else Screen.HOME
                    },
                    icon = { Icon(Icons.Rounded.Movie, null) },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = page in listOf(Screen.SETTINGS, Screen.UPDATES),
                    onClick = { page = Screen.SETTINGS },
                    icon = {
                        dev.n2k02.updater.N2K02UpdateBadgedIcon(updaterState) {
                            Icon(Icons.Rounded.Settings, "Settings")
                        }
                    },
                    label = { Text("Settings") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { quitCoordinator.quit() },
                    icon = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Quit") },
                    label = { Text("Quit") },
                    alwaysShowLabel = true,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            run {
            Column(
                if (inPictureInPicture) Modifier.fillMaxSize()
                else Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = if (page == Screen.HOST || page == Screen.GUEST) 72.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            when (page) {
                Screen.HOME -> {
                    Icon(Icons.Rounded.Groups, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Watch together", style = MaterialTheme.typography.headlineMedium)
                    Text("Host a movie from your phone. Everyone installs MovieTogether. No cloud uploads or accounts.")
                    Text(
                        "On different networks, the host needs a reachable VPN or HTTPS proxy. " +
                            "A Firebase invite finds the room but does not carry video.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = RoomProfile.setName(context, it) },
                        label = { Text("Your display name (for playback and chat)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (currentGuest == null && lastJoinedString != null && !host.running) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { connectInvitation(lastJoinedString!!) }) {
                                Icon(Icons.Rounded.Refresh, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Rejoin last room")
                            }
                            TextButton(onClick = {
                                lastJoinedString = null
                                roomHistory.edit().remove("lastJoinedLink").apply()
                            }) { Text("Forget") }
                        }
                    }
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Create a room", style = MaterialTheme.typography.titleLarge)
                            Text("Select an MP4 video stored on this device.")
                            Button(onClick = { picker.launch(arrayOf("video/mp4")) }) {
                                Icon(Icons.Rounded.FolderOpen, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Choose movie & host")
                            }
                        }
                    }
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Join a room", style = MaterialTheme.typography.titleLarge)
                            OutlinedTextField(
                                value = joinText, onValueChange = { joinText = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Paste invite link") },
                                singleLine = true,
                            )
                            if (joinError != null) Text(joinError!!, color = MaterialTheme.colorScheme.error)
                            if (localNetworkBlocked) OutlinedButton(onClick = { openAppSettings(context) }) {
                                Text("Open Android settings")
                            }
                            Button(onClick = { connectInvitation(joinText) }) { Text("Join watch party") }
                        }
                    }
                    Text(
                        "Firebase room codes are available when configured. They find a room, but video still needs " +
                            "a directly reachable host. Carrier NAT and router firewalls may block playback.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Screen.HOST -> {
                    if (host.running) {
                        if (!inPictureInPicture) {
                        Text(host.title, style = MaterialTheme.typography.titleLarge)
                        Text("Server running · ${host.viewers} connected viewers")
                        if (!localNetworkGranted) ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Viewers cannot connect yet", style = MaterialTheme.typography.titleMedium)
                                Text("Android is blocking local network access for MovieTogether.")
                                Button(onClick = {
                                    withLocalNetwork { granted -> if (!granted) openAppSettings(context) }
                                }) { Text("Allow") }
                            }
                        }
                        val address = host.address
                        if (address != null) {
                            OutlinedTextField(
                                value = advertisedHost,
                                onValueChange = { advertisedHost = it.trim() },
                                label = { Text("Reachable IP or DNS (optional)") },
                                supportingText = {
                                    Text("For other networks, use an already reachable VPN endpoint " +
                                        "or an HTTPS reverse proxy; room codes cannot bypass NAT.")
                                },
                                modifier = Modifier.fillMaxWidth(), singleLine = true,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = useSecureProxy,
                                    onCheckedChange = { useSecureProxy = it },
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("HTTPS / WSS reverse proxy")
                            }
                            if (useSecureProxy || advertisedHost.isNotBlank()) {
                                OutlinedTextField(
                                    value = advertisedPort,
                                    onValueChange = {
                                        advertisedPort = it.filter(Char::isDigit).take(5)
                                    },
                                    label = { Text(if (useSecureProxy) "Proxy port (default 443)"
                                        else "Host port (default 8787)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            val port = advertisedPort.toIntOrNull()
                                ?: if (advertisedPort.isBlank()) {
                                    if (useSecureProxy) 443 else RoomRuntime.PORT
                                } else null
                            val sharedAddress =
                                when {
                                    port == null -> null
                                    useSecureProxy && advertisedHost.isBlank() -> null
                                    advertisedHost.isBlank() && port == address.port -> address
                                    advertisedHost.isBlank() -> RoomAddress(address.host, port, address.token)
                                    else -> runCatching {
                                        RoomAddress(advertisedHost, port, address.token, useSecureProxy)
                                    }.getOrNull()
                                }
                            if (sharedAddress != null && !RoomTransportPolicy.mayConnect(sharedAddress)) {
                                Text(
                                    RoomTransportPolicy.TLS_REQUIRED_MESSAGE,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (sharedAddress == null) Text(
                                if (useSecureProxy && advertisedHost.isBlank())
                                    "Enter the HTTPS proxy DNS name to share securely"
                                else "Invalid host address or port",
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (!useSecureProxy && advertisedHost.isNotBlank()) {
                                Text("Direct HTTP/WS links are unencrypted. For remote networks " +
                                    "use HTTPS/WSS with a trusted certificate or a private VPN.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Direct link: ${sharedAddress?.browserUrl ?: "(invalid host)"}", style = MaterialTheme.typography.bodySmall)
                            Text("Firebase: $cloudStatus", style = MaterialTheme.typography.bodySmall)
                            if (cloudInvitation != null) {
                                Text("Cloud invitation: $cloudInvitation", style = MaterialTheme.typography.bodySmall)
                            }
                            Button(
                                enabled = (sharedAddress != null &&
                                    RoomTransportPolicy.mayConnect(sharedAddress)) ||
                                    cloudInvitation != null,
                                onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    val invite = if (sharedAddress?.secure == true)
                                        sharedAddress.appLink
                                    else cloudInvitation ?: sharedAddress?.appLink.orEmpty()
                                    val details = if (sharedAddress?.secure == true)
                                        "Secure room: ${sharedAddress.browserUrl}"
                                    else "Direct network address: ${sharedAddress?.browserUrl.orEmpty()}"
                                    putExtra(Intent.EXTRA_TEXT,
                                        "Watch with me on MovieTogether:\n$invite\n\n$details")
                                }
                                context.startActivity(Intent.createChooser(share, "Share room"))
                            }) {
                                Icon(Icons.Rounded.Share, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Share invitation")
                            }
                            if (sharedAddress != null && RoomTransportPolicy.mayConnect(sharedAddress) &&
                                FirebaseRoomDirectory.isAvailable(context)) {
                                TextButton(onClick = {
                                    FirebaseRoomDirectory.publish(context, sharedAddress, host.title)
                                }) { Text("Update Firebase invitation to this address") }
                            }
                            if (address.host == "127.0.0.1") {
                                Text("No network IP available. Connect to Wi-Fi first.", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        }
                        if (selectedFile != null) {
                            WatchPlayer(selectedFile!!, true, null, displayName, inPictureInPicture)
                        }
                        if (!inPictureInPicture) OutlinedButton(onClick = {
                            HostService.stop(context)
                            RoomChatBubbleNotifications.dismiss()
                            showChat = false
                            selectedFileString = null
                            page = Screen.HOME
                        }) {
                            Icon(Icons.Rounded.Stop, null)
                            Spacer(Modifier.width(8.dp))
                            Text("End room")
                        }
                    } else {
                        Text(host.error ?: "Starting server…")
                        OutlinedButton(onClick = { page = Screen.HOME }) { Text("Back") }
                    }
                }
                Screen.GUEST -> {
                    if (currentGuest != null) {
                        if (guest.connected) {
                            WatchPlayer(Uri.parse(currentGuest!!.mediaUrl), false, currentGuest,
                                displayName, inPictureInPicture)
                        } else if (!inPictureInPicture) {
                            Text(guest.error ?: "Connecting…")
                            Text(
                                "MovieTogether retries dropped connections automatically. " +
                                    "You can also retry now or leave this room.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = { RoomRuntime.joinRoom(currentGuest!!) }) {
                                Text("Retry now")
                            }
                        }
                        if (!inPictureInPicture) OutlinedButton(onClick = {
                            RoomRuntime.leaveRoom()
                            RoomChatBubbleNotifications.dismiss()
                            showChat = false
                            lastSeenMessageCount = 0
                            currentGuestString = null
                            page = Screen.HOME
                        }) { Text("Leave room") }
                    }
                }
                Screen.SETTINGS -> {
                    Text(
                        "App information",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 6.dp, bottom = 8.dp),
                    )
                    ListItem(
                        headlineContent = { Text("Hosting and connectivity") },
                        supportingContent = {
                            Text("Port ${RoomRuntime.PORT} · IPv4: ${RoomRuntime.availableIPv4().joinToString().ifBlank { "unavailable" }}")
                        },
                        leadingContent = { Icon(Icons.Rounded.Wifi, null) },
                    )
                    Text(
                        "Firebase project: movietogether-45988 · Status: $cloudStatus",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Text(
                        "Firebase provides invitations only, not video relay. HTTP/WS is not encrypted; " +
                            "host on trusted networks with direct access to TCP 8787.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    ListItem(
                        headlineContent = { Text("Chat bubbles") },
                        supportingContent = {
                            Text("Show room messages as an Android conversation bubble " +
                                "when minimized. Notifications and bubbles must be enabled in Android settings.")
                        },
                        leadingContent = { Icon(Icons.Rounded.ChatBubble, null) },
                        modifier = Modifier.clickable {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                PackageManager.PERMISSION_GRANTED) {
                                chatPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                RoomChatBubbleNotifications.openBubbleSettings(context)
                            }
                        },
                    )
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    
                    ListItem(
                        headlineContent = { Text("About & updates") },
                        supportingContent = { Text(if (updaterState.hasSharedPendingUpdate())
                            "Update available" else "Version and update checks") },
                        leadingContent = { Icon(Icons.Rounded.Info, null) },
                        trailingContent = { dev.n2k02.updater.N2K02UpdateBadge(updaterState) },
                        modifier = Modifier.clickable { page = Screen.UPDATES },
                    )
                }
                Screen.UPDATES -> {
                    val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                    N2K02UpdateScreen(
                        controller = LiveUpdater.controller,
                        installGuard = LiveUpdater.installGuard,
                        modifier = Modifier.padding(horizontal = 8.dp),
                        experimentalEnabled = experimental,
                        onExperimentalEnabledChange = LiveUpdater::setExperimentalEnabled,
                    )
                }
            }
            }
            } // End normal page layout.
            if (!inPictureInPicture && ((page == Screen.HOST && host.running) ||
                (page == Screen.GUEST && guest.connected))) {
                FloatingActionButton(
                    onClick = {
                        lastSeenMessageCount = chatMessages.size
                        showChat = true
                    },
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp),
                ) {
                    BadgedBox(badge = {
                        if (unreadChat > 0) Badge {
                            Text(unreadChat.coerceAtMost(99).toString())
                        }
                    }) {
                        Icon(Icons.Rounded.Chat, contentDescription = "Open room chat")
                    }
                }
            }
        }
    }
    if (!inPictureInPicture && showChat && ((page == Screen.HOST && host.running) ||
            (page == Screen.GUEST && guest.connected))) {
        ModalBottomSheet(onDismissRequest = { showChat = false }) {
            ChatPanel(displayName, { displayName = RoomProfile.setName(context, it) })
        }
    }
}

@Composable
internal fun ChatPanel(displayName: String, setDisplayName: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    val messages by RoomRuntime.messages.collectAsState()
    val scrollState = rememberScrollState()
    LaunchedEffect(messages.size) { scrollState.animateScrollTo(scrollState.maxValue) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Room chat", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = displayName, onValueChange = { setDisplayName(it.take(30)) },
            label = { Text("Your display name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Column(
            Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (messages.isEmpty()) Text("No messages yet")
            messages.takeLast(50).forEach { message ->
                val isMine = message.sender == PlaybackRules.displayName(displayName)
                Surface(
                    modifier = Modifier.align(if (isMine) Alignment.End else Alignment.Start)
                        .fillMaxWidth(0.88f),
                    shape = RoundedCornerShape(16.dp),
                    color = if (isMine) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(message.sender, style = MaterialTheme.typography.labelSmall)
                        Text(message.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        OutlinedTextField(
            value = draft, onValueChange = { draft = it.take(500) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Message") }, maxLines = 3,
        )
        Button(
            onClick = {
                RoomRuntime.sendChat(displayName, draft)
                draft = ""
            },
            enabled = draft.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
        ) { Text("Send message") }
        Spacer(Modifier.height(8.dp))
    }
}
