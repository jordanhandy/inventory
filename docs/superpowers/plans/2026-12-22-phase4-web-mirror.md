# Phase 4 Web Mirror Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (or superpowers:subagent-driven-development) to implement this plan task by task. As in Phase 3, the steps give interfaces, rules and tests rather than full code. If separate agents implement it, they need the spec as well.

**Goal:** Keep a read-only copy of the inventory on a self-hosted server, and recover a phone from it.

**Architecture:** `web-mirror/` is a Node server with SQLite and a file folder. On the phone, a new `sync/` package asks the mirror what it holds, sends newer rows in one request, then uploads missing files. Recovery builds a staged Room database and hands it to the Phase 2 restore.

**Tech Stack:** Node 24 (`node:http`, `node:sqlite`, `node:crypto`, `node:test`), Docker, Kotlin 2.4.21, Room, WorkManager, `HttpURLConnection`, Compose, Ktor.

**Spec:** `docs/superpowers/specs/2026-12-22-phase4-web-mirror-design.md`

## Global Constraints

- The phone is the only source of truth. No phone feature waits for the mirror.
- No npm packages and no new Android libraries.
- `SYNC_TOKEN` has at least 32 characters, `VIEW_PASSWORD` at least 12, and they differ.
- Limits: 64 MB per delta, 2 GB per file, both configurable on the mirror.
- `https://` for any host. `http://` only if every resolved address is loopback, private, link-local or in `100.64.0.0/10`. No redirects.
- Neither the token nor inventory data is sent before `hello` succeeds.
- The token is never logged, backed up, shown again, or returned by any API.
- `sync.*` keys in `sync_meta` stay out of backups.
- Background sync runs every 6 hours, on unmetered networks by default.
- Banner text: `Fallback Mirror — Last synced from Android: <time>`.
- Each task: failing test, watch it fail, minimum code, all tests green, commit.

## Review Focus

- A phone that was wiped, or an old phone that comes back, never overwrites the mirror without a confirmation.
- A local backup restore that removes items also removes them from the mirror at the next sync.
- A connection that drops after the mirror saved a delta, but before the phone got the answer, leads to a correct next sync.
- An edit made on the phone during a sync is not lost: it is in this delta or the next one.
- Hostile item text, filenames and MIME types cannot run script in the mirror's web UI.

## Decisions made while planning

- `node:sqlite` works in Node 24 but still prints an "experimental" warning. The Docker image pins the Node major version, and the tests cover every query. If a later Node version changes the module, only `store.mjs` is affected.
- A sync and a restore can overlap safely, because the delta is read in one transaction together with its inventory ID. So sync needs only its own lock, not the backup lock.
- The mirror's UI is a small new page that reuses the LAN UI's colors and spacing. The LAN UI's 2,360-line script is mostly editing code and would be hard to strip down.
- The final container check needs Docker Desktop running on this Mac. The daemon is currently stopped. Everything else runs with Node directly.

## Task 1: Mirror storage and sync API (#16, #14)

**Files:**
- Create: `web-mirror/src/store.mjs`, `web-mirror/src/server.mjs`, `web-mirror/src/config.mjs`, `web-mirror/src/main.mjs`, `web-mirror/package.json` (no dependencies)
- Test: `web-mirror/test/sync.test.mjs`

**Interfaces, produced:**
- `openStore(dataDir)` returns `{ health(), applyDelta(delta), missingBlobs(), putBlob(sha, stream), blobFile(sha), exportAll(), searchItems(query), item(id), locations(), labels(), close() }`
- `createServer({ store, syncToken, viewPassword, maxDeltaBytes, maxBlobBytes })` returns an `http.Server`
- `readConfig(env)` throws an error that names the wrong setting, without its value
- JSON delta: `{ protocol: 1, inventoryId, replaces, baseVersion, version, locations, labels, items, attachments }`. Rows use the field names of `model/Models.kt`; items add `labelIds`; prices stay integer cents.
- `hello`: `{ protocol: 1, proof }`, where `proof` is the hex HMAC-SHA256 of the UTF-8 nonce with the token as key. The nonce must be 32 to 128 hex characters.
- `health`: `{ protocol, inventoryId, version, items, attachments, blobs, lastSyncedAt }`. An empty mirror has `inventoryId: null` and `version: 0`.

**Rules:**
- `applyDelta` runs in one transaction: check ID and base version, clear old rows if `replaces` matches, upsert, rebuild the changed items' labels and search text, then save ID, version and time. File cleanup runs after the commit.
- `putBlob` refuses hashes that no active attachment uses, writes to a temporary file, checks size and hash, then renames. Leftover temporary files are removed at startup.
- Hash parameters must match `^[0-9a-f]{64}$` before they reach the file system.

**Steps:**
- [ ] Write tests: first full delta; same delta twice; incremental update; tombstone hides the item and removes its file; label removed from an item; 409 for a foreign ID; `replaces` clears old rows; 409 for a base version above the mirror's; an invalid row rolls back everything; `missingBlobHashes`; wrong hash leaves no file; unreferenced hash refused; path traversal refused; size limits return 413; 401 without a token and with a wrong one; `hello` proof; export holds tombstones; data survives a restart; each config error.
- [ ] Run `node --test web-mirror/test/`. Expect failures for missing modules.
- [ ] Implement, rerun until green, commit `feat: add mirror server storage and sync API (#16, #14)`.

## Task 2: Mirror web UI, login and Docker (#16)

**Files:**
- Create: `web-mirror/public/{index.html,app.js,styles.css}`, `web-mirror/Dockerfile`, `web-mirror/docker-compose.yml`, `web-mirror/README.md`
- Modify: `web-mirror/src/server.mjs`
- Test: `web-mirror/test/web.test.mjs`

**Interfaces, produced:** `POST /login`, `POST /logout`, and with a session: `GET /api/status`, `/api/items?q=&location=&label=&archived=&offset=`, `/api/items/{id}`, `/api/locations`, `/api/labels`, `/files/{sha256}`.

**Rules:**
- The sync token does not open the web UI, and a session does not open `/sync/v1`.
- Each failed login delays the next answer, up to 5 seconds, for all clients together. A per-address limit fails behind a reverse proxy.
- The file response takes its type from the attachment row. JPEG, PNG, WebP, GIF, HEIC, MP4, WebM, QuickTime, 3GPP and PDF open inline; all others download as `application/octet-stream`. Every response has `nosniff` and a content security policy.
- Search uses prefix matches over the same fields as the phone. A location filter includes nested locations.
- Text enters the page through `textContent` only.

**Steps:**
- [ ] Write tests: login right and wrong; session cookie flags; expiry; routes without a session return 401; search by name, serial number and custom field; search characters such as `"` and `*` do not cause errors; nested location; label; archived; paging; deleted items and their files return 404; byte ranges including an invalid one; an SVG and an HTML attachment download instead of opening; filename with quotes and line breaks; no `innerHTML` and no outside URL in `public/`.
- [ ] Watch them fail, implement, rerun until green.
- [ ] Check in headless Chromium at 1280 and 390 px wide: login, search, tree, details, video seek, empty mirror, script errors.
- [ ] Commit `feat: add mirror web UI, login and container setup (#16)`.

## Task 3: Inventory ID and changed rows on the phone (#14)

**Files:**
- Create: `app/src/main/java/com/inventory/app/sync/SyncModels.kt`, `sync/SyncSettings.kt`, `sync/SyncSource.kt`
- Modify: `data/InventorySnapshotStore.kt`, `data/Daos.kt`
- Test: `sync/SyncSourceTest.kt`, `data/InventorySnapshotStoreTest.kt`

**Interfaces, produced:**
- `@Serializable` classes `MirrorHealth`, `MirrorDelta`, `MirrorExport`, `DeltaResult(missingBlobHashes)`
- `SyncSettings(url: String?, wifiOnly: Boolean = true)`, `SyncResult(at, success, version, uploadedFiles, skippedFiles, error, conflict)`, `SyncSettingsStore(dao)` with `settings`, `save`, `lastResult`, `record`, `mirrorId`, `setMirrorId`, `clear`
- `SyncSource(db)` with `state(): PhoneState(inventoryId, version)` and `changesSince(version): MirrorDelta`

**Rules:** the inventory ID is created on first use. `replaceWith` writes a new one inside its transaction. `exportTo` also deletes `sync.%`.

**Steps:**
- [ ] Write tests: ID is stable; a restore changes it; a failed restore keeps it; exported backups contain no `sync.*`; only newer rows, including tombstones and label changes from `setItemLabels` and each bulk action; rows and ID come from one transaction.
- [ ] Watch them fail, implement, run the full unit suite, commit `feat: track inventory identity and changed rows (#14)`.

## Task 4: Mirror client and address rules (#14)

**Files:**
- Create: `sync/MirrorAddress.kt`, `sync/MirrorClient.kt`
- Modify: `AndroidManifest.xml` (`usesCleartextTraffic`)
- Test: `sync/MirrorAddressTest.kt`, `sync/MirrorClientTest.kt` (real CIO server)

**Interfaces, produced:**
- `parseMirrorUrl(text): URL` throws `IllegalArgumentException` with a message for the user
- `requireAllowed(url, resolve: (String) -> List<InetAddress>)`
- `SyncException(reason, message)` with `Reason { NOT_CONFIGURED, BAD_ADDRESS, OFFLINE, WRONG_SERVER, BAD_TOKEN, CONFLICT, TOO_LARGE, LOW_STORAGE, FAILED }`; only `OFFLINE` and `FAILED` retry
- `MirrorClient(url, token)` with `health()`, `sendDelta(delta)`, `upload(sha, file)`, `export()`, `download(sha, consume)`. Its first call always runs `hello`.

**Steps:**
- [ ] Write tests: address table with IPv4, IPv6, mapped IPv4, Tailscale, public, a name with one public address, credentials in the URL, and a base path; wrong proof means that the server saw no `Authorization` header and no body; token on later calls; redirect refused; 401, 409, 413, 507, 5xx, timeout and offline; cancellation closes the connection; messages never contain the token.
- [ ] Watch them fail, implement, rerun, commit `feat: add mirror client with address rules (#14)`.

## Task 5: Sync engine (#14)

**Files:**
- Create: `sync/SyncEngine.kt`
- Test: `sync/SyncEngineTest.kt`, with a fake mirror that follows the protocol

**Interfaces, produced:** `SyncEngine(source, settings, secrets, blobStore, connect, clock)` with `running: StateFlow<Boolean>`, `test(url, token): MirrorHealth`, `sync(replaceMirror: Boolean = false): SyncResult`.

**Steps:**
- [ ] Write one test for each row of the spec's ID table, plus: no change still finds missing files; failure after file 1 of 3 resumes with 2 files; lost answer after a saved delta; edit during a sync arrives by the next one; missing and damaged local files are skipped and counted; a second sync while one runs is refused; failures are recorded; nothing but `sync.*` keys changes on the phone.
- [ ] Watch them fail, implement, rerun, commit `feat: add mirror sync engine (#14)`.

## Task 6: Recovery from the mirror (#14)

**Files:**
- Create: `sync/MirrorRecovery.kt`
- Modify: `backup/BackupEngine.kt`
- Test: `sync/MirrorRecoveryTest.kt`

**Interfaces, produced:** `BackupEngine.restoreDatabase(build: suspend (File) -> Unit, beforeCommit: suspend () -> Unit)`, which shares the lock, staging, validation and cleanup of `restore`. `MirrorRecovery.recover(): Int` returns the number of files the mirror did not have.

**Rules:** check free space from the attachment sizes before downloading. Files already on the phone with the right hash are not downloaded. `sync.mirror_id` is set to the mirror's ID in the same transaction, so the next sync replaces the mirror without asking.

**Steps:**
- [ ] Write tests: push, wipe, recover gives equal rows, labels, tombstones and files; search works afterwards; the next sync is accepted; the old phone's next sync stops with `CONFLICT`; a broken download, a wrong hash, an invalid export and low storage each leave the inventory unchanged; sessions end.
- [ ] Watch them fail, implement, rerun all backup tests, commit `feat: recover the inventory from the mirror (#14)`.

## Task 7: Schedule and Web Sync screen (#18)

**Files:**
- Create: `sync/WebMirrorSyncWorker.kt`, `ui/tools/WebSyncViewModel.kt`, `ui/tools/WebSyncScreen.kt`
- Modify: `AppContainer.kt`, `ui/tools/ToolsScreen.kt`, `ui/navigation/AppNavHost.kt`
- Test: `sync/WebMirrorSyncWorkerTest.kt`, `ui/tools/WebSyncViewModelTest.kt`

**Rules:** Save only after Test Connection succeeds. Show the HTTP warning as soon as the address starts with `http://`. Recovery and replacement each need a confirmation that says what is lost.

**Steps:**
- [ ] Write tests: constraints for both network settings; 6-hour period; retry only for `OFFLINE` and `FAILED`; no schedule without configuration; validation messages; status changes; conflict offers both choices; disconnect clears address, token, mirror ID and schedule; the token never appears in the UI state.
- [ ] Watch them fail, implement, run unit tests, lint and assemble, commit `feat: add Web Sync screen and schedule (#18)`.

## Task 8: LAN API and panel (#18)

**Files:**
- Create: `server/SyncRoutes.kt`
- Modify: `server/InventoryServerModule.kt`, `server/LanServerService.kt`, `InventoryApplication.kt`, `lan-ui/{index.html,app.js,api.js,styles.css}`
- Test: `server/SyncRoutesTest.kt`, `server/LanWebUiAssetTest.kt`

**Interfaces, produced:** `GET /api/v1/sync/status` returns `{ configured, host, running, last }`. `POST /api/v1/sync/now` returns 202, 409 if one runs, or 422 if not configured.

**Steps:**
- [ ] Write tests: 401 without a session on both routes; each status code; token absent from every response; the view exists in the page.
- [ ] Watch them fail, implement, rerun, commit `feat: show mirror sync in the LAN web UI (#18)`.

## Task 9: Verification

- [ ] Run `node --test web-mirror/test/`, all unit tests, `lintDebug` and `assembleDebug`.
- [ ] Emulator against the mirror: Test Connection, sync with a photo, edit and delete, restore of a local backup, conflict, recovery after clearing app data, Sync Now from the LAN page, mirror stopped during a sync.
- [ ] Build and run the container: starts as non-root, data survives a restart, sync works.
- [ ] One independent whole-branch review. Fix Critical and Important findings test-first in one pass, then rerun all checks.
- [ ] Update `docs/HANDOFF.md`. Ask before pushing, opening or merging the pull request.
