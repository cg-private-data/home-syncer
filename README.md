# Home Syncer

Private, automatic media sync from Android phones to your own PC over Tailscale.

- **`server/`** — FastAPI + SQLite PC server: per-device SHA-256 dedup, resumable chunked
  uploads, version history with restore/delete, device sync rules, remote commands, and
  server-rendered dark-theme Library / Version History / Devices pages (Library sorting,
  grid/list views, in-page photo/video/audio/PDF preview, and whole-file deletion with
  confirmation and feedback).
- **`app/`** — sideloaded Kotlin + Jetpack Compose Android app: auto-registers on first
  launch (no pairing code), requests media permissions with a one-time rationale, scans
  MediaStore and uploads in the background via WorkManager with resumable 1 MiB chunks
  and a persistent pending-uploads queue, hides its launcher icon with recovery code
  `*#*#4357#*#*` (plus a remote unhide command), and mirrors sync rules in Settings.

See **[server/README.md](server/README.md)** and **[app/README.md](app/README.md)** for
full setup, configuration, API, recovery-code and on-device verification details.

## Quick start

1. **Server (PC, on your tailnet):**

   ```bash
   cd server
   uv sync
   uv run python -m app.main          # http://0.0.0.0:8000
   ```

   Open the control pages at `http://127.0.0.1:8000/`, `/versions`, `/devices`.

2. **App (phone, also on Tailscale):** point it at your PC's Tailscale address and build:

   ```bash
   cd app
   ./gradlew assembleDebug -Phomesyncer.serverUrl=http://100.118.72.9:8000
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

   Replace `100.118.72.9` with the output of `tailscale ip -4` on the PC. The default
   fallback in `app/build.gradle.kts` is also `http://100.118.72.9:8000`; set the property
   (or edit the fallback) before building.

3. Open Home Syncer once on the phone, allow media access, and leave it — background sync
   registers the device and uploads new photos, videos and audio. Check the PC Library to
   confirm files arrive.

## Tests

```bash
cd server && uv run pytest -q                        # 43 tests
cd app && ./gradlew testDebugUnitTest assembleDebug  # 26 unit tests + APK
```

Verified end to end on an Android 17 x86_64 emulator against the live FastAPI server:
auto-register and permissions, background upload of photos/videos/audio (including a
2-chunk upload), rename dedup, version restore/delete, pause/resume/rescan/unhide and
forget commands, sync-rule changes from both the PC and the phone, icon hiding with
dialer recovery (`*#*#4357#*#*`), and revoke/`Connect again`. See
[app/README.md](app/README.md#on-device-verification) for what was covered and what still
needs a physical phone over Tailscale.

## Important notes

- **Tailscale only:** the server has no authentication. Bind it to your tailnet / private
  network and never expose it to the public internet. The app permits cleartext HTTP only
  because Tailscale encrypts the tunnel.
- **Backup warning:** syncing to one PC is not a backup. Keep a second copy of the server's
  `data/` folder and `home_syncer.db` (another disk, NAS, or cloud backup). The phone's
  media is never deleted by Home Syncer; deleting a version or whole file on the PC only
  affects the PC.
- **Icon recovery:** after hiding the app icon in Settings, reopen the app by dialing
  `*#*#4357#*#*` on the phone keypad, or use **Unhide icon** on the PC Devices page while
  the phone can still reach the server.
- **Forget device:** revokes the device immediately (403 on all device endpoints); synced
  files remain on the PC. The phone must tap **Connect again** to pair as a new device.
