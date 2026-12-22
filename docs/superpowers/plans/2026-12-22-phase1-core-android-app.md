# Phase 1: Core Android App, Rich Media, LAN Server & Homebox Import — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a local-first Android inventory app (source of truth) with rich media storage, Homebox CSV/SQLite import, and an on-demand embedded Ktor LAN server with a full-parity desktop web UI.

**Architecture:** Single-module Kotlin + Jetpack Compose Android app (`minSdk 31`, `targetSdk 35`) with strict one-way package boundaries (`model` ← `data`, `media`, `importer`, `server` ← `ui`) and manual `AppContainer` DI so any package can be extracted into a Gradle module later. Data lives in Room SQLite (`@Fts4`, UUIDs, soft-delete tombstones, monotonic `syncVersion`) and an app-private SHA-256 content-addressed media store. Ktor CIO runs inside an on-demand `ForegroundService` (`specialUse`) serving `/api/v1/*` and bundled static `assets/lan-ui/`.

**Tech Stack:** Kotlin 2.1, AGP 8.7, Gradle 8.11.1 (JDK 21), Jetpack Compose + Material 3, Room 2.6 (`@Fts4`, KSP), Ktor 3.0 CIO (`ktor-server-cio`, `content-negotiation`, `kotlinx-serialization`), CameraX, Media3 ExoPlayer, ZXing Core (QR generation), JUnit 4 + Coroutines Test + Robolectric + Ktor `testApplication`.

## Global Constraints

- Minimum SDK: `minSdk = 31` (Android 12+), `compileSdk = 35`, `targetSdk = 35`.
- Build environment: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`, `ANDROID_HOME=$HOME/Library/Android/sdk`.
- One-way package boundaries: `com.inventory.app.model` MUST have zero `android.*` imports; `data`, `media`, `importer`, and `server` depend on `model` interfaces only; `ui` depends on `model` and receives implementations via `AppContainer`.
- Every syncable table (`locations`, `labels`, `items`, `attachments`) MUST carry `id` (UUID v4), `createdAt`, `updatedAt`, `deletedAt`, and `syncVersion`.
- LAN server MUST be OFF by default, authenticated by 6-digit pairing PIN (5-minute TTL, 5-attempt IP lockout + 10-attempt global lockout) → 256-bit bearer token (stored as SHA-256 hash only) + `HttpOnly; SameSite=Strict` cookie.
- LAN Web UI (`assets/lan-ui/`) MUST have full feature parity with the Android app and zero external CDN dependencies.
- Never commit `docs/HANDOFF.md` or `local.properties`.
- Strict TDD on every task: failing test first → verify failure → minimal implementation → verify pass → commit referencing the GitHub issue.

---

## File Structure Overview

```
settings.gradle.kts
build.gradle.kts
gradle/libs.versions.toml
gradle.properties
app/build.gradle.kts
app/src/main/AndroidManifest.xml
app/src/main/java/com/inventory/app/
├── InventoryApplication.kt
├── AppContainer.kt
├── MainActivity.kt
├── model/
│   ├── Models.kt                # Location, Label, Item, ItemDetail, Attachment, ServerSession, StorageStats, BulkItemAction
│   ├── ImportModels.kt          # ImportFormat, ConflictMode, ImportPreview, ImportRowWarning, ImportReport
│   ├── Repositories.kt          # InventoryRepository, MediaBlobStore, ThumbnailGenerator
├── data/
│   ├── Entities.kt              # Room entities + @Fts4 ItemFtsEntity
│   ├── Daos.kt                  # LocationDao, LabelDao, ItemDao, AttachmentDao, ServerTokenDao, SyncMetaDao
│   ├── InventoryDatabase.kt     # RoomDatabase definition
│   └── RoomInventoryRepository.kt
├── media/
│   ├── LocalMediaBlobStore.kt   # SHA-256 content-addressed storage, atomic writes, free-space guard, GC
│   └── AndroidThumbnailGenerator.kt
├── importer/
│   ├── HomeboxCsvParser.kt      # Streaming RFC-4180 CSV parser
│   ├── HomeboxSqliteReader.kt   # Defensive PRAGMA table_info reader + SqliteQueryAdapter
│   └── HomeboxImportCoordinator.kt
├── server/
│   ├── PairingManager.kt        # 6-digit PIN, TTL, rate-limit lockout, SHA-256 token hashing
│   ├── ApiDtos.kt               # @Serializable request/response DTOs
│   ├── InventoryServerModule.kt # Ktor CIO module + all /api/v1/* routes + Range streaming + assets/lan-ui/
│   └── LanServerService.kt      # Android ForegroundService (specialUse) + LAN IP discovery
└── ui/
    ├── theme/Theme.kt
    ├── navigation/AppNavHost.kt
    ├── items/ItemsViewModel.kt, ItemsScreen.kt, ItemDetailScreen.kt, ItemEditorScreen.kt
    ├── locations/LocationsViewModel.kt, LocationsScreen.kt
    ├── server/ServerViewModel.kt, ServerScreen.kt
    └── tools/ToolsViewModel.kt, ToolsScreen.kt, LabelsScreen.kt, ImportWizardScreen.kt
app/src/main/assets/lan-ui/
├── index.html
├── styles.css
├── api.js
└── app.js
```

---

### Task 1: Android Project Scaffold, Domain Models & Repository Interfaces (Issue #1)

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `app/build.gradle.kts`
- Create: `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`
- Create: `app/src/main/java/com/inventory/app/model/Models.kt`
- Create: `app/src/main/java/com/inventory/app/model/ImportModels.kt`
- Create: `app/src/main/java/com/inventory/app/model/Repositories.kt`
- Test: `app/src/test/java/com/inventory/app/model/ModelsTest.kt`

**Interfaces:**
- Produces: `Location`, `Label`, `Item`, `ItemDetail`, `Attachment`, `AttachmentKind`, `ServerSession`, `StorageStats`, `BulkItemAction`, `ItemQuery`, `ImportFormat`, `ConflictMode`, `ImportPreview`, `ImportRowWarning`, `ImportReport`, `InventoryRepository`, `MediaBlobStore`, `StoredBlob`, `InsufficientStorageException`, `ThumbnailGenerator`.

- [ ] **Step 1: Initialize Gradle wrapper and project build files**

Create `local.properties` (gitignored):
```properties
sdk.dir=/Users/jordanhandy/Library/Android/sdk
```

Create `gradle.properties`:
```properties
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
android.nonTransitiveRClass=true
```

Create `settings.gradle.kts`:
```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "inventory"
include(":app")
```

Create `gradle/libs.versions.toml`:
```toml
[versions]
agp = "8.7.3"
kotlin = "2.1.0"
ksp = "2.1.0-1.0.29"
coreKtx = "1.15.0"
lifecycle = "2.8.7"
activityCompose = "1.9.3"
composeBom = "2024.12.01"
navigationCompose = "2.8.5"
room = "2.6.1"
ktor = "3.0.3"
coroutines = "1.9.0"
serializationJson = "1.7.3"
camerax = "1.4.1"
media3 = "1.5.1"
coil = "2.7.0"
zxing = "3.5.3"
junit = "4.13.2"
robolectric = "4.14.1"
androidxTestCore = "1.6.1"
sqliteJdbc = "3.47.1.0"

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
androidx-lifecycle-runtime-ktx = { group = "androidx.lifecycle", name = "lifecycle-runtime-ktx", version.ref = "lifecycle" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycle" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-material-icons-extended = { group = "androidx.compose.material", name = "material-icons-extended" }
androidx-navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigationCompose" }
room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
room-ktx = { group = "androidx.room", name = "room-ktx", version.ref = "room" }
room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
room-testing = { group = "androidx.room", name = "room-testing", version.ref = "room" }
ktor-server-core = { group = "io.ktor", name = "ktor-server-core", version.ref = "ktor" }
ktor-server-cio = { group = "io.ktor", name = "ktor-server-cio", version.ref = "ktor" }
ktor-server-content-negotiation = { group = "io.ktor", name = "ktor-server-content-negotiation", version.ref = "ktor" }
ktor-server-status-pages = { group = "io.ktor", name = "ktor-server-status-pages", version.ref = "ktor" }
ktor-server-partial-content = { group = "io.ktor", name = "ktor-server-partial-content", version.ref = "ktor" }
ktor-server-auto-head-response = { group = "io.ktor", name = "ktor-server-auto-head-response", version.ref = "ktor" }
ktor-serialization-kotlinx-json = { group = "io.ktor", name = "ktor-serialization-kotlinx-json", version.ref = "ktor" }
ktor-server-test-host = { group = "io.ktor", name = "ktor-server-test-host", version.ref = "ktor" }
kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
kotlinx-serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "serializationJson" }
camerax-core = { group = "androidx.camera", name = "camera-core", version.ref = "camerax" }
camerax-camera2 = { group = "androidx.camera", name = "camera-camera2", version.ref = "camerax" }
camerax-lifecycle = { group = "androidx.camera", name = "camera-lifecycle", version.ref = "camerax" }
camerax-video = { group = "androidx.camera", name = "camera-video", version.ref = "camerax" }
camerax-view = { group = "androidx.camera", name = "camera-view", version.ref = "camerax" }
media3-exoplayer = { group = "androidx.media3", name = "media3-exoplayer", version.ref = "media3" }
media3-ui = { group = "androidx.media3", name = "media3-ui", version.ref = "media3" }
coil-compose = { group = "io.coil-kt", name = "coil-compose", version.ref = "coil" }
zxing-core = { group = "com.google.zxing", name = "core", version.ref = "zxing" }
junit = { group = "junit", name = "junit", version.ref = "junit" }
robolectric = { group = "org.robolectric", name = "robolectric", version.ref = "robolectric" }
androidx-test-core = { group = "androidx.test", name = "core-ktx", version.ref = "androidxTestCore" }
sqlite-jdbc = { group = "org.xerial", name = "sqlite-jdbc", version.ref = "sqliteJdbc" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
```

Create root `build.gradle.kts` and `app/build.gradle.kts` (`minSdk = 31`, `compileSdk = 35`, `targetSdk = 35`, `jvmTarget = "17"`, Robolectric `includeAndroidResources = true`), and generate the Gradle wrapper:
```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home gradle wrapper --gradle-version 8.11.1
```

- [ ] **Step 2: Write the failing unit test for domain models (`ModelsTest.kt`)**

```kotlin
package com.inventory.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelsTest {
    @Test
    fun `item requires non-blank name and non-negative quantity`() {
        assertThrows(IllegalArgumentException::class.java) {
            Item(id = "1", name = "   ", createdAt = 1L, updatedAt = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Item(id = "1", name = "Drill", quantity = -1, createdAt = 1L, updatedAt = 1L)
        }
    }

    @Test
    fun `attachment kind inferred from mime type`() {
        assertEquals(AttachmentKind.PHOTO, AttachmentKind.fromMimeType("image/jpeg"))
        assertEquals(AttachmentKind.VIDEO, AttachmentKind.fromMimeType("video/mp4"))
        assertEquals(AttachmentKind.DOCUMENT, AttachmentKind.fromMimeType("application/pdf"))
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.model.ModelsTest"`
Expected: FAIL with unresolved references `Item`, `AttachmentKind`.

- [ ] **Step 4: Implement `Models.kt`, `ImportModels.kt`, and `Repositories.kt`**

Define pure Kotlin data classes with zero `android.*` imports:
- `Models.kt`: `Location`, `Label`, `Item` (with `require(name.isNotBlank())` and `require(quantity >= 0)`), `AttachmentKind` (`PHOTO`, `VIDEO`, `DOCUMENT` + `fromMimeType()`), `Attachment`, `ItemDetail`, `ItemQuery`, `BulkItemAction`, `ServerSession`, `StorageStats`.
- `ImportModels.kt`: `ImportFormat` (`HOMEBOX_CSV`, `HOMEBOX_SQLITE_BACKUP`), `ConflictMode` (`SKIP`, `UPDATE`), `ImportRowWarning`, `ImportPreview`, `ImportReport`.
- `Repositories.kt`: `InventoryRepository` (all CRUD, FTS search, bulk actions, sync queries, session management, stats), `MediaBlobStore` (`put`, `fileFor`, `thumbFileFor`, `deleteUnreferenced`, `totalMediaBytes`, `availableStorageBytes`), `StoredBlob`, `InsufficientStorageException`, `ThumbnailGenerator`.

- [ ] **Step 5: Run tests to verify pass and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.model.ModelsTest"`
Expected: PASS.
Commit: `git commit -m "feat: scaffold Android project and domain model interfaces (#1)"`

---

### Task 2: Room SQLite Database, FTS4 Search & InventoryRepository (Issue #2)

**Files:**
- Create: `app/src/main/java/com/inventory/app/data/Entities.kt`
- Create: `app/src/main/java/com/inventory/app/data/Daos.kt`
- Create: `app/src/main/java/com/inventory/app/data/InventoryDatabase.kt`
- Create: `app/src/main/java/com/inventory/app/data/RoomInventoryRepository.kt`
- Test: `app/src/test/java/com/inventory/app/data/RoomInventoryRepositoryTest.kt`

**Interfaces:**
- Consumes: `com.inventory.app.model.*`
- Produces: `InventoryDatabase.build(context)`, `InventoryDatabase.inMemory(context)`, `RoomInventoryRepository(db: InventoryDatabase, clock: () -> Long = System::currentTimeMillis)`.

- [ ] **Step 1: Write failing Robolectric + Room repository tests**

Test cases in `RoomInventoryRepositoryTest.kt`:
1. `create update soft-delete item increments syncVersion and excludes tombstones from default list`
2. `fts4 search matches name description notes serialNumber and customFields`
3. `nested locations return parent hierarchy and prevent deleting location with active children`
4. `bulk actions move location add label archive and soft-delete selected items`
5. `updatedSince returns items modified or soft-deleted after syncVersion`
6. `server token hash lookup and revocation`

- [ ] **Step 2: Run test to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.data.RoomInventoryRepositoryTest"`
Expected: FAIL (classes not found).

- [ ] **Step 3: Implement Room entities, DAOs, database, and `RoomInventoryRepository`**

- `Entities.kt`: `@Entity` for `locations`, `labels`, `items`, `@Fts4(contentEntity = ItemEntity::class) ItemFtsEntity`, `item_labels`, `attachments`, `server_tokens`, `sync_meta`.
- `Daos.kt`: reactive `Flow` queries + suspend write/search/bulk queries. FTS query joins `items_fts MATCH :ftsQuery` with `items.deletedAt IS NULL`.
- `RoomInventoryRepository.kt`: wraps every mutation in `db.withTransaction` and increments `sync_meta.current_sync_version` atomically. Maps custom fields map ↔ JSON string via `kotlinx.serialization.json.Json`.

- [ ] **Step 4: Run tests and verify pass**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.data.RoomInventoryRepositoryTest"`
Expected: PASS (all 6 tests green).

- [ ] **Step 5: Commit**

Commit: `git commit -m "feat: add Room SQLite database with FTS4 search and repository (#2)"`

---

### Task 3: SHA-256 Content-Addressed Media Store & Thumbnail Generators (Issue #3)

**Files:**
- Create: `app/src/main/java/com/inventory/app/media/LocalMediaBlobStore.kt`
- Create: `app/src/main/java/com/inventory/app/media/AndroidThumbnailGenerator.kt`
- Test: `app/src/test/java/com/inventory/app/media/LocalMediaBlobStoreTest.kt`

**Interfaces:**
- Consumes: `MediaBlobStore`, `StoredBlob`, `InsufficientStorageException`, `ThumbnailGenerator`, `AttachmentKind`.
- Produces: `LocalMediaBlobStore(rootDir: File, freeSpaceProvider: (File) -> Long, minFreeBytes: Long = 50L * 1024 * 1024)`, `AndroidThumbnailGenerator`.

- [ ] **Step 1: Write failing tests in `LocalMediaBlobStoreTest.kt`**

Test cases:
1. `identical content deduplicates to single sha256 blob path`
2. `stream failure cleans up staging temp file and leaves no partial blob`
3. `low free space throws InsufficientStorageException before writing`
4. `deleteUnreferenced removes orphan blobs while preserving referenced blobs`

- [ ] **Step 2: Run test to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.media.LocalMediaBlobStoreTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `LocalMediaBlobStore` and `AndroidThumbnailGenerator`**

- `LocalMediaBlobStore`: writes stream to `rootDir/tmp/<uuid>` via `DigestInputStream(SHA-256)`, verifies free space first, atomically renames to `rootDir/media/<sha256.take(2)>/<sha256>` (or deletes temp if blob already exists), cleans up temp in `catch/finally`. `deleteUnreferenced(referencedHashes)` deletes only blobs/thumbs not in `referencedHashes`.
- `AndroidThumbnailGenerator`: `PHOTO` via `ImageDecoder` downscaled to 512px JPEG; `VIDEO` via `MediaMetadataRetriever.getFrameAtTime` + extracts width/height/duration; `DOCUMENT` (PDF) via `PdfRenderer` page 0 rendered onto white `Bitmap`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.media.LocalMediaBlobStoreTest"`
Expected: PASS.
Commit: `git commit -m "feat: add SHA-256 content-addressed media store and thumbnailer (#3)"`

---

### Task 4: Homebox CSV & SQLite/ZIP Backup Importer (Issue #4)

**Files:**
- Create: `app/src/main/java/com/inventory/app/importer/HomeboxCsvParser.kt`
- Create: `app/src/main/java/com/inventory/app/importer/HomeboxSqliteReader.kt`
- Create: `app/src/main/java/com/inventory/app/importer/HomeboxImportCoordinator.kt`
- Test: `app/src/test/java/com/inventory/app/importer/HomeboxCsvParserTest.kt`
- Test: `app/src/test/java/com/inventory/app/importer/HomeboxImportCoordinatorTest.kt`

**Interfaces:**
- Consumes: `InventoryRepository`, `MediaBlobStore`, `ThumbnailGenerator`, `ImportModels`.
- Produces: `HomeboxCsvParser`, `HomeboxSqliteReader`, `HomeboxImportCoordinator(repository, blobStore, thumbnailGenerator, tempDir)`.

- [ ] **Step 1: Write failing tests for CSV parsing and SQLite/ZIP backup import**

`HomeboxCsvParserTest.kt`:
1. `parses standard Homebox CSV with hb prefix headers, hierarchical location, multiple labels, and custom fields`
2. `handles UTF-8 BOM and quoted multiline descriptions and escaped quotes`
3. `reports row warning for missing item name without aborting valid rows`

`HomeboxImportCoordinatorTest.kt`:
1. `preview CSV reports counts without mutating repository`
2. `commit CSV creates nested locations, labels, items, and is idempotent on re-import with SKIP vs UPDATE`
3. `commit Homebox ZIP backup containing sqlite db and attachment file imports items, nested locations, labels, and deduplicated media blob`

- [ ] **Step 2: Run tests to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.importer.*"`
Expected: FAIL.

- [ ] **Step 3: Implement `HomeboxCsvParser`, `HomeboxSqliteReader`, and `HomeboxImportCoordinator`**

- `HomeboxCsvParser`: state-machine RFC-4180 streaming reader; strips UTF-8 BOM; normalizes headers (`hb.name` / `name`, `hb.location` / `location`, etc.); splits location path on `/` or `>`; preserves unrecognized columns in `customFields`.
- `HomeboxSqliteReader`: uses a small `SqliteQueryRunner` interface (implemented by Android `SQLiteDatabase.OPEN_READONLY` in prod and `sqlite-jdbc` in JVM tests) that inspects `PRAGMA table_info` before reading `locations`, `labels`, `items`, `items_labels`, `attachments`, and `item_fields`.
- `HomeboxImportCoordinator`: supports `previewCsv`, `previewZip`, `previewDirectory`, and `commit(stagedToken, conflictMode)`. Stages media blobs first, applies DB mutations atomically, and returns `ImportReport`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.importer.*"`
Expected: PASS.
Commit: `git commit -m "feat: add Homebox CSV and SQLite/ZIP backup importer (#4)"`

---

### Task 5: Embedded Ktor CIO LAN Server — Auth, API Routes & Foreground Service (Issue #5)

**Files:**
- Create: `app/src/main/java/com/inventory/app/server/PairingManager.kt`
- Create: `app/src/main/java/com/inventory/app/server/ApiDtos.kt`
- Create: `app/src/main/java/com/inventory/app/server/InventoryServerModule.kt`
- Create: `app/src/main/java/com/inventory/app/server/LanServerService.kt`
- Modify: `app/src/main/AndroidManifest.xml` (register `LanServerService` with `android:foregroundServiceType="specialUse"` + permissions `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`)
- Test: `app/src/test/java/com/inventory/app/server/LanServerApiTest.kt`

**Interfaces:**
- Consumes: `InventoryRepository`, `MediaBlobStore`, `HomeboxImportCoordinator`.
- Produces: `PairingManager`, `Application.inventoryServerModule(...)`, `LanServerService`, `LanServerState` (StateFlow for UI: running, url, pin, pinExpiresAt, error).

- [ ] **Step 1: Write failing Ktor `testApplication` tests in `LanServerApiTest.kt`**

Test cases:
1. `health endpoint is public and protected endpoints reject unauthenticated requests with 401`
2. `pairing with valid PIN returns bearer token and sets HttpOnly SameSite=Strict cookie`
3. `five failed PIN attempts lock out client IP with 429`
4. `revoking session immediately invalidates bearer token and cookie`
5. `items locations labels CRUD and bulk item actions work end to end`
6. `multipart attachment upload stores blob and content endpoint serves HTTP 206 Partial Content Range + ETag`
7. `web Homebox import preview and commit endpoints import CSV into inventory`

- [ ] **Step 2: Run tests to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.server.LanServerApiTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `PairingManager`, `ApiDtos`, `InventoryServerModule`, and `LanServerService`**

- `PairingManager`: cryptographically random 6-digit PIN (`SecureRandom`), 5-min TTL, per-IP (5 fails) & global (10 fails) 5-min lockout, 256-bit random token hashed with SHA-256 before persistence via `InventoryRepository`.
- `InventoryServerModule`: Ktor CIO plugin setup (`ContentNegotiation`, `StatusPages`, `PartialContent`, `AutoHeadResponse`), auth interceptor accepting `Authorization: Bearer` or `inv_session` cookie, all `/api/v1/*` routes from spec Section 4.3, and static asset serving from `assets/lan-ui/` via an injectable asset loader (so tests and Android both work seamlessly).
- `LanServerService`: `ForegroundService` (`specialUse`), starts/stops Ktor CIO on port 8745, discovers Wi-Fi IPv4 address via `NetworkInterface`, posts notification with Stop pending intent, exposes `StateFlow<LanServerState>`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.server.LanServerApiTest"`
Expected: PASS.
Commit: `git commit -m "feat: add embedded Ktor LAN server, PIN auth, and ForegroundService (#5)"`

---

### Task 6: Full-Parity Bundled LAN Web UI (`assets/lan-ui/`) (Issue #6)

**Files:**
- Create: `app/src/main/assets/lan-ui/index.html`
- Create: `app/src/main/assets/lan-ui/styles.css`
- Create: `app/src/main/assets/lan-ui/api.js`
- Create: `app/src/main/assets/lan-ui/app.js`
- Test: `app/src/test/java/com/inventory/app/server/LanWebUiAssetTest.kt`

**Interfaces:**
- Consumes: `/api/v1/*` endpoints from Task 5.
- Produces: Complete offline-capable desktop web UI served at `GET /`.

- [ ] **Step 1: Write failing test in `LanWebUiAssetTest.kt`**

Verify via Ktor `testApplication` with real `app/src/main/assets/lan-ui/` directory:
1. `GET /` returns `200 OK` HTML with zero external `http://`/`https://` CDN links and includes pairing, items, locations, labels, import, and sessions views.
2. `GET /styles.css`, `GET /api.js`, `GET /app.js` return `200 OK` with correct `Content-Type` headers.

- [ ] **Step 2: Run test to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.server.LanWebUiAssetTest"`
Expected: FAIL (404 on `/`).

- [ ] **Step 3: Implement `index.html`, `styles.css`, `api.js`, and `app.js`**

Full feature parity with zero external CDN dependencies:
- **Pairing screen:** 6-digit PIN + device label → cookie session.
- **Items workspace:** FTS4 search bar, collapsible location tree sidebar, label chips, Table/Grid toggle, multi-select bulk bar (Move Location, Add/Remove Label, Archive, Delete), full item create/edit drawer (all Homebox fields + dynamic custom key/value editor).
- **Rich media panel:** Drag-and-drop & file picker multi-upload, photo lightbox, `<video controls>` (Range streaming), PDF `<iframe>`/download, Set Primary Photo, edit title, delete.
- **Locations view:** Nested tree with item counts, create/rename/reparent/delete.
- **Labels view:** Color-coded badges, create/edit/delete.
- **Homebox Import view:** Drag-and-drop CSV or ZIP → preview counts & warnings → Skip/Update toggle → commit + error report table.
- **Storage & Sessions view:** Disk usage stats + active paired devices list with Revoke button.

- [ ] **Step 4: Run tests + `node --check` on JS files and commit**

Run: `node --check app/src/main/assets/lan-ui/api.js && node --check app/src/main/assets/lan-ui/app.js && JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.server.LanWebUiAssetTest"`
Expected: PASS.
Commit: `git commit -m "feat: add full-parity offline LAN web UI (#6)"`

---

### Task 7: Android Jetpack Compose UI — Items, Locations, Rich Media & Navigation (Issue #7)

**Files:**
- Create: `app/src/main/java/com/inventory/app/InventoryApplication.kt`
- Create: `app/src/main/java/com/inventory/app/AppContainer.kt`
- Create: `app/src/main/java/com/inventory/app/MainActivity.kt`
- Create: `app/src/main/java/com/inventory/app/ui/theme/Theme.kt`
- Create: `app/src/main/java/com/inventory/app/ui/navigation/AppNavHost.kt`
- Create: `app/src/main/java/com/inventory/app/ui/items/ItemsViewModel.kt`
- Create: `app/src/main/java/com/inventory/app/ui/items/ItemsScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/items/ItemDetailScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/items/ItemEditorScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/items/MediaCaptureActivity.kt` (CameraX photo/video capture)
- Create: `app/src/main/java/com/inventory/app/ui/locations/LocationsViewModel.kt`
- Create: `app/src/main/java/com/inventory/app/ui/locations/LocationsScreen.kt`
- Test: `app/src/test/java/com/inventory/app/ui/items/ItemsViewModelTest.kt`
- Test: `app/src/test/java/com/inventory/app/ui/locations/LocationsViewModelTest.kt`

**Interfaces:**
- Consumes: `InventoryRepository`, `MediaBlobStore`, `ThumbnailGenerator`, `AppContainer`.
- Produces: Main app entry point, 4-tab bottom navigation (`Items`, `Locations`, `Server`, `Tools`), complete Items/Media/Locations Compose screens.

- [ ] **Step 1: Write failing ViewModel unit tests (`ItemsViewModelTest.kt`, `LocationsViewModelTest.kt`)**

Test search query filtering, location/label chip filtering, multi-select bulk move/delete, item save validation, and nested location create/reparent/delete error surfacing.

- [ ] **Step 2: Run tests to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.ui.*"`
Expected: FAIL.

- [ ] **Step 3: Implement `AppContainer`, `MainActivity`, Material 3 theme, navigation, and Items/Media/Locations screens**

- Material 3 Dynamic Color (`dynamicLightColorScheme` / `dynamicDarkColorScheme` on Android 12+).
- `ItemsScreen`: search bar, horizontal location/label filter chips, item cards with Coil thumbnail + location badge, multi-select mode with bulk action bar, empty/loading/error states, FAB.
- `ItemDetailScreen`: metadata, custom fields, rich media gallery (zoomable photo dialog, Media3 `ExoPlayer` video sheet, native `PdfRenderer` page viewer, Set Primary Photo, delete), add media via CameraX or Photo Picker / SAF `OpenDocument`.
- `ItemEditorScreen`: full Homebox field set + dynamic custom fields key/value editor.
- `LocationsScreen`: nested location tree with item counts and CRUD dialogs.

- [ ] **Step 4: Run unit tests + assembleDebug and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: PASS & APK built.
Commit: `git commit -m "feat: add Compose Items, Rich Media, and Locations UI (#7)"`

---

### Task 8: Android Jetpack Compose UI — Server Control, Labels, Homebox Import Wizard & Storage (Issue #8)

**Files:**
- Create: `app/src/main/java/com/inventory/app/ui/server/ServerViewModel.kt`
- Create: `app/src/main/java/com/inventory/app/ui/server/ServerScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/server/QrCodeBitmap.kt`
- Create: `app/src/main/java/com/inventory/app/ui/tools/ToolsViewModel.kt`
- Create: `app/src/main/java/com/inventory/app/ui/tools/ToolsScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/tools/LabelsScreen.kt`
- Create: `app/src/main/java/com/inventory/app/ui/tools/ImportWizardScreen.kt`
- Modify: `app/src/main/java/com/inventory/app/ui/navigation/AppNavHost.kt` (wire `ServerScreen` and `ToolsScreen` destinations)
- Test: `app/src/test/java/com/inventory/app/ui/server/ServerViewModelTest.kt`
- Test: `app/src/test/java/com/inventory/app/ui/tools/ToolsViewModelTest.kt`

**Interfaces:**
- Consumes: `LanServerService`, `PairingManager`, `InventoryRepository`, `HomeboxImportCoordinator`, `MediaBlobStore`.
- Produces: Complete Phase 1 Android app with all 4 bottom-nav tabs wired end-to-end.

- [ ] **Step 1: Write failing ViewModel tests (`ServerViewModelTest.kt`, `ToolsViewModelTest.kt`)**

Test server toggle state, PIN regeneration, session revocation, label CRUD, import wizard state transitions (`Idle` → `PreviewReady` → `Importing` → `Completed(report)`), and storage stats loading.

- [ ] **Step 2: Run tests to verify failure**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.inventory.app.ui.server.*" --tests "com.inventory.app.ui.tools.*"`
Expected: FAIL.

- [ ] **Step 3: Implement `ServerScreen`, `QrCodeBitmap`, `ToolsScreen`, `LabelsScreen`, and `ImportWizardScreen`**

- `ServerScreen`: ON/OFF switch controlling `LanServerService`, LAN URL + ZXing QR code bitmap, 6-digit pairing PIN with live countdown timer + Regenerate button, Wi-Fi warning banner when not on LAN, paired sessions list with per-session Revoke and Revoke All.
- `ToolsScreen`: storage usage card (items/media bytes/free space), entry points to Labels Manager and Homebox Import Wizard.
- `LabelsScreen`: color-coded label list + create/edit/delete dialogs.
- `ImportWizardScreen`: SAF pickers for CSV, ZIP, or Folder → dry-run preview counts & warnings → `SKIP` / `UPDATE` selector → progress indicator → final `ImportReport` with per-row errors.

- [ ] **Step 4: Run full verification suite and commit**

Run: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
Expected: All unit tests PASS, lint clean, debug APK assembled.
Commit: `git commit -m "feat: add Server control, Labels, and Homebox Import wizard UI (#8)"`
