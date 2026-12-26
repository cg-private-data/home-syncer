# Home Syncer — Android App

Sideloaded Kotlin/Compose app that backs up photos, videos and audio from the phone to
your PC automatically in the background. It registers itself on first launch, deduplicates
by SHA-256 on the device, uploads in resumable 1 MiB chunks, follows per-device sync rules
set on the PC, executes remote commands, and can hide its launcher icon.

## Stack

- Kotlin 1.9.24, Jetpack Compose (Material 3, BOM 2024.06.00), single `MainActivity`
- Room 2.6.1 (local `servers`, `server_states`, `pending_uploads`, `synced_media` tables)
- WorkManager 2.9.1 (60-minute periodic job + one-time immediate sync, network constraint, exponential backoff)
- OkHttp 4.12 + kotlinx.serialization
- `info.guardianproject:tor-android:0.4.9.5` for embedded Tor SOCKS routing
- minSdk 26, target/compileSdk 34, JDK 17 bytecode

## Requirements

- Android SDK with `platforms;android-34` and `build-tools;34.0.0`
- JDK 17 or 21 (the build was verified with JDK 21; set `JAVA_HOME` accordingly)
- `ANDROID_HOME` or `local.properties` with `sdk.dir=...`
- Gradle wrapper (`./gradlew`) — no system Gradle needed

## Default servers baked into the APK

The Compose app does not ask for a server address on first launch: it seeds the local
database with the build-time defaults, registers with the PC, and starts syncing. The
defaults are the LAN server (`DEFAULT_SERVER_URL`, active) and the Tor onion server
(`DEFAULT_REMOTE_URL`, inactive), so the same APK works at home and away:

```bash
cd app
./gradlew assembleDebug
```

Override either address at build time:

```bash
./gradlew assembleDebug \
  -Phomesyncer.serverUrl=http://192.168.10.26:8000 \
  -Phomesyncer.remoteUrl=http://<your-onion>.onion:8000
```

- The values are written into `BuildConfig.DEFAULT_SERVER_URL` and
  `BuildConfig.DEFAULT_REMOTE_URL` at build time.
- With no `-P` flags the fallbacks in `app/build.gradle.kts` are the LAN address and the
  onion address for this PC. Pass `-Phomesyncer.remoteUrl=` to seed only the LAN server.
- Both values use `http://` and port `8000` (or whatever `HOME_SYNCER_PORT` / `--port`
  the server uses). Host:port without a scheme is also accepted by the app and normalized
  to `http://`.
- The LAN and onion entries are paired: when the phone switches between them for the same
  PC, it reuses its device registration instead of appearing as a second device.
- Rebuild and reinstall after changing them; seeded URLs themselves are not editable in
  Settings (more servers can be added there).

Output APK: `app/build/outputs/apk/debug/app-debug.apk`.

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Build a release APK with `./gradlew assembleRelease` (signed with your own keystore
configuration; the debug build is already a complete sideloadable APK).

## First launch and permissions

1. The app seeds `servers` with `DEFAULT_SERVER_URL` active and `DEFAULT_REMOTE_URL`
   inactive, calls `POST /devices/register` with the device's manufacturer/model as the
   name for the active server, stores the returned `device_id`, and schedules sync.
   Switching to the paired onion server reuses that registration.
2. A one-time rationale screen explains why media access is needed:
   - Android 13+ (API 33): requests `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO`.
   - Android 14+ (API 34): also declares/handles `READ_MEDIA_VISUAL_USER_SELECTED`. If the
     user picks "Select photos and videos", the app syncs only the selected items and the
     Home screen notes partial access. Full access lets new items sync automatically.
   - Android 8–12 (API 26–32): requests `READ_EXTERNAL_STORAGE`.
3. "Maybe later" lets you reach Home; a banner there offers to grant access again. Sync
   still checks in with the PC without permissions.

Permissions are declared in `AndroidManifest.xml`; the app never requests location or
contacts and never deletes or edits your media.

## How syncing works

- **Scheduling:** `HomeSyncerApp` enqueues a unique periodic WorkManager job every 60
  minutes and an immediate one-time job on launch/resume, app start, settings changes,
  server switch, and recovery-code unhide. `BootReceiver` restores that schedule after
  `BOOT_COMPLETED` or an app update. Jobs require network connectivity and retry with
  exponential backoff on failure. There is no foreground service and no persistent
  notification, so Android may delay runs in Doze; nothing needs to stay open. Battery and
  heat are kept low by the hourly cadence, a 3-minute cap on upload work per run, and a
  150 ms pause between uploaded 1 MiB chunks.
- **Embedded Tor:** on `.onion` servers, `TorManager` binds the bundled `TorService`, waits
  up to 120 seconds for the first Tor circuit, and exposes its local SOCKS port to OkHttp.
  LAN and all non-onion hosts use direct HTTP without Tor. The Tor binding is reference
  counted and released after the sync or settings operation ends. If bootstrap times out,
  crashes, or the network is unavailable, sync persists a retryable Tor error and releases
  the binding. No separate Orbot app or VPN permission is required.
- **Check-in:** each run calls `POST /devices/{id}/checkin` with the current
  `hidden_icon` and `paused` flags. The response supplies authoritative `sync_rules` and
  pending `commands`.
- **Scan:** MediaStore is queried for photos, videos and audio (`_ID`, display name,
  size, date modified, MIME type, path). Items already in `synced_media` with the same
  size/date/path are skipped, and existing `pending_uploads` rows are reused instead of
  re-scanning work.
- **Pending queue:** every new, changed, renamed or moved item gets a row in
  `pending_uploads` (server URL, MediaStore id, type, original path, display name, MIME
  type, size, date modified, hash, upload session, chunk progress, attempts, last error).
  If the app is killed, the next worker resumes from this table without rescanning every
  file.
- **Hash + dedup:** SHA-256 is computed by streaming the file once and cached on the
  pending row. `POST /files/check {device_id, hash}` decides known vs unknown. Lookup is
  hash-only, never by path, so a renamed or moved file is recognized after the scan sees
  its changed path. If known, the item is marked synced without uploading.
- **Chunked resumable upload:** `POST /files/upload` opens a session (1 MiB chunks);
  `PUT /files/upload/{id}/chunks/{index}` sends each chunk; progress is persisted locally
  after every acknowledged chunk. A network drop or killed process resumes on the next
  run: the session's `received_chunks` tells `ChunkedUploader` which chunks to skip, so
  already-sent chunks are not re-uploaded. `POST .../complete` verifies size and hash on
  the server. Failed chunks increment `attempts` and store `last_error`; network/5xx/429
  errors and unparseable responses return `Result.retry` (backoff 15s exponential), a 400
  resets the hash/session so the item is re-hashed, and an upload session 404/409 opens a
  fresh session on retry without losing local progress. Each run has a 3-minute upload
  budget and a 150 ms breather between chunks so long backups spread out instead of
  keeping the radio and CPU hot, then retries the remainder in the next run.
- **Error handling:** server `detail` messages are parsed from JSON error bodies (string,
  validation array, `{"missing_chunks": [...]}`) and shown in plain language on Home and
  in Settings toasts. Failed uploads persist `last_error` and are surfaced instead of
  being reported as "Up to date". Local media read failures (`EOFException` /
  `MediaReadException`, permission lost, media deleted) are distinguished from network
  errors; media scan failures are reported rather than silently treated as empty. If the
  PC no longer recognizes the stored device id (`404 device not found`), the app clears
  it and re-registers automatically. If the launcher alias cannot be toggled, Settings
  and the recovery receiver report the failure and keep the stored state truthful.
  WorkManager retries unexpected worker failures, and sync honours coroutine cancellation.
- **Commands executed on check-in:**
  - `rescan` — clears the local synced-media cache and forces a fresh scan.
  - `pause` / `resume` — stop uploads or continue; also updates local state.
  - `unhide` — clears the hidden-icon flag and re-enables the launcher alias.
  - `forget` — revokes local registration and clears pending uploads. In practice the
    server marks the device revoked immediately (`403`), so the next call receives 403
    and the app runs the same local revoke path. It never silently re-registers; Home
    shows "Device forgotten" with a "Connect again" action that registers a fresh device.
  Each processed command is acknowledged via `POST /devices/{id}/commands/{cmd_id}/ack`.
- **Remote actions:** the check-in response can include allowlisted requests from the PC:
  open a validated HTTP(S) URL, choose and launch an installed app on the phone, share
  text/link, compose an SMS with a manually entered number and prefilled text, or download
  a Library file. Android posts a private notification; tapping it opens a review screen
  before continuing. Messages are only opened in the SMS composer and are never sent by
  Home Syncer. App selection stays on the phone; the installed-app list is not sent to the
  PC. Android 13+ notification permission is required; if notifications are disabled, the
  action is marked blocked and can be retried from the PC Devices page. Actions expire
  after 24 hours. Downloaded files are checked against the server-reported size, saved in
  app cache, and shared through a temporary `content://` URI.
- **Server-side sync rules:** toggling Photos / Video / Audio in Settings calls
  `PATCH /devices/{id}/sync-rules` (and re-syncs). Scan and upload skip disabled types;
  if the phone is offline the change is rejected with a toast and the switch snaps back
  to the server's value on the next check-in.

## Icon hiding and recovery

Settings → Privacy → **Hide app icon** disables the `.LauncherAlias` activity-alias via
`PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)`, removing the icon from
the app drawer while the app and its background job keep working. The `.MainActivity`
itself is not exported and has no launcher filter.

**Recovery code: `*#*#4357#*#*`** — dial it on the phone keypad to restore the icon.
Two mechanisms are implemented:

1. **Primary (works on modern Android):** the manifest receiver `SecretCodeReceiver`
   listens for `android.provider.Telephony.SECRET_CODE` with scheme `android_secret_code`
   and host `4357`. The dialer broadcasts this intent when `*#*#4357#*#*` is entered.
2. **Best effort:** `OutgoingCallReceiver` listens for `android.intent.action.NEW_OUTGOING_CALL`
   and matches the same code. On modern Android this broadcast is restricted to the
   system dialer, so treat it as a fallback for dialers that still broadcast it. The app
   does not request the privileged `PROCESS_OUTGOING_CALLS` permission.

**Remote fallback:** on the PC Devices page click **Unhide icon**; the next time the phone
checks in it re-enables the launcher alias and shows the icon again. This requires the
phone to still sync (Tailscale/network available).

If the launcher icon is hidden and the code does not work on a particular dialer, you can
still uninstall with `adb uninstall com.homesyncer.app` or via Android Settings → Apps →
Home Syncer. The icon hiding feature is intended for sideloaded builds; it is unavailable
on Play Store installs. Hiding the icon does not remove the app from Recents or Settings,
and it is not a security boundary — use Android's screen lock for that.

## Home and Settings screens

- **Home:** warm dark theme; header with app mark and Settings gear; connection card
  (green Connected / amber Connecting… / amber Paused / red Sync error / red
  Disconnected, plus the server host); large status card ("Up to date — Last synced X ago",
  "Syncing… N items waiting", "Paused", "Device forgotten", "Couldn't finish syncing" with
  the specific error and Try again, or "Connect again"); three counters for Photos /
  Videos / Audio synced from
  `synced_media`; footer "Runs automatically in the background — nothing to open or check".
  A media-access card appears if permission was denied or partial.
- **Settings:** server list (default shown as "Home PC", added servers by host; tap to
  switch active server, active marked with a green dot), **Add another server** dialog
  (validates/normalizes host:port or full http(s) URL, rejects credentials/paths/query,
  adds and switches), Privacy toggle with the recovery-code hint, Remote Actions
  notification permission, and Sync switches for Photos / Video / Audio. Footer notes
  sideload-only icon hiding.

## Network and security

At home the phone reaches the PC over the LAN (`http://192.168.10.26:8000`). Away from
home it uses the Tor onion address and the embedded `tor-android` service — no Orbot or
VPN app is required. Only `.onion` requests use the local SOCKS proxy; LAN HTTP stays
direct. `usesCleartextTraffic="true"` is enabled because the app uses plain HTTP over the
LAN and to the local Tor proxy; Tor encrypts the onion traffic end to end. The server has
no authentication by design for this MVP — anyone with the onion address or LAN access
can reach it, so do not share the address or expose port 8000 to the public internet.
Remote actions are limited to reviewed browser/app/share handoffs; they cannot run shell
commands or arbitrary code. `allowBackup="false"` keeps the local database and server URLs
out of Android cloud backups.

## Tests

```bash
cd app
./gradlew testDebugUnitTest
```

JVM unit tests cover:

- `ServerUrlTest` — normalization, rejection of unsafe URLs, onion-host detection, host/display names
- `TorProxyTest` — SOCKS routing only for `.onion` hosts, direct LAN fallback, Tor-only timeout differences
- `DefaultServersTest` — paired default LAN and onion server URLs
- `HashUtilTest` — SHA-256 known vectors and streaming
- `ChunkedUploaderTest` — chunk planning, ordered upload, skipping received chunks on
  resume, local stream failures wrapped as `MediaReadException`
- `HomeSyncerApiTest` — MockWebServer checks of every wire endpoint/payload (register,
  check-in with rules, commands + typed actions, dedup check, resumable upload,
  command/action acknowledgements, sync-rule patch, streamed Library file downloads with
  size validation, 403 responses, parsed error details and malformed 2xx bodies)
- `SyncErrorsTest` — retry policy, upload/device error classification, user-facing wording
- `RelativeTimeTest` — Home "Last synced" formatting
- `OutgoingCallReceiverTest` — recovery-code matching for the secondary outgoing-call path

32 JVM unit tests total.

Full build:

```bash
./gradlew testDebugUnitTest assembleDebug
```

## On-device verification

Verified on 2026-12-25 on an Android 17 (API 37) `sdk_gphone64_x86_64` emulator against
the live FastAPI server, using `-Phomesyncer.serverUrl=http://10.0.2.2:8000` (emulator
alias for the host's port 8000). The delivered APK in this repo was then rebuilt with the
default Tailscale URL. Everything below was exercised through the real app UI or the real
WorkManager/background path, with server logs and the server API checked for each step:

1. **First launch:** permission rationale screen shown, media permission dialogs granted
   (audio + photos/videos full access), app auto-registered (`event=device_registered`)
   and checked in; Home showed Connected / Up to date, Devices page listed the phone.
2. **Media sync:** pushed photos, an MP4 video, an M4A and an MP3 to MediaStore; the app
   discovered them via MediaStore and uploaded them in the background (Library showed
   correct types/sizes and `event=upload_complete`). A 1.69 MB photo uploaded in two
   1 MiB chunks (`total_chunks=2`).
3. **Dedup and versions:** renaming a synced photo produced `event=dedup_hit` and no new
   Library row; replacing a synced photo at the same path created a new version
   (`version_of`), and Restore/Delete on the Version History page updated the chain and
   removed unreferenced blobs.
4. **Pause / resume / rules:** `pause` stopped uploads (new photo waited, server
   `storage_used` unchanged); `resume` uploaded it. Turning Video off via server
   `PATCH /devices/{id}/sync-rules` skipped a new video until re-enabled (and `rescan`
   was acknowledged); toggling Video in the app's Settings wrote the rule to the server.
5. **True background run:** after hiding the icon, adding media, killing UI, and letting
   the periodic WorkManager job run while the icon was hidden, the app checked in,
   executed the queued `unhide` command (icon re-enabled), uploaded both new items, and
   acked the command, with no app UI open.
6. **Icon hiding + recovery:** Settings → Hide app icon disabled `.LauncherAlias`
   (launcher resolution returned "No activity found", server `hidden_icon` became true).
   Typing `*#*#4357#*#*` on the Google Dialer keypad broadcast
   `android.provider.Telephony.SECRET_CODE` (`host=4357`); the cold receiver restored the
   icon (alias re-enabled, launcher resolved again) and scheduled a sync. The remote
   `unhide` command also restored it and cleared `hidden_icon`.
7. **Forget + reconnect:** PC Forget marked the device revoked; check-in, `/files/check`,
   uploads and rule updates returned 403; the app cleared its local registration, showed
   "Device forgotten", and did not silently re-register on relaunch. Existing files
   stayed in Library/Version History. "Connect again" registered a new device id and
   resumed syncing.

Not exercised on this emulator (still worth checking on a physical phone over real
Tailscale):

- Real Tailscale routing/DNS and the hardcoded `DEFAULT_SERVER_URL` on a phone (the
  emulator test build used `http://10.0.2.2:8000` because the host loopback is not
  reachable from the emulator).
- Mid-upload network loss / airplane-mode chunk resume (covered by `ChunkedUploaderTest`
  and server resumable-upload tests, but not killed mid-transfer on device).
- Partial media access ("Select photos and videos"), permission revocation/regrant, and
  the media-access card.
- Adding/switching a second server in the Settings dialog.
- The secondary `NEW_OUTGOING_CALL` path: it is a protected broadcast that `adb shell`
  cannot inject and the dialer handles `*#*#4357#*#*` via `Telephony.SECRET_CODE`
  first. Its code matching is covered by `OutgoingCallReceiverTest`; on a real phone it
  remains best-effort for older/stripped dialers.

## Limitations / notes

- WorkManager periodic work is best-effort and scheduled hourly; OEM battery
  optimizations can delay it further. Opening the app always triggers an immediate sync.
  Keeping Home Syncer's battery setting unrestricted and Tailscale connected on the phone
  improves reliability without adding a battery-hungry foreground service.
- Android 14 partial media access only exposes selected items; the screen surfaces this.
- The secondary `NEW_OUTGOING_CALL` receiver is limited by Android on modern versions;
  `Telephony.SECRET_CODE` and the remote `unhide` command are the reliable paths.
- Debug build is self-signed and suitable for sideloading; it uses ~10 MB.
- Local DB state is per server URL in `server_states`; switching servers does not delete
  the other server's synced cache or pending uploads.
