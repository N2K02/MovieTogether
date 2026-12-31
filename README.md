# MovieTogether

Android watch-party application: **one APK on every device**. The host picks a local movie and serves it directly from their phone. Guests can join through a shared direct-network invitation, stream the movie, share play/pause controls with named attribution, follow host-only seeking, and exchange messages in a collapsible in-app chat bubble.

## Internet limitation — read this first

This edition keeps **movie streaming inside the host Android APK**. Firebase Realtime Database and anonymous authentication optionally provide room-code discovery; there is still no video relay or external movie storage.

- **Works:** Devices on the same Wi-Fi (unless client isolation is enabled), or connected through a mutually routable private/VPN network.
- **Sometimes works:** Different networks when the host has a reachable public address and a correctly configured trusted HTTPS/WSS reverse proxy or a shared private VPN.
- **Does not work automatically:** Carrier-grade NAT, changing private IP addresses, or strict firewalls. Firebase codes can point to a new host IP when updated, but cannot create a network path through NAT.
- **Security:** Plain HTTP/WS links are limited by the guest app to local/private/VPN addresses. Public links must use a valid HTTPS/WSS certificate and reachable reverse proxy. TLS terminates at the proxy, so also protect its connection to the phone with a VPN or trusted local network. There is still no built-in universal relay or automatic NAT traversal.

On **Android 17 or newer**, MovieTogether asks for **local network access** when you first host a room or join one on Wi-Fi, a hotspot or a VPN. Without it Android blocks the connection. If you refused it, use the button shown in the app to open Android settings.

## How to host

1. Install the same version of the MovieTogether APK on the host phone and guest devices (Android 8.0+).
2. Connect both devices to the same Wi-Fi network.
3. In MovieTogether, choose **Create a room** and pick a video (MP4 with H.264/AAC plays on every phone; MKV and WebM work when the phones support what is inside). If Firebase is configured, a cloud room code is also registered.
4. When the host server starts, tap **Share invitation**. Send the Firebase room code link (if configured) or the direct app link.
5. On a guest phone, open the invitation in MovieTogether or paste the invite link into **Join a room**.
6. Everyone can tap **Pause all** or **Play all**; all devices follow the host-owned state and show who paused/resumed (display names are self-declared). The host can drag the seek bar or jump 10 seconds, and any phone can go full screen. Use the floating in-app chat button for messages and unread counts. Guest playback uses drift correction, and dropped WebSockets retry with capped backoff; invalid links and TLS trust failures do not retry automatically.
   When playback is active and you minimize MovieTogether, Android 8.0+ enters **Picture-in-Picture** (Android 12+ auto-enter, Android 8–11 minimize callback). The video continues while the active player remains alive. In PiP, player controls are hidden and the shared room state still drives playback. Pausing before minimizing leaves the app in the background instead of forcing PiP.
   When minimized, chat appears through a system **conversation bubble notification** on supported Android 11+ devices, with a regular chat notification as a fallback when system bubbles are disabled. Android 13+ requires notification permission. The app never requests system-wide drawing/overlay access.
7. Guests can tap **Leave room** and later **Rejoin last room** (or **Forget** the saved invitation); **Quit** closes the app. Hosts tap **End room** or the **Stop sharing** notification action to stop serving the selected file.

For a private/VPN network, the host may enter an optional reachable private IP/port in the room screen. For public DNS, use the **HTTPS/WSS reverse proxy** toggle with the actual hostname and public TLS port (443 by default), and update the Firebase invitation. The embedded phone server itself still listens on plain HTTP/WS TCP **8787**. See [Networking and security](docs/networking-and-security.md) for the required setup.

## What happens by itself

All of it runs on the phones, without any online service. The first two can be switched off in **Settings**.

- **Continue where you left off:** a movie you host opens at the last scene.
- **Wait for slow viewers:** the room pauses when someone's video runs out of data and goes on once they caught up, for 20 seconds at most. A viewer who stalls three times within three minutes is no longer waited for.
- **Staying in step:** each viewer measures how long messages take, and closes small gaps by playing up to 6% faster or slower instead of jumping. For larger gaps it jumps, and learns how long this phone needs to start again so the next jump lands in the right place.
- **Subtitles from the sound:** under the movie, the host taps **Make subtitles from the sound** and picks the language that is spoken. The host's phone listens to the movie and writes the subtitles; everyone in the room sees them, already while the rest is being written, and can hide them on their own phone. No sound leaves the phone. The language is downloaded once (39 to 50 MB), after that it works without internet. **Settings → Make subtitles by itself** does it for every movie you host, unless the battery is below 30% and not charging. Expect mistakes, most of all with music or noise.
- **Calls and headphones:** a phone call, another player or unplugged headphones pause the room for everyone.
- **Dropped connections:** the video stays on screen while the viewer reconnects.

## Architecture

- Jetpack Compose and shared `dev.n2k02:theme` / `dev.n2k02:updater`.
- Android picture-in-picture and Android conversation notification bubbles; a separate embeddable Compose chat activity lets viewers exchange messages while the PiP video continues.
- Speech recognition by [Vosk](https://alphacephei.com/vosk/) and its small models (Apache License 2.0), on the host's phone at background priority; viewers receive text over the room's WebSocket.
- Android foreground `HostService` manages a single locally embedded NanoHTTPD server.
- The embedded server only exposes the SAF-selected video over authenticated GET/HEAD byte-range requests.
- The guest uses a Media3 ExoPlayer authenticated HTTP/HTTPS DataSource, with local monotonic-clock target prediction and periodic drift correction.
- Authenticated WebSocket (or WSS behind TLS reverse proxy) broadcasts host-authoritative playback snapshots, participant pause/resume requests with self-entered names, and text chat. Unexpected disconnects trigger capped retries that are cancelled on Leave/Quit.
- Rooms use a 256-bit random invitation token. When hosting ends, the room closes and its token is revoked.

## Limitations

- No transcoding: guests need compatible codecs; MP4 with H.264/AAC is the safest choice.
- Maximum five concurrent viewer/stream connections.
- No guarantee the host server stays alive indefinitely after Android enforces foreground-service and power-management rules.
- PiP and notification bubbles depend on device support, app process lifetime, and user-controlled notification/conversation preferences. Room chat cannot be guaranteed when the guest process is killed; the host already has a dedicated foreground service.
- Saved rejoin links contain a room token in app-private preferences; **Forget** clears the saved link, and ending hosting revokes its token.
- Participant display names are not verified identities. Treat pause/resume attribution as informational, not security evidence.
- Host must stay online and reachable; MovieTogether does not include a routing/discovery service.
- Local HTTP/WS media streaming and signaling remain unencrypted even though access is token-guarded. HTTPS/WSS relies on an external trusted TLS endpoint; MovieTogether does not provision certificates or host a relay.
- Only stream media you have permission to share.

## Development / experimental builds

Branch `feature/internet-watch-party` has a checks-only GitHub Actions workflow which runs Android Debug assemble, JVM tests, and lint; it **does not produce a public release**. One final PR to `main` triggers the repository's existing signed experimental APK release workflow after integrated verification.

Full technical plan: [docs/internet-watch-party-plan.md](docs/internet-watch-party-plan.md).
Network and security deployment: [docs/networking-and-security.md](docs/networking-and-security.md).
Manual two-device acceptance plan: [docs/watch-party-acceptance.md](docs/watch-party-acceptance.md).

Gradle needs `N2K02_PACKAGES_TOKEN` for private theme and updater GitHub Packages dependencies.

## Firebase room directory

- Firebase project: `movietogether-45988` (Android package `com.movietogether.app`).
- A validated `app/google-services.json` with the Realtime Database URL is part of this private project.
- The host publishes an ephemeral, 32-character random cloud room code; viewers resolve it using Firebase Anonymous Authentication and Realtime Database.
- Firebase does **not** carry video data, enable NAT traversal or guarantee remote playback; guests still access TCP port `8787` on the host's reachable IP/port. Direct HTTP/WS is unencrypted.
- Firebase Console setup is required: enable anonymous sign-in and publish `firebase/database.rules.json` in **Realtime Database → Rules**. Do not import it under Data.
- See [Firebase setup](docs/firebase-setup.md).

### Native HTTP Range parser

The local media server interprets bounded ASCII byte-range requests using a small Rust/JNI
library (no Rust allocator or standard-library payload), retaining the Kotlin parser for unsupported native ABIs, missing libraries and unusual
Unicode input. The app's existing file IO, connection lifecycle, authentication (where applicable)
and Android network permission handling remain in Kotlin. This does not change the HTTP behavior
or claim improved transfer speed. Native and Kotlin results must agree; CI measures parser timing
with JNI overhead. Emulator comparison records actual same-fixture HTTP latency/throughput,
app CPU ticks and PSS, and signed stable versus minified candidate compressed APK sizes.

Build prerequisites: Rustup with Rust 1.101.0, its aarch64-linux-android,
armv7-linux-androideabi and x86_64-linux-android targets, Python 3, and Android NDK
28.2.13676358 (set ANDROID_HOME or ANDROID_SDK_ROOT). The Gradle build generates
the native libraries from locked Rust dependencies; ELF load segments must be 16 KiB aligned.
Run cargo test --locked in rust/http-range for Rust unit/property tests. The existing
Gradle testDebugUnitTest task also builds native host JNI and requires parity through the actual
Kotlin/Rust boundary. Release emulator tests require a native parsing marker from a real HTTP request.
