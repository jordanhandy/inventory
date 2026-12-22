# Phase 1 Design: Core Android App, Rich Media, LAN Server & Homebox Import

**Date:** 2026-12-22  
**Repository:** https://github.com/jordanhandy/inventory  
**Milestone:** Phase 1 — Core Android App  
**Status:** Draft for review

---

## 1. Overview & Goals

Build a local-first, self-hosted personal inventory system inspired by Homebox where the **Android app is the primary server and source of truth**, with zero reliance on external infrastructure.

This specification covers **Phase 1** of a four-phase roadmap:
1. **Phase 1 (this spec):** Core Android App + Rich Media + Full-Parity Embedded LAN Server + Homebox Import
2. **Phase 2:** Automatic Backups
3. **Phase 3:** Privacy-First AI Query Engine (on-device Gemini Nano / Qwen + redacted/scoped OpenRouter)
4. **Phase 4:** Optional Web App Sync (fallback mirror only; Android never depends on it)

### Phase 1 Success Criteria
- Users can manage items, nested locations, labels, custom fields, and rich media (photos, videos, PDFs/documents) completely offline on Android 12+ (`minSdk 31`).
- Users can import existing Homebox CSV exports and full Homebox SQLite/attachment backups idempotently with a dry-run preview and per-row error report.
- Users can toggle on an embedded LAN HTTP server authenticated via 6-digit pairing PIN → revocable bearer token, and perform **all** inventory management actions (items, locations, labels, rich media upload/playback, Homebox import, storage/session management) from a desktop/web browser on the local network.
- Data model and API include UUIDs, timestamps, soft-delete tombstones, `syncVersion`, and `updatedSince` filtering so Phases 2–4 attach without schema rewrites.

---

## 2. Architecture & Package Boundaries

Single-module native Android app (Kotlin + Jetpack Compose + Material 3, `minSdk 31`, `targetSdk 35`) using **Approach A**: strict unidirectional package boundaries and manual `AppContainer` DI so any package can be extracted into a Gradle module later without refactoring callers.

```
com.inventory.app
├── model/      # Pure Kotlin domain models & repository interfaces (zero Android imports)
├── data/       # Room SQLite DB, DAOs, FTS4, repository implementations
├── media/      # SHA-256 content-addressed blob store, thumbnailers, atomic file ops
├── importer/   # Homebox CSV parser, Homebox SQLite/ZIP reader, import coordinator
├── server/     # Ktor CIO embedded server, PIN/token auth, /api/v1/* routes, LanServerService
└── ui/         # Jetpack Compose screens, ViewModels, Material 3 theme, navigation
assets/
└── lan-ui/     # Static HTML/CSS/ES-module desktop-friendly LAN web app (full feature parity)
```

**Dependency rules:**
- `model` depends on Kotlin stdlib + `kotlinx.coroutines` only.
- `data`, `media`, `importer`, and `server` depend on `model` (and `importer`/`server` depend on `model` repository interfaces + `media` store interface, never on Room DAOs or UI directly).
- `ui` depends on `model` and receives dependencies from `AppContainer`.

---

## 3. Data Model & Storage

### 3.1 Room SQLite Schema
Every syncable entity carries `id` (UUID v4 string), `createdAt` (epoch ms), `updatedAt` (epoch ms), `deletedAt` (nullable epoch ms soft-delete tombstone), and `syncVersion` (monotonic local revision counter incremented on every write).

- **`locations`**
  - `id`, `parentId` (nullable self-FK, `ON DELETE RESTRICT` when active children/items exist unless reassigned), `name`, `description`, `homeboxId` (nullable unique index when non-null), timestamps/tombstone, `syncVersion`.
- **`labels`**
  - `id`, `name`, `colorHex`, `description`, `homeboxId` (nullable), timestamps/tombstone, `syncVersion`.
- **`items`**
  - `id`, `locationId` (nullable FK to `locations`), `assetId` (nullable human-readable tag/QR string), `name`, `description`, `quantity` (Int, default 1), `manufacturer`, `modelNumber`, `serialNumber`, `purchasePriceCents` (nullable Long), `currency` (String, default `"USD"`), `purchaseFrom`, `purchaseDate` (nullable ISO-8601 date string), `warrantyExpiresAt` (nullable ISO-8601 date string), `notes`, `customFieldsJson` (JSON object of key → string), `archived` (Boolean), `homeboxId` (nullable), timestamps/tombstone, `syncVersion`.
- **`item_labels`**
  - Composite PK `(itemId, labelId)` with FKs and indexes on both columns.
- **`attachments`**
  - `id`, `itemId` (FK to `items`), `sha256`, `originalFilename`, `mimeType`, `sizeBytes`, `kind` (`PHOTO` | `VIDEO` | `DOCUMENT`), `isPrimary` (Boolean), `width` (nullable Int), `height` (nullable Int), `durationMs` (nullable Long), `title`, timestamps/tombstone, `syncVersion`.
- **`items_fts`**
  - Room `@Fts4(contentEntity = ItemEntity::class)` virtual table indexing `name`, `description`, `notes`, `manufacturer`, `modelNumber`, `serialNumber`, `assetId`, `purchaseFrom`, and `customFieldsJson` for fast offline search with automatic Room-managed sync triggers.
- **`server_tokens`**
  - `id`, `label` (client device name), `tokenHash` (SHA-256 hex of raw token; raw token is never persisted), `createdAt`, `lastUsedAt`, `revokedAt` (nullable).
- **`sync_meta`**
  - Single-row key/value table storing `current_sync_version` (atomic counter) and server settings (port, last bound interface).

### 3.2 Rich Media Store (`media/`)
- **On-disk layout (app-private `filesDir`):**
  - Blobs: `filesDir/media/<sha256[0..1]>/<sha256>`
  - Thumbnails: `filesDir/thumbs/<sha256>.jpg`
  - Staging temp: `filesDir/tmp/`
- **Ingest pipeline:**
  1. Verify available storage (`StatFs`) exceeds incoming file size + 50 MB safety margin; fail cleanly with `InsufficientStorageException` otherwise.
  2. Stream bytes to `filesDir/tmp/<uuid>` while computing SHA-256.
  3. Atomically move temp file to `filesDir/media/<prefix>/<sha256>` (if destination already exists, delete temp file — automatic content deduplication).
  4. Generate JPEG thumbnail (max 512px) asynchronously:
     - `PHOTO`: `ImageDecoder` downscaled JPEG
     - `VIDEO`: `MediaMetadataRetriever` frame + duration/dimensions metadata
     - `DOCUMENT` (PDF): `PdfRenderer` page 1 rendered onto white background
  5. Original file is preserved at full resolution with metadata intact.
- **Deletion & GC:** Soft-deleting an attachment sets `deletedAt`. A background GC pass removes unreferenced blobs from `media/` and `thumbs/` only after attachment tombstones are purged (never deleting a blob still referenced by another active attachment).
- **Capture & upload sources:**
  - CameraX in-app photo and video capture
  - Android Photo Picker and SAF `OpenDocument` (images, videos, PDFs/documents)
  - LAN web UI drag-and-drop / multi-file multipart upload

---

## 4. Embedded LAN Server & Full-Parity Web UI (`server/` + `assets/lan-ui/`)

### 4.1 Server Lifecycle & Networking
- **Runtime:** Ktor CIO embedded HTTP server inside `LanServerService` (`ForegroundService` with `foregroundServiceType="specialUse"` on Android 14+).
- **Default state:** OFF. User explicitly toggles ON in the Android app's **Server** tab.
- **Foreground notification:** Persistent notification displaying the active LAN URL (`http://<wifi-ip>:8745`) and a one-tap **Stop Server** action.
- **Network checks:** Detects active Wi-Fi/Ethernet IPv4 address; displays a clear warning if the device is only on cellular or offline. Default port `8745` (configurable if busy, with automatic fallback notice).
- **Clean shutdown:** Stops Ktor gracefully, releases socket, removes notification.

### 4.2 Authentication & Security
- **Pairing PIN:** When server is running, Android UI generates a 6-digit numeric PIN with a 5-minute TTL (plus a "Regenerate PIN" button and QR code encoding the LAN URL).
- **Token exchange:** `POST /api/v1/auth/pair` accepts `{ "pin": "123456", "clientLabel": "MacBook Chrome" }`.
  - Rate-limited: 5 failed attempts trigger a 5-minute lockout per client IP (and global brute-force cap of 10 failures / 5 min).
  - On success: generates a cryptographically random 256-bit bearer token, persists only `SHA-256(token)` in `server_tokens`, returns `{ "token": "...", "sessionId": "..." }`, and sets an `HttpOnly; SameSite=Strict; Path=/` cookie so browser `<img>`, `<video>`, and PDF `<iframe>` requests authenticate automatically without putting tokens in URLs.
- **Authorization:** Every `/api/v1/*` endpoint except `GET /api/v1/health` and `POST /api/v1/auth/pair` requires a valid non-revoked bearer token (header or cookie).
- **Revocation:** Both the Android Server screen and the LAN Web UI allow viewing paired sessions and revoking individual sessions or all sessions.

### 4.3 REST API Contract (`/api/v1/*`)
All list endpoints support pagination (`limit`, `offset`) and `updatedSince=<syncVersion>` (for Phase 4 sync readiness).

- **Health & Auth:**
  - `GET /api/v1/health` → `{ "status": "ok", "version": "1", "serverTime": ... }`
  - `POST /api/v1/auth/pair`
  - `GET /api/v1/auth/sessions`
  - `DELETE /api/v1/auth/sessions/{id}`
  - `POST /api/v1/auth/logout`
- **Items:**
  - `GET /api/v1/items?q=&locationId=&labelId=&archived=&updatedSince=&limit=&offset=`
  - `POST /api/v1/items`
  - `GET /api/v1/items/{id}` (includes labels and attachments metadata)
  - `PATCH /api/v1/items/{id}`
  - `DELETE /api/v1/items/{id}` (soft delete)
  - `POST /api/v1/items/bulk` (bulk move location, add/remove label, archive, or delete — tailored for large-inventory desktop workflows)
- **Locations:**
  - `GET /api/v1/locations` (returns flat list with `parentId` + item counts)
  - `POST /api/v1/locations`
  - `PATCH /api/v1/locations/{id}`
  - `DELETE /api/v1/locations/{id}`
- **Labels:**
  - `GET /api/v1/labels`
  - `POST /api/v1/labels`
  - `PATCH /api/v1/labels/{id}`
  - `DELETE /api/v1/labels/{id}`
- **Rich Media Attachments:**
  - `POST /api/v1/items/{id}/attachments` (streaming multipart upload; returns created attachment metadata)
  - `PATCH /api/v1/attachments/{id}` (update title, `isPrimary`)
  - `DELETE /api/v1/attachments/{id}`
  - `GET /api/v1/attachments/{id}/content` (supports HTTP `Range` / `206 Partial Content` for video scrubbing, `Accept-Ranges: bytes`, `ETag: "<sha256>"`)
  - `GET /api/v1/attachments/{id}/thumb`
- **Homebox Import (Desktop/Web Parity):**
  - `POST /api/v1/import/homebox/preview` (multipart upload of Homebox CSV or ZIP backup → stages temp file, returns `importToken`, counts, detected format, and row warnings)
  - `POST /api/v1/import/homebox/commit` (`{ "importToken": "...", "conflictMode": "SKIP" | "UPDATE" }` → runs transactional import, returns summary + per-row error report)
- **Storage & Summary:**
  - `GET /api/v1/stats` (item/location/label/attachment counts, media disk usage, free device storage)

### 4.4 Full-Parity Bundled LAN Web UI (`assets/lan-ui/`)
Served directly from Android assets at `GET /` with zero external CDN dependencies (works offline on an air-gapped Wi-Fi router). Built with clean, modular vanilla HTML/CSS/ES modules.

**Full feature parity with the Android app:**
- **Pairing Gate:** Enter 6-digit PIN + device label to sign in.
- **Items Workspace:** Instant full-text search (FTS4), location tree sidebar filter, label filter chips, table + card grid toggle, bulk select (move location, assign labels, archive, delete), full item create/edit modal/drawer including all Homebox fields and custom key/value fields.
- **Rich Media Panel:** Drag-and-drop multi-file upload (photos, videos, PDFs), inline photo lightbox, HTML5 video player (using Range streaming), inline PDF viewer/download, set primary photo, edit title, delete attachment.
- **Locations Manager:** Expandable/collapsible tree view with item counts, create/rename/reparent/delete locations.
- **Labels Manager:** Create/edit/delete labels with color picker.
- **Homebox Import Wizard:** Drag-and-drop CSV or ZIP backup → dry-run preview table → Skip/Update conflict selector → commit + downloadable/viewable error report.
- **Storage & Sessions:** View local storage usage and manage/revoke active paired sessions.

---

## 5. Homebox Importer (`importer/`)

Supports both Android SAF pickers and LAN Web UI uploads through the same shared `HomeboxImportCoordinator`.

### 5.1 Supported Formats
1. **Homebox CSV Export:**
   - Streaming RFC-4180 parser handling quoted multiline fields, UTF-8 BOM, and arbitrary column order.
   - Maps standard Homebox CSV headers (case-insensitive, supporting `hb.` prefixes and plain names): `name`, `description`, `location`, `labels`, `asset_id`, `quantity`, `purchase_price`, `purchase_from`, `purchase_time`, `manufacturer`, `model_number`, `serial_number`, `notes`, `warranty_expires`, `archived`.
   - Hierarchical location paths (e.g., `Home/Garage/Shelf B` or `Home > Garage`) automatically create missing ancestor locations.
   - Comma/semicolon-separated labels auto-create missing labels with deterministic default colors.
   - Any unrecognized non-empty columns are preserved in `customFieldsJson`.
2. **Homebox Full Backup (ZIP archive or SAF directory containing `homebox.db` + attachments):**
   - Copies `homebox.db` to temp scratch and opens read-only via Android `SQLiteDatabase.OPEN_READONLY`.
   - Reads Homebox schema tables (`locations`, `labels`, `items`, `items_labels`, `attachments`, `item_fields`) defensively (inspecting `PRAGMA table_info` so minor Homebox version column differences don't crash the import).
   - Resolves attachment file paths inside the ZIP or folder (`data/groups/...` or relative paths), ingests blobs into `MediaStore` (SHA-256 deduplicated + thumbnails queued).

### 5.2 Dry-Run, Idempotency & Error Handling
- **Two-phase execution:**
  1. `preview()`: Parses source without mutating the database. Returns counts (`locationsToCreate`, `labelsToCreate`, `itemsToCreate`, `itemsExisting`, `attachmentsToImport`), detected format, and a list of row-level warnings (e.g., missing item name, invalid price/date).
  2. `commit(conflictMode)`:
     - Matches existing records by `homeboxId` (SQLite backup) or normalized `(name + locationPath + assetId)` (CSV).
     - `SKIP` (default): keeps existing record untouched.
     - `UPDATE`: merges imported fields into existing record and bumps `syncVersion`.
     - Stages media blobs first, then applies all DB inserts/updates in a single Room transaction. On failure, cleans up staged temp files and surfaces a clear error.
     - Malformed individual rows are skipped and reported in the final `ImportReport` rather than aborting a 1,000-item import.

---

## 6. Android UI (`ui/`)

Jetpack Compose + Material 3 (Dynamic Color on Android 12+), edge-to-edge layout, accessible content descriptions and 48dp minimum touch targets.

- **Bottom Navigation (4 tabs):**
  1. **Items:** Search bar (FTS4), location/label filter chips, item cards with primary thumbnail and location badge, multi-select bulk actions, FAB to create item.
  2. **Locations:** Nested location tree with item counts, drill-down to items in a location, add/edit/reparent/delete location.
  3. **Server:** Large ON/OFF switch for `LanServerService`, active LAN URL + QR code, 6-digit pairing PIN with live TTL countdown + Regenerate button, paired devices list with Revoke / Revoke All.
  4. **Tools:** Labels manager, Homebox Import wizard (pick CSV, ZIP, or folder → dry-run preview → Skip/Update → progress + error report), storage usage breakdown.
- **Item Detail & Editor:** View/edit all metadata + custom fields, media carousel/grid (photo zoom viewer, Media3/ExoPlayer video player, native PDF viewer, set primary photo, delete), add media via CameraX (photo/video) or Photo/Document picker.
- **States:** Explicit loading, empty, and error states on every screen. No placeholder buttons for future phases.

---

## 7. Testing Strategy (TDD)

All features follow test-driven development (failing test → minimal implementation → refactor):

1. **JVM Unit Tests (`app/src/test`):**
   - `HomeboxCsvParserTest`: standard export, quoted multiline notes, UTF-8 BOM, hierarchical locations, multiple labels, unmapped custom fields, malformed rows, empty/invalid numbers.
   - `HomeboxSqliteImporterTest` (Robolectric or `sqlite-jdbc` test adapter): fixture SQLite DB with nested locations, labels, items, attachments, idempotent re-import (`SKIP` vs `UPDATE`), missing attachment warning.
   - `MediaStoreTest`: SHA-256 deduplication, atomic write cleanup on stream failure, ref-counted GC safety, low-storage rejection.
   - `LanServerApiTest` (Ktor `testApplication`): health check, PIN pairing, PIN expiry, 5-attempt rate-limit lockout, bearer header + cookie auth, session revocation, items/locations/labels CRUD, bulk actions, multipart upload, HTTP `Range` (`206 Partial Content`) + `ETag`, web Homebox import preview + commit.
   - ViewModel state tests using fake repositories.
2. **Android Instrumented Tests (`app/src/androidTest`):**
   - `InventoryDatabaseTest`: Room schema, FTS4 search queries, soft-delete tombstones, `syncVersion` increments, location hierarchy constraints.
   - `ThumbnailGeneratorTest`: image, video, and PDF thumbnail creation on device/emulator.
   - Compose UI smoke tests for core item creation, search, and server toggle flows.

---

## 8. GitHub Tracking Plan

Repository: `https://github.com/jordanhandy/inventory`

- **Milestones:**
  1. `Phase 1: Core Android App`
  2. `Phase 2: Automatic Backups`
  3. `Phase 3: Privacy-First AI`
  4. `Phase 4: Web App Sync`
- **Phase 1 Issues** will be created when we generate the implementation plan, one issue per vertical slice, referenced in commits and PRs.
- Local `docs/HANDOFF.md` is gitignored and updated at the end of each task.
