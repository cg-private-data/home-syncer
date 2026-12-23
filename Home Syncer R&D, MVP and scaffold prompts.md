# Home Syncer: R&D, MVP and Scaffold Prompts

Dec 23, 2026 · @Hadi Alam

Final scope: a sideloaded Android app with a hidden icon that auto-registers to one hardcoded Tailscale server(Personal DB) address on first launch (no pairing code), hashes and uploads new media in the background, and gives full control — library, version history, per-device sync rules, remote commands — from a web page on the PC.

## What changed this round

- **Hidden app icon.** Settings has a “Hide app icon” toggle. Once hidden, you reopen the app by dialing a recovery code on the phone’s dialer. Sideload-only — Google Play restricts apps that hide their own icon, treating it as stalkerware behavior.
- **PC control, beyond the library.** A new Devices page on the PC lists every paired phone with per-device sync checkboxes and buttons: Sync now, Rescan, Pause/Resume, Unhide icon, Forget device.
- **Remote commands.** The PC can queue a command (rescan, pause, unhide, forget) that the phone picks up and runs on its next check-in.
- **One hardcoded default server, no pairing code.** The app bakes in your PC’s Tailscale address as `DEFAULT_SERVER_URL`. On first launch it seeds that address into a local servers table and auto-registers itself — nothing to type or copy. Settings lets you add other server addresses later (a second PC, a replacement machine) and switch which one is active.

## R&D

**Why not just use Immich.** Immich already self-hosts photo/video backup with automatic background upload and dedup, but it has no audio backup and no Git-style version history — both on your list. Its 3.0 release made Android background backup notably more reliable, which is the main thing that used to make a DIY app risky.

**Why not Git itself.** Git’s content-addressing idea (every object identified by a hash of its bytes) is exactly what “don’t re-send what you already have” needs. But Git’s object store and diffing cope badly with many large binary files — repacking a repo full of videos is slow and bloats fast. So the app borrows the idea (hash-identify every file) without using Git as the storage engine.

**Why phone → server → database, not phone → database directly.** A hardcoded database endpoint baked into an APK is readable by anyone who unpacks the app. Routing through a small server that alone touches the database keeps credentials off the phone, and Tailscale keeps the server off the public internet without port forwarding.

| Part | Choice | Why |
| --- | --- | --- |
| Phone app | Kotlin + WorkManager | Native background work on Android; survives process death and reschedules itself |
| Server | FastAPI (Python) | Small, fast to iterate on, easy hash-check and upload endpoints |
| Database | SQLite → PostgreSQL later | SQLite is enough for one PC; swap in Postgres if the library grows large |
| Media storage | Plain folders on disk | Only path, hash, size and date live in the database — files stay files |
| Remote access | Tailscale | Encrypted private network, no port forwarding, works behind ISP-shared NAT |
| Dedup / versioning | SHA-256 content hash | Identifies a file by its bytes, independent of name or location; a changed file gets a new hash and a new version, old one kept |

**Background limits (still true, plan around them).** Android delays background work to save battery and caps data-sync foreground services at 6 hours in any 24-hour window. On iPhone the OS alone decides when background tasks run — one more reason this MVP targets Android first.

## Architecture and sync flow

**Connection path**

```
Android app (hidden icon)
   ↓  Tailscale (private, encrypted network — no port forwarding)
FastAPI server, running on the PC
   ↓
SQLite database  +  media files on disk
```

The PC web page (library, version history, Devices page) talks to the same FastAPI server, over the same Tailscale network, from a browser.

**What happens to one new file on the phone**

1. A background job (WorkManager) notices a new photo, video or audio file.
2. The app computes its SHA-256 hash — a fingerprint of the file’s bytes, not its name or location.
3. It asks the server: “Do you have this hash?”
4. **Known hash →** nothing is sent. **Unknown hash →** the file uploads, in chunks, so a dropped connection resumes instead of restarting.
5. The server records the file, its hash, and — if a prior version with a different hash shares the same original path — links it as a new version, keeping the old one.
6. If the job fails (no internet, app killed), WorkManager retries later automatically.

**Remote commands (new this round)** ride the same channel in reverse: the PC writes a row into a `commands` queue; the phone’s next check-in reads and executes it (rescan, pause, unhide, forget), then marks it done.

## MVP scope

**Phone app**

- Install the APK (sideloaded) and it’s running — no login, no code, no URL to type.
- Auto-registers to the hardcoded `DEFAULT_SERVER_URL` on first launch.
- Background job watches for new photos, videos and audio; hashes, dedups, uploads, retries on failure.
- Settings: current server address, “Add another server” + switch active server, “Hide app icon” toggle with a dialer recovery code.
- Hidden icon still runs its background job normally — hiding only removes the launcher icon.

**PC server (FastAPI)**

- Receives hash-check and upload requests; writes files to disk; records path, hash, size, date, version lineage in SQLite.
- Serves the web pages below.
- Reads the `commands` queue and hands pending commands to a phone on its next check-in.

**PC web page**

- **Library** — browse everything synced, by device and date.
- **Version history** — see every version of a file, restore or delete any version (deleting on the phone never deletes from the PC).
- **Devices** — one row per paired phone: last check-in, storage used, per-device sync checkboxes (photos / video / audio on or off), and buttons for Sync now, Rescan, Pause/Resume, Unhide icon, Forget device.

**Explicitly out of scope for MVP:** iPhone support, cloud storage (everything stays on your PC), real-time (not just background) sync, and a second backup copy — you still need your own backup strategy for the PC disk.

## Data model and API

**Tables**

| Table | Key fields |
| --- | --- |
| devices | id, name, server\_registered\_at, last\_seen\_at, paused (bool), hidden\_icon (bool) |
| files | id, device\_id, hash (sha256), original\_path, size, mime\_type, created\_at, version\_of (nullable, self-FK) |
| device\_sync\_rules | device\_id, media\_type (photo / video / audio), enabled (bool) |
| commands | id, device\_id, type (rescan / pause / resume / unhide / forget), status (pending / done), created\_at |
| servers (on-phone, local SQLite) | url, is\_active, added\_at |

**API endpoints**

| Method | Path | Purpose |
| --- | --- | --- |
| POST | /devices/register | Phone auto-registers itself on first launch (no code) |
| POST | /files/check | “Do you have this hash?” — returns known / unknown |
| POST | /files/upload | Chunked upload of an unknown file |
| GET | /library | List files, filterable by device and date |
| GET | /files/{id}/versions | Version history for one file |
| POST | /files/{id}/restore | Restore an earlier version |
| DELETE | /files/{id} | Delete a file (PC-side only; a phone-side delete never calls this) |
| GET | /devices | List paired devices with status, for the Devices page |
| PATCH | /devices/{id}/sync-rules | Set per-device sync rules (photo/video/audio on or off) |
| POST | /devices/{id}/commands | Queue a remote command (rescan, pause, resume, unhide, forget) |
| GET | /devices/{id}/commands/pending | Phone polls for a command on check-in |
| POST | /devices/{id}/commands/{cmd\_id}/ack | Phone marks a command done |

## Scaffold prompts

Paste these one at a time into your coding agent, in an empty project folder. Check each output before moving to the next. Attach screenshots of the screen designs when you reach prompts 2 and 3.

**Prompt 0 — project skeleton**

```
Set up two sibling folders: /server (Python, FastAPI) and /app (Android, Kotlin).
In /server, scaffold a FastAPI app with SQLite via SQLAlchemy, a health-check endpoint
at GET /health, and a .env-based config for the data directory and database path.
In /app, scaffold a minimal Android app (Kotlin, single Activity) targeting API 26+,
with a DEFAULT_SERVER_URL constant placeholder and a local Room database with one
table: servers(url, is_active, added_at).
```

**Prompt 1 — server: devices + hash-check**

```
In /server, add SQLAlchemy models for devices and files per this schema:
devices(id, name, server_registered_at, last_seen_at, paused, hidden_icon)
files(id, device_id, hash, original_path, size, mime_type, created_at, version_of)
Add endpoints:
POST /devices/register -> creates a device row, returns its id. No auth code needed,
  this only runs on a Tailscale-private address.
POST /files/check {device_id, hash} -> {known: bool}
Write tests for both.
```

**Prompt 2 — server: chunked upload + versioning**

```
Add POST /files/upload, accepting chunked multipart upload with a hash and
original_path in the form data. On completion: write the file to
./data/{device_id}/{hash}, insert a files row, and if a file already exists at the
same original_path with a different hash, set version_of to point at the prior row
(keep the old file too, no delete). Add GET /library?device_id=&since=  and
GET /files/{id}/versions. Match the Library and Version History screen designs
(attached) for what fields each endpoint needs to return.
```

**Prompt 3 — Android: auto-connect + background sync**

```
In /app, on first launch: seed the servers table with DEFAULT_SERVER_URL as the
active server, call POST /devices/register against it, and store the returned
device_id. Build a WorkManager periodic job that scans MediaStore for new photos,
videos and audio, computes SHA-256 per file, calls /files/check, and uploads
unknown files in 1MB chunks with retry-with-backoff on failure. Build the home
screen (auto-connect, no code field) and Settings screen (server address,
"Add another server", switch active server) to match the attached designs.
```

**Prompt 4 — Android: permissions + dedup correctness**

```
Add the Android 13+ granular media permissions flow (READ_MEDIA_IMAGES,
READ_MEDIA_VIDEO, READ_MEDIA_AUDIO) with a one-time rationale screen. Verify the
hash-based dedup survives a renamed or moved file (hash lookup only, never by
path). Add a local "pending uploads" table so a killed app resumes without
re-scanning everything.
```

**Prompt 5 — PC web page: library + version history**

```
Build a simple server-rendered (Jinja2) or lightweight React page served by
FastAPI at GET / showing: a Library view (files grouped by device, filterable by
date) and a Version History view per file (list of versions with restore/delete
buttons calling POST /files/{id}/restore and DELETE /files/{id}). Match the
attached Library and Version History screen designs.
```

**Prompt 5b — icon hiding + remote commands**

```
Android: add a Settings toggle "Hide app icon" that disables the launcher activity-
alias (PackageManager.setComponentEnabledSetting) and registers a hidden
BroadcastReceiver on android.intent.action.NEW_OUTGOING_CALL that, on a specific
dialed code (e.g. *#*#1234#*#*), re-enables the icon. Add a background check (part
of the existing periodic job) that polls GET /devices/{id}/commands/pending and
executes rescan / pause / resume / unhide / forget, then calls the ack endpoint.
Server: add the commands table and the three endpoints (queue, list pending, ack)
from the data model above, plus a Devices page at GET /devices matching the
attached Devices screen design, with buttons that POST a command per device.
```

**Prompt 6 — polish pass**

```
Add structured logging on the server (one line per upload, dedup hit, and command
executed). Add a /server/README.md and /app/README.md documenting how to run each
piece, how to set DEFAULT_SERVER_URL before building the APK, and how Tailscale
fits in. Do not change any existing behavior in this pass.
```

## Risks and tests

| Risk | Why it matters | Test |
| --- | --- | --- |
| Background job delayed or killed by Android | “Sync the moment there’s internet” isn’t instant; 6h/24h foreground-service cap | Force-kill the app, confirm the pending-uploads table resumes the scan on next wake |
| Large video upload drops mid-transfer | A full re-upload wastes time and battery | Kill the network mid-chunk-upload, confirm it resumes from the last completed chunk |
| Renamed/moved file re-uploads as a duplicate | Defeats the whole point of hashing | Rename a synced file, confirm /files/check still reports it known |
| Locked out of a hidden phone | Icon hidden, dialer code forgotten or misremembered | Document the recovery code prominently in onboarding; verify unhide also works as a remote command from the PC |
| Stolen phone keeps syncing | Device still sends your photos to your PC after it’s out of your hands | Test Forget device actually revokes that device\_id server-side (not just hides it from the list) |
| PC is off or asleep | Nothing syncs until it’s back | Confirm the phone queues uploads locally and the background job retries on a schedule, not just on failure |
| Single disk failure loses everything | Syncing isn’t backup | Note in README: keep a second copy (another disk, or cloud) of the PC’s data folder |
