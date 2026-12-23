# Phase 4 Design: Self-Hosted Web Mirror

**Issues:** #14, #16, #18 (Milestone 4)
**Status:** Approved 2026-12-22
**Depends on:** Phase 2, for staged restore, the Keystore helper and the WorkManager setup

## Goal

The user runs a small server that holds a read-only copy of the inventory, for when the phone is lost, broken or offline. The phone stays the only source of truth and never waits for the mirror. A new or wiped phone can recover from it.

## Decisions

1. **The mirror runs on Node 24 with no npm packages.** Node includes the HTTP server, SQLite with full-text search, hashing and a test runner. There is no build step and nothing to update except the base image.
2. **HTTPS anywhere, plain HTTP only for private addresses.** This is the user's choice. See "Connection rules".
3. **Two secrets.** The sync token can overwrite and export everything, so it is used only by the phone. People open the web UI with a separate view password. Issue #16 does not mention viewer login, but the mirror shows serial numbers and notes.
4. **The mirror's own state decides what to send.** The phone asks which version the mirror holds instead of trusting a local checkpoint. This also handles a mirror that was reset or restored from its own backup. Issue #14 asks for a checkpoint in `sync_meta`; the phone still stores the last result there, but only for display.
5. **Every inventory has an ID.** Version numbers alone miss changes after a restore, because restored rows carry old numbers.
6. **Recovery downloads rows and builds the database on the phone.** The mirror would otherwise have to write a file that matches Room's internal checks.

## Inventory ID

`sync_meta` holds `sync.inventory_id`, a random UUID, and `sync.mirror_id`, the ID the mirror had after this phone's last successful sync. Any restore, from a backup or from the mirror, gives the phone a new inventory ID in the same transaction. `sync.*` keys stay out of backups.

| Mirror state | Phone does |
|---|---|
| Empty | Sends everything |
| Same ID, version not above the phone's | Sends rows newer than the mirror's version |
| Same ID, version above the phone's | Stops and asks |
| Different ID, equal to `sync.mirror_id`, version not above `sync.mirror_version` | Replaces the mirror. The user restored a backup on this phone, and the phone is the authority |
| Different ID, not known to this phone, or changed since by another phone | Stops and asks |

"Stops and asks" offers **Restore from Mirror** or **Replace Mirror**, each with a confirmation. An empty new phone can therefore never overwrite a full mirror by itself. If an old phone comes back after its replacement recovered from the mirror, it stops too.

## Protocol

JSON over HTTP under `/sync/v1`. Every call except `hello` needs `Authorization: Bearer <token>`.

| Call | Purpose |
|---|---|
| `GET /hello?nonce=` | Returns HMAC-SHA256 of the nonce, keyed with the token |
| `GET /health` | Protocol version, inventory ID, version, item and file counts, last sync time |
| `POST /delta` | `inventoryId`, `replaces`, `baseVersion`, `version` and the changed rows. Returns `missingBlobHashes` |
| `PUT /blobs/{sha256}` | Stores one file |
| `GET /blobs/{sha256}` | Returns one file, for recovery |
| `GET /export` | Returns all rows, including tombstones |

A sync runs these steps:

1. Call `hello` with a random nonce and check the answer. Stop if it is wrong.
2. Call `health` and apply the table above.
3. Read all changed rows in one database transaction and send them. Items carry their label IDs. A sync without changes still sends an empty delta, so files that failed earlier are found again.
4. Upload each missing file. Each one is complete on its own, so an interrupted sync resumes.

On the mirror, a delta is one transaction. It is refused with 409 if the inventory ID does not match and `replaces` does not name the current one, or if `baseVersion` is above the mirror's version. Sending the same delta twice gives the same result. With `replaces`, all old rows are removed in the same transaction.

The mirror accepts a file only if an active attachment refers to it. It writes to a temporary file, checks the SHA-256, then renames it. After each delta it deletes files that no active attachment uses. Tombstones are kept, so that recovery is complete; the web UI hides them.

A file that is missing or damaged on the phone does not stop the sync. The result lists how many were skipped. Small files go first, and a file that fails does not hold up the others.

## Connection rules

- `https://` works for any host, with normal certificate checks.
- `http://` works only if every address the host resolves to is loopback, private, link-local, or in the Tailscale range `100.64.0.0/10`. This is checked before every sync, not only when saving.
- Android cannot limit plain HTTP to address ranges in its configuration, so the app allows it globally and enforces the rule in one connection class. OpenRouter keeps its fixed `https://` address.
- Redirects are refused, so the token cannot be forwarded.
- `hello` protects the user on other networks: `192.168.1.5` may be a stranger's device there. The phone sends neither the token nor any data until the server has proved that it knows the token.
- **Remaining risk with HTTP:** others on the same network can read the token and the inventory, or relay the traffic. The app says so next to the address field when the address starts with `http://`.

## Mirror server

`web-mirror/` contains the server, a small web UI, tests, `Dockerfile`, `docker-compose.yml` and a README with setup steps for Caddy and Tailscale.

- **Configuration:** `SYNC_TOKEN` (at least 32 characters), `VIEW_PASSWORD` (at least 12), `DATA_DIR`, `PORT`. The server does not start if a secret is missing or too short, or if both are equal.
- **Storage:** one SQLite file and a content-addressed file folder in one volume. The container does not run as root.
- **Limits:** 64 MB for a delta and 2 GB for a file. Both can be changed.
- **Login:** a password form and a session cookie that is `HttpOnly` and `SameSite=Strict`, and `Secure` behind HTTPS. Sessions last 12 hours and end when the server restarts. Each wrong password is slowed down. There is no lockout, because it would let strangers keep the owner out. Secrets are compared in constant time.
- **Web UI:** item list with search, location tree, label and archived filters, and item details with photos, videos and PDFs. Video supports seeking. It cannot change anything. The banner reads "Fallback Mirror — Last synced from Android: <time>".
- **Untrusted content:** text is never inserted as HTML, a content security policy blocks outside resources, and only known photo, video and PDF types open inline. Everything else downloads.

**Limits to accept:** the mirror stores data unencrypted because search needs it, so its operator can read everything. It has no thumbnails, so items with many photos load slowly. Thumbnails can be added later without changing the protocol.

## Phone

`sync/` holds the settings store, the client, the engine and the worker. HTTP uses the platform client, as in Phase 3.

- **Recovery:** download the rows, check free space, then download files into the media store with hash checks. Build a staged database and hand it to the Phase 2 restore, which validates it and replaces the live rows in one transaction. A failure before that leaves the inventory unchanged. All LAN sessions end, as with any restore. Files that the mirror does not have, or has only damaged, are reported and do not stop the recovery. A sync follows at once, so an old phone has to ask from then on.
- **Exclusion:** one lock covers sync, backup and restore where they conflict. A sync never blocks normal use.
- **Schedule:** every 6 hours, on unmetered networks by default. Network errors retry with exponential backoff. A wrong token, a failed `hello` or an ID conflict does not retry, because it needs the user. There is no notification; Web Sync shows the problem.
- **Web Sync screen** under Tools: address, token (Keystore-encrypted, never shown again), Wi-Fi only, Test Connection, Sync Now, Restore from Mirror, Replace Mirror when there is a conflict, last result, and Disconnect. Disconnect removes the address, token and schedule from the phone and leaves the mirror's data alone.

**LAN API**, behind existing auth:

- `GET /api/v1/sync/status`: configured or not, host, last result, running or not. Never the token.
- `POST /api/v1/sync/now`: starts a sync and returns at once.

The LAN web UI shows the status and a Sync Now button. Setup, recovery and replacing the mirror happen only on the phone.

## Tests

- **Mirror, with Node's test runner against a real server:** repeated deltas, tombstones, replacement, ID and version conflicts, rollback of a bad delta, wrong hash, unreferenced file, file cleanup, missing and wrong tokens, view password, search, filters, byte ranges, and hostile text and file types.
- **Phone:** every row of the ID table, incremental sync, retry after a failure between files, skipped files, address rules including names that resolve to public addresses, refused redirects, a failed `hello` sending no token, and recovery including a failure midway.
- **App and LAN:** view model states, validation, disconnect, worker constraints and retries, routes with and without a session, and absence of the token in every response.
- **End to end:** the emulator syncs to the mirror in Docker, the web UI is checked in headless Chromium, and a wiped app recovers everything.

## Out of scope

Editing on the mirror, two-way sync, several mirrors, thumbnails, and encryption of stored mirror data.
