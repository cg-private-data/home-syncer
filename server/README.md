# Home Syncer — Server

FastAPI + SQLite server for Home Syncer. It receives chunked, resumable uploads from the
Android app, keeps every version of a file, deduplicates by SHA-256 per device, queues
remote commands for phones, and serves the server-rendered PC control pages (Library,
Version History, Devices).

## Requirements

- Python 3.11+ (developed and tested with Python 3.14)
- [`uv`](https://docs.astral.sh/uv/) for dependency management
- Tailscale on the PC and the phone (see [Tailscale](#tailscale))

## Run

```bash
cd server
cp .env.example .env        # optional: edit paths / host / port
uv sync
uv run python -m app.main   # uses HOME_SYNCER_HOST and HOME_SYNCER_PORT from .env
```

Or run with uvicorn directly (pass host/port flags; env PORT is only read by `python -m app.main`):

```bash
cd server
uv run uvicorn app.main:create_app --factory --host 0.0.0.0 --port 8000
```

Health check: `curl http://127.0.0.1:8000/health` → `{"status":"ok"}`.

### Run automatically at boot (systemd user service)

On this PC the server runs as a systemd **user** service with lingering enabled, so it
starts at boot without needing a login and restarts if it crashes:

```bash
systemctl --user status home-syncer.service
journalctl --user -u home-syncer.service -f
systemctl --user restart home-syncer.service
```

Unit file: `~/.config/systemd/user/home-syncer.service` (enabled via
`default.target.wants`, `loginctl enable-linger hadi`). It waits up to 60 s for
`/mnt/GREEN-L2` to be mounted before starting, runs the server from the `server/` working
directory so `.env` is loaded, and logs to the user journal. Tailscale's `tailscaled`
system service is also enabled at boot, so the PC's Tailscale address
(`100.118.72.9`, `cyber-green.tail805f2b.ts.net`) stays reachable after power-up.

Open the PC pages in a browser:

- `http://127.0.0.1:8000/` — Library (filter by device, time range and search; sort by
  newest, oldest, largest, smallest or name; switch between grid and list views; preview
  photos, videos, audio and PDFs in an in-page dialog; delete a whole file and all of its
  versions from the PC)
- `http://127.0.0.1:8000/versions` — Version History index (files with more than one version)
- `http://127.0.0.1:8000/files/{file_id}/versions` — per-file versions with in-page preview,
  **Restore** / **Delete**
- `http://127.0.0.1:8000/devices` — paired devices, sync rules, and remote commands

### Configuration

`.env` (all variables use the `HOME_SYNCER_` prefix, read from the `server/` working directory):

| Variable | Default | Meaning |
| --- | --- | --- |
| `HOME_SYNCER_DATA_DIR` | `./data` | Root folder for blobs: `{data_dir}/{device_id}/{sha256}` |
| `HOME_SYNCER_DB_PATH` | `./home_syncer.db` | SQLite database (WAL mode, foreign keys on) |
| `HOME_SYNCER_HOST` | `0.0.0.0` | Bind address used by `python -m app.main` |
| `HOME_SYNCER_PORT` | `8000` | Port used by `python -m app.main` |

`.env` is loaded from the current working directory, so start the server from `server/`.

## Tailscale

Home Syncer has **no login or pairing code**. It trusts anyone who can reach the API, so
keep it on your private tailnet and never port-forward it to the public internet. Remote
actions are allowlisted app/browser/share handoffs, not shell execution, but anyone with
API access can still queue them; each one requires review on the phone.

1. Install Tailscale on the PC and on the Android phone and sign in to the same tailnet.
2. Find the PC's Tailscale address: `tailscale ip -4` (for example `100.118.72.9`) or its
   MagicDNS name (`tailscale status`, e.g. `home-pc.tailnet.ts.net`).
3. Start the server bound to `0.0.0.0:8000` (or specifically to the Tailscale interface).
   Allow TCP 8000 in the host firewall for the tailnet interface only.
4. Build the Android app with that address as `DEFAULT_SERVER_URL`, e.g.
   `http://100.118.72.9:8000` (see `../app/README.md`).
5. Verify from the phone's browser that `http://100.118.72.9:8000/health` responds while
   connected to Tailscale.

Traffic inside Tailscale is already encrypted end-to-end by WireGuard; the app uses plain
HTTP inside the tailnet, which is why cleartext traffic is enabled in the app manifest.

## Backup warning

**Syncing is not backup.** The phone uploads to the PC, and the PC's `data/` folder plus
the SQLite database are the only server-side copy. If that disk dies, everything is gone.
Keep a second copy of both `data/` and `home_syncer.db` (another disk, NAS, or cloud
backup). For a consistent backup, stop the server first or use SQLite's backup API /
`.backup` command so the DB and blobs match. The server never deletes or modifies media on
the phone; deleting a version or a whole file in the web UI only removes it from the PC.

## API

JSON endpoints (the HTML pages are served on the same paths when the request sends
`Accept: text/html`):

| Method & path | Purpose |
| --- | --- |
| `GET /health` | Liveness check |
| `POST /devices/register` `{name}` | Create a device (no auth code, 201) |
| `POST /devices/{id}/checkin` `{hidden_icon?, paused?}` | Update `last_seen_at`/state; returns `device`, `sync_rules`, pending `commands` and typed `actions` |
| `GET /devices` | List non-revoked devices |
| `PATCH /devices/{id}/sync-rules` `{photo?, video?, audio?}` | Change per-device sync rules |
| `POST /devices/{id}/commands` `{type}` | Queue `rescan`, `pause`, `resume`, `unhide`, or `forget` |
| `GET /devices/{id}/commands/pending` | List pending commands |
| `POST /devices/{id}/commands/{cmd_id}/ack` | Mark a command done (idempotent) |
| `POST /devices/{id}/actions` `{type, payload}` | Queue a typed, review-on-phone action |
| `GET /devices/{id}/actions` | List recent action statuses (payloads are not returned) |
| `POST /devices/{id}/actions/{action_id}/status` `{status, detail?}` | Report blocked, handed off, declined, or failed |
| `POST /devices/{id}/actions/{action_id}/retry` | Requeue a blocked action before it expires |
| `POST /files/check` `{device_id, hash}` | Per-device hash dedup lookup → `{known}` |
| `POST /files/upload` `{device_id, hash, original_path, size, mime_type?, chunk_size?}` | Start a resumable upload session |
| `GET /files/upload/{upload_id}` | Session status and received chunk indices |
| `PUT /files/upload/{upload_id}/chunks/{index}` | Upload raw bytes for one chunk (max 8 MiB, default 1 MiB) |
| `POST /files/upload/{upload_id}/complete` | Verify size + SHA-256, assemble blob, create file/version row (201 new, 200 existing) |
| `GET /library?device_id=&since=&q=` | Current versions only (latest row per device + original path); `since` accepts ISO date/datetime |
| `GET /files/{id}/versions` | All versions of the file's path chain with `is_current` |
| `GET /files/{id}/download` | Serve the version's content inline for safe media types (images, video, audio, PDF); add `?download=1` (or use unsafe types) to force an attachment download with the original filename |
| `POST /files/{id}/restore` | Append a new current version reusing the version's blob (201) |
| `DELETE /files/{id}` | Remove one version/row; reparent children; unlink blob only when no row references it (204) |
| `DELETE /files/{id}/versions` | Remove the whole logical file at that device + path (all versions and upload links); unlink blobs only when no row references them; returns deleted count and updated stats |

### Behaviour details

- **Per-device dedup:** `/files/check` looks only at the calling device's files and
  verifies the blob exists. The phone checks by hash before uploading, never by path, so
  renamed or moved files are recognized as known.
- **Version chain:** uploading the same `(device_id, original_path)` with a different hash
  sets `version_of` to the previous latest row. Unchanged re-uploads return the existing
  latest row. Paths are compared exactly as sent by the phone.
- **Sync rules:** missing rules default to enabled. The app fetches them on check-in and
  also updates them from its Settings screen.
- **Commands and state:** `pause`/`resume`/`unhide` immediately update device state when
  queued, and acking re-applies the authoritative effect (so a stale check-in from the
  phone cannot win a race). `unhide` ack clears `hidden_icon`.
- **Remote actions:** `open_url` accepts only credential-free HTTP(S) URLs; `launch_app`
  lets the user choose a launchable app on the phone; `share_text` opens Android's share
  flow; `compose_message` opens an SMS composer for a manually entered phone number and
  body; `open_file` refers to an existing Library file ID. Actions expire after 24 hours.
  The phone must show a notification and the user reviews the exact data before continuing.
  Messages are never sent automatically. Notification-denied actions are marked blocked and
  can be retried from Devices. Terminal actions and forgotten-device actions have their
  payloads cleared; action payload contents are not written to server logs.
- **Forget:** sets `revoked_at` immediately, marks pending commands done, and returns 403
  for every device-facing endpoint afterwards (including `/files/check`, uploads, check-in,
  commands, and rule updates). Existing files stay in the Library and Version History.
  The phone clears its local registration on 403 and does not silently re-register.
- **Storage safety:** chunks are written atomically, completion verifies total size and
  SHA-256, and assembled blobs are written before the DB row commits; failed verification
  removes chunk files and returns 400.

## Structured logging

The server logs one line per event at `INFO` level on the `home_syncer` logger, e.g.:

```text
2026-12-24 21:04:27,108 INFO home_syncer event=upload_complete upload_id="..." file_id=1 device_id=1 hash="04..." size=4200000 version_of=null new_row=True
2026-12-24 21:04:27,200 INFO home_syncer event=dedup_hit device_id=1 hash="04..."
2026-12-24 21:04:28,001 INFO home_syncer event=command_acked command_id=1 device_id=1 type="rescan"
```

Other events: `device_registered`, `sync_rules_updated`, `command_queued`,
`device_forgotten`, `remote_action_queued`, `remote_action_updated`,
`remote_action_retried`, `remote_action_expired`, `upload_started`, `upload_failed`,
`file_restored`, `file_deleted`. Action payload contents are omitted. String values are
JSON-quoted so each event stays on a single line.

## Tests

```bash
cd server
uv run pytest -q
```

The suite uses FastAPI `TestClient` with isolated temp data dirs/DBs and covers devices,
check-in, sync rules, dedup, chunked/resumable uploads, hash verification, version
restore/delete, whole-file version-family deletion, commands/forget revocation, typed
remote-action validation/expiry/retry/status/payload clearing, web pages (filters, sorting,
grid/list view, in-page preview dialog, delete controls, remote-action forms/status, XSS
escaping), and structured log lines.

## Project layout

```text
server/
  app/
    main.py          # create_app factory, error handler, static mount
    config.py        # HOME_SYNCER_* settings
    models.py        # SQLAlchemy models (devices, rules, uploads, files, commands, actions)
    services.py      # business logic + structured log_event()
    storage.py       # atomic chunks, blob assembly/verification
    routes/          # devices.py, files.py, web.py
    templates/       # Jinja2: base, library, versions, versions_index, devices
    static/style.css # dark warm theme matching the design
  tests/             # pytest suites
```
