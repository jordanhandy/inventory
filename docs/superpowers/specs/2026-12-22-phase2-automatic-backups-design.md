# Phase 2 Design: Automatic Backups

**Issues:** #11, #13, #15 (Milestone 2)
**Status:** Approved 2026-12-22

## Goal

The user picks a folder once. The app then writes verified, optionally encrypted backups there on a schedule. Any backup can be restored from the phone or the LAN web UI without risking the live data if something goes wrong.

## Decisions

1. **Restore imports rows; it does not swap the database file.** Issue #11 says "swap atomically". Room holds the live file open, so a file swap needs a process restart and hand-written rollback. Instead, the staged snapshot opens as a second Room instance and its rows replace the live rows inside one transaction. SQLite supplies atomicity and rollback, screens refresh themselves, and the LAN server stays up.
2. **Snapshots use `VACUUM INTO`.** It gives a consistent copy without blocking on a WAL checkpoint. `VACUUM` can renumber rowids in tables with text primary keys, and `items_fts` refers to those rowids, so the snapshot's FTS index is rebuilt after the copy.
3. **Encryption is chunked AES-256-GCM.** A single GCM stream cannot release authenticated plaintext until its end, which is unsafe for multi-gigabyte media.
4. **Every restore signs out all LAN sessions.** Browsers must pair again.

## Archive format

An unencrypted backup is a `.zip`:

| Entry | Content |
|---|---|
| `manifest.json` (first) | `formatVersion`, `appVersion`, `schemaVersion`, `syncVersion`, `createdAt`, `encrypted`, and SHA-256 plus size for every other entry |
| `inventory.db` | Snapshot without `server_tokens` rows or `backup.*` / `ai.*` settings; `secure_delete` is on while they are removed |
| `media/<first 2 hex>/<sha256>` | Each blob referenced by an active attachment, once |

An encrypted backup (`.invbackup`) wraps the same ZIP. A header holds magic bytes, version, a random salt, the PBKDF2-HMAC-SHA256 iteration count (600,000) and a random nonce prefix. It is followed by 1 MiB GCM chunks. The chunk index and a final-chunk flag are authenticated along with the header, so reordering and truncation are detected. The reader caps the iteration count it will accept.

A referenced blob that is missing or corrupt does not stop the backup. It is left out, listed in the manifest, and reported as a warning.

## Export

Snapshot the database, clean it, hash it, write the manifest, then stream blobs, checking each hash against its name.

## Restore

1. Copy the source to app-private staging and decrypt it.
2. Validate the format and schema versions. Reject newer ones.
3. Accept only the entry names listed above, with no duplicates and no undeclared entries. Enforce declared sizes and free space while extracting.
4. Verify every checksum. Run `PRAGMA integrity_check` and a foreign key check on the staged database.
5. Open the staged database through Room, so future migrations apply to old backups.
6. Add blobs to the media store. This is additive and does not touch live rows.
7. In one transaction, with foreign keys deferred, clear and refill the inventory tables. Set `current_sync_version` to the higher of the live and restored values. Keep local `backup.*` and `ai.*` settings.
8. Queue thumbnails and remove unreferenced blobs.

A failure before step 7 commits leaves the inventory unchanged. One mutex prevents concurrent backup and restore.

**Media cleanup:** `deleteUnreferenced` skips `.tmp` files and anything modified in the last 24 hours, so it cannot delete an upload whose database row is not written yet. It runs only after a restore.

**Schema:** `exportSchema` is turned on. The schema stays at version 1.

## Schedule, destination and retention

- Settings live in `sync_meta` under `backup.*`: enabled, daily or weekly, charging-only, unmetered-only, retention count (default 5), folder URI, and last result.
- The passphrase is encrypted with an Android Keystore key and held in private preferences. It never leaves the device, so the UI warns that a lost passphrase means an unreadable backup.
- `AutomaticBackupWorker` writes a `.partial` file, reads it back to verify it, then renames it. Only then does it prune.
- Pruning touches only files named `inventory-auto-<install tag>-<timestamp>` with one of the two extensions. The random tag keeps two phones that share a folder from deleting each other's backups. Manual backups and other files are never deleted.
- Failures are recorded and raise a notification. A revoked folder permission or a bad passphrase is not retried; I/O errors back off and retry.

**Known limit:** Android normally stops background work after about 10 minutes. The worker asks for foreground execution, but Android may refuse when the app is in the background. Very large media libraries can therefore time out. That is reported as a failure and the partial file is removed. Incremental backup would be the fix and is out of scope.

## Interfaces

**Android:** Tools gains a Backups screen with folder, schedule, retention, encryption, Back up now, Restore (with a confirmation that states what is replaced) and last result.

**LAN API**, all behind existing auth:

- `GET /api/v1/backups/status`: schedule and last result. Never returns the passphrase or folder URI.
- `POST /api/v1/backups/export`: a form post, so the browser streams the download to disk instead of memory.
- `POST /api/v1/backups/restore`: multipart archive, optional passphrase, and a required `confirm=true`.

The schedule is read-only on the web because the folder picker exists only on Android.

**Security note:** the LAN server uses plain HTTP. A passphrase typed in the web UI, and an unencrypted export, can be read by others on that network. The web UI says so.

## Code layout

`backup/` holds the archive codec, crypto, engine, settings, SAF destination and worker. The Keystore helper is a separate small class because Phase 3 reuses it. WorkManager is the only new library.

## Tests

- Round trip: export, wipe, restore, both plain and encrypted; search works afterwards.
- Rejections: wrong passphrase, truncation, reordered chunks, bad checksum, path traversal, undeclared entry, oversized entry, newer schema.
- A failure injected mid-transaction leaves the original data intact.
- Exported databases contain no session tokens or local settings.
- Retention, constraints, failure recording and worker results with a fake engine.
- ViewModel states and Ktor route tests, including unauthenticated calls and missing confirmation.
- Emulator check: SAF folder, scheduled run, notification, Keystore.
