# Phase 2: Automatic Backups Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Scheduled, verified, optionally encrypted backups to a user-picked folder, with safe restore from the phone or the LAN web UI.

**Architecture:** `data/` gains a snapshot class that copies the database out with `VACUUM INTO` and imports rows back in one transaction. `backup/` holds the archive codec, encryption, engine, settings, folder access, runner and worker. The UI and Ktor routes call the same engine and runner.

**Tech Stack:** Kotlin 2.1.0, Room 2.6.1, Ktor 3.0.3, Compose, WorkManager 2.10.0 (new), Robolectric.

**Spec:** `docs/superpowers/specs/2026-12-22-phase2-automatic-backups-design.md`

## Global Constraints

- `minSdk 31`, `compileSdk 35`, JDK 21 for Gradle. WorkManager is the only new library (plus `work-testing` for tests).
- The database schema stays at version 1.
- Archives never contain `server_tokens` rows or `backup.*` / `ai.*` settings.
- The passphrase, the folder URI and session tokens never appear in logs or API responses.
- A restore that fails before its transaction commits leaves the inventory unchanged.
- Retention deletes only files this app instance created automatically.
- LAN UI: no external URLs; build DOM with `textContent`, never `innerHTML`.
- Run Gradle in the foreground. Prefix shell commands with `rtk`.
- Commits reference the issue number and end with the attribution trailer given by the harness.

Test command, referred to below as `TEST <class>`:

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
ANDROID_HOME=/Users/jordanhandy/Library/Android/sdk \
./gradlew :app:testDebugUnitTest --tests '<class>' --console=plain
```

## Review Focus

1. **Two phones share one backup folder.** Each must prune only its own files. Covered in Task 5 by an install tag in the filename.
2. **The folder provider cannot rename files** (some cloud providers). The backup must still finish. Covered in Task 5.
3. **An uploaded archive is larger than 50 MiB.** The existing multipart limit is 50 MiB, so restore must not inherit it. Covered in Task 7.
4. **The process dies mid-backup.** The leftover `.partial` file must be removed by the next run. Covered in Task 5.
5. **The user changes the passphrase, then restores an older backup.** The app must ask for the old passphrase, not fail silently with the saved one. Covered in Task 8.

## File Structure

| File | Responsibility |
|---|---|
| `data/InventorySnapshotStore.kt` | Export a clean database copy; validate and import one |
| `backup/BackupCrypto.kt` | Chunked AES-256-GCM streams |
| `backup/BackupArchive.kt` | Manifest, ZIP writing, verified ZIP reading |
| `backup/BackupEngine.kt` | Export, verify and restore |
| `backup/SecretStore.kt` | Keystore-backed secret storage, reused in Phase 3 |
| `backup/BackupSettings.kt` | Settings and last result |
| `backup/BackupDestination.kt` | Folder interface and SAF implementation |
| `backup/BackupRunner.kt` | One backup run, retention, result recording |
| `backup/AutomaticBackupWorker.kt` | Worker, scheduler, notification |
| `server/BackupRoutes.kt` | `/api/v1/backups/*` |
| `ui/tools/BackupsViewModel.kt`, `BackupsScreen.kt` | Android UI |

All paths are under `app/src/main/java/com/inventory/app/`. Tests mirror them under `app/src/test/java/com/inventory/app/`.

---

### Task 1: Safe media cleanup and schema export (#11)

**Files:**
- Modify: `media/LocalMediaBlobStore.kt`, `data/InventoryDatabase.kt`, `app/build.gradle.kts`
- Test: `media/LocalMediaBlobStoreTest.kt`
- Create (generated): `app/schemas/com.inventory.app.data.InventoryDatabase/1.json`

**Interfaces:**
- Produces: `LocalMediaBlobStore(rootDir, freeSpaceProvider, minFreeBytes, gcMinAgeMillis: Long = 86_400_000L, clock: () -> Long = System::currentTimeMillis)`. The signature of `deleteUnreferenced` is unchanged.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test
fun `deleteUnreferenced keeps temp thumbnails and recent files`() = runTest {
    var now = System.currentTimeMillis()
    val store = LocalMediaBlobStore(
        rootDir = tempFolder.newFolder("store-gc-age"),
        freeSpaceProvider = { 500L * 1024 * 1024 },
        clock = { now },
    )
    val orphan = store.put(ByteArrayInputStream("orphan".toByteArray()))
    val tmpThumb = File(store.thumbFileFor(orphan.sha256).parentFile, ".x.jpg.1.tmp").apply {
        parentFile?.mkdirs()
        writeBytes(byteArrayOf(1))
    }

    assertEquals(0, store.deleteUnreferenced(emptySet()))
    assertTrue(orphan.file.exists())

    now += 2 * 86_400_000L
    assertEquals(1, store.deleteUnreferenced(emptySet()))
    assertFalse(orphan.file.exists())
    assertTrue(tmpThumb.exists())
}

@Test
fun `re-adding an old blob protects it from cleanup`() = runTest {
    val store = LocalMediaBlobStore(
        rootDir = tempFolder.newFolder("store-gc-dedupe"),
        freeSpaceProvider = { 500L * 1024 * 1024 },
    )
    val blob = store.put(ByteArrayInputStream("same".toByteArray()))
    blob.file.setLastModified(System.currentTimeMillis() - 3 * 86_400_000L)

    store.put(ByteArrayInputStream("same".toByteArray()))

    assertEquals(0, store.deleteUnreferenced(emptySet()))
}
```

In the existing `deleteUnreferenced removes orphan blobs` test, add `gcMinAgeMillis = 0L` to the constructor call.

- [ ] **Step 2:** `TEST com.inventory.app.media.LocalMediaBlobStoreTest`. Expected: compile failure, no parameter `clock`.

- [ ] **Step 3: Implement**

Add constructor parameters `gcMinAgeMillis` and `clock`. In `put`, before returning a deduplicated blob:

```kotlin
target.setLastModified(clock())
```

In `deleteUnreferenced`, compute `val cutoff = clock() - gcMinAgeMillis` first, then change the two file conditions:

```kotlin
// media/
if (entry.name !in referencedHashes && entry.lastModified() <= cutoff && entry.delete()) {
    deletedBlobs++
}
// thumbs/
if (entry.isFile && !entry.name.endsWith(".tmp") && entry.lastModified() <= cutoff) {
    if (entry.name.removeSuffix(".jpg") !in referencedHashes) entry.delete()
}
```

In `InventoryDatabase`, set `exportSchema = true` and `version = SCHEMA_VERSION`, with `const val SCHEMA_VERSION = 1` in the companion. In `app/build.gradle.kts`, at top level:

```kotlin
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
```

- [ ] **Step 4:** Run the test again. Expected: PASS, and `app/schemas/.../1.json` exists.
- [ ] **Step 5:** Commit: `fix: protect in-flight media from cleanup and export Room schema (#11)`

---

### Task 2: Database snapshot export and import (#11)

**Files:**
- Create: `data/InventorySnapshotStore.kt`
- Modify: `data/Daos.kt` (add `SnapshotDao`), `data/InventoryDatabase.kt` (add `abstract fun snapshotDao(): SnapshotDao`)
- Test: `data/InventorySnapshotStoreTest.kt`

**Interfaces:**
- Produces:
  - `class InventorySnapshotStore(context: Context, db: InventoryDatabase)`
  - `suspend fun exportTo(target: File)`
  - `suspend fun replaceWith(staged: File, beforeCommit: suspend () -> Unit = {})`
  - `suspend fun syncVersion(): Long`
  - `suspend fun activeBlobHashes(): List<String>`
  - `class InvalidSnapshotException(message: String, cause: Throwable? = null) : IOException`

- [ ] **Step 1: Write the failing tests**

```kotlin
@RunWith(RobolectricTestRunner::class)
class InventorySnapshotStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var store: InventorySnapshotStore

    @Before fun setUp() {
        db = InventoryDatabase.inMemory(context)
        repo = RoomInventoryRepository(db) { 1_000L }
        store = InventorySnapshotStore(context, db)
    }

    @After fun tearDown() = db.close()

    private suspend fun seed() {
        repo.upsertLocation(Location(id = "z-parent", name = "Home", createdAt = 1, updatedAt = 1))
        repo.upsertLocation(Location(id = "a-child", parentId = "z-parent", name = "Garage", createdAt = 1, updatedAt = 1))
        repo.upsertLabel(Label(id = "tools", name = "Tools", createdAt = 1, updatedAt = 1))
        repo.upsertItem(Item(id = "gone", name = "Old", createdAt = 1, updatedAt = 1))
        repo.upsertItem(
            Item(id = "drill", name = "Cordless Drill", locationId = "a-child", createdAt = 1, updatedAt = 1),
            listOf("tools"),
        )
        repo.deleteItem("gone")
    }

    private suspend fun exported(): File =
        File(temp.root, "${UUID.randomUUID()}.db").also { store.exportTo(it) }

    @Test fun `snapshot restores rows, hierarchy, labels and search`() = runTest {
        seed()
        val file = exported()
        repo.upsertItem(Item(id = "extra", name = "Added later", createdAt = 1, updatedAt = 1))
        val liveVersion = repo.currentSyncVersion()

        store.replaceWith(file)

        assertEquals(listOf("drill"), repo.listItems().map { it.item.id })
        assertEquals("drill", repo.listItems(ItemQuery(searchQuery = "cordless")).single().item.id)
        assertEquals("z-parent", repo.getLocation("a-child")?.parentId)
        assertEquals("Tools", repo.getItemDetail("drill")!!.labels.single().name)
        assertEquals(liveVersion, repo.currentSyncVersion())
    }

    @Test fun `snapshot has no tokens or local settings`() = runTest {
        seed()
        repo.createSession("Mac", "SECRET_TOKEN_HASH")
        db.syncMetaDao().put(SyncMetaEntity("backup.settings", "SECRET_FOLDER"))
        db.syncMetaDao().put(SyncMetaEntity("ai.settings", "SECRET_AI"))

        val raw = exported().readBytes().toString(Charsets.ISO_8859_1)

        listOf("SECRET_TOKEN_HASH", "SECRET_FOLDER", "SECRET_AI").forEach { assertFalse(it, raw.contains(it)) }
    }

    @Test fun `restore signs out sessions and keeps local settings`() = runTest {
        seed()
        val file = exported()
        repo.createSession("Mac", "hash")
        db.syncMetaDao().put(SyncMetaEntity("backup.settings", "keep"))

        store.replaceWith(file)

        assertTrue(repo.listSessions(includeRevoked = true).isEmpty())
        assertEquals("keep", db.syncMetaDao().getValue("backup.settings"))
    }

    @Test fun `failure before commit leaves live data unchanged`() = runTest {
        seed()
        val file = exported()
        repo.upsertItem(Item(id = "extra", name = "Added later", createdAt = 1, updatedAt = 1))

        val failure = runCatching { store.replaceWith(file) { throw IOException("boom") } }

        assertEquals("boom", failure.exceptionOrNull()?.message)
        assertEquals(setOf("drill", "extra"), repo.listItems().map { it.item.id }.toSet())
    }

    @Test fun `garbage and newer schemas are rejected`() = runTest {
        val garbage = File(temp.root, "bad.db").apply { writeBytes(ByteArray(4096) { 7 }) }
        assertTrue(runCatching { store.replaceWith(garbage) }.exceptionOrNull() is InvalidSnapshotException)

        val newer = exported()
        SQLiteDatabase.openDatabase(newer.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 99 }
        assertTrue(runCatching { store.replaceWith(newer) }.exceptionOrNull() is InvalidSnapshotException)
    }
}
```

- [ ] **Step 2:** `TEST com.inventory.app.data.InventorySnapshotStoreTest`. Expected: unresolved reference `InventorySnapshotStore`.

- [ ] **Step 3: Add the DAO** to `Daos.kt`

```kotlin
@Dao
interface SnapshotDao {
    @Query("SELECT * FROM locations ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun locations(limit: Int, offset: Int): List<LocationEntity>
    @Query("SELECT * FROM labels ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun labels(limit: Int, offset: Int): List<LabelEntity>
    @Query("SELECT * FROM items ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun items(limit: Int, offset: Int): List<ItemEntity>
    @Query("SELECT * FROM item_labels ORDER BY itemId, labelId LIMIT :limit OFFSET :offset")
    suspend fun itemLabels(limit: Int, offset: Int): List<ItemLabelCrossRef>
    @Query("SELECT * FROM attachments ORDER BY id LIMIT :limit OFFSET :offset")
    suspend fun attachments(limit: Int, offset: Int): List<AttachmentEntity>

    @Insert suspend fun insertLocations(rows: List<LocationEntity>)
    @Insert suspend fun insertLabels(rows: List<LabelEntity>)
    @Insert suspend fun insertItems(rows: List<ItemEntity>)
    @Insert suspend fun insertItemLabels(rows: List<ItemLabelCrossRef>)
    @Insert suspend fun insertAttachments(rows: List<AttachmentEntity>)

    @Query("DELETE FROM item_labels") suspend fun clearItemLabels()
    @Query("DELETE FROM attachments") suspend fun clearAttachments()
    @Query("DELETE FROM items") suspend fun clearItems()
    @Query("DELETE FROM labels") suspend fun clearLabels()
    // RESTRICT foreign keys fire even when deferred, so detach children before deleting.
    @Query("UPDATE locations SET parentId = NULL") suspend fun detachLocations()
    @Query("DELETE FROM locations") suspend fun clearLocations()
    @Query("DELETE FROM server_tokens") suspend fun clearTokens()

    @Query("SELECT DISTINCT sha256 FROM attachments WHERE deletedAt IS NULL")
    suspend fun activeBlobHashes(): List<String>
}
```

- [ ] **Step 4: Implement the store**

```kotlin
package com.inventory.app.data

class InvalidSnapshotException(message: String, cause: Throwable? = null) : IOException(message, cause)

class InventorySnapshotStore(private val context: Context, private val db: InventoryDatabase) {
    private val dao = db.snapshotDao()

    suspend fun activeBlobHashes(): List<String> = dao.activeBlobHashes()

    suspend fun syncVersion(): Long = db.versionOrZero()

    suspend fun exportTo(target: File) = withContext(Dispatchers.IO) {
        db.openHelper.writableDatabase.execSQL("VACUUM INTO ?", arrayOf<Any?>(target.absolutePath))
        SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).use { copy ->
            copy.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
            copy.execSQL("DELETE FROM server_tokens")
            copy.execSQL("DELETE FROM sync_meta WHERE `key` LIKE 'backup.%' OR `key` LIKE 'ai.%'")
            // VACUUM may renumber items.rowid, which the external-content FTS index points at.
            copy.execSQL("INSERT INTO items_fts(items_fts) VALUES('rebuild')")
        }
    }

    suspend fun replaceWith(staged: File, beforeCommit: suspend () -> Unit = {}) = withContext(Dispatchers.IO) {
        check(staged)
        val source = Room.databaseBuilder(context, InventoryDatabase::class.java, staged.absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            val from = source.snapshotDao()
            db.withTransaction {
                val version = maxOf(db.versionOrZero(), source.versionOrZero())
                db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys = ON")
                dao.clearItemLabels()
                dao.clearAttachments()
                dao.clearItems()
                dao.clearLabels()
                dao.detachLocations()
                dao.clearLocations()
                dao.clearTokens()
                copy(from::locations, dao::insertLocations)
                copy(from::labels, dao::insertLabels)
                copy(from::items, dao::insertItems)
                copy(from::itemLabels, dao::insertItemLabels)
                copy(from::attachments, dao::insertAttachments)
                db.syncMetaDao().put(SyncMetaEntity(KEY_VERSION, version.toString()))
                beforeCommit()
            }
        } catch (e: IllegalStateException) {
            throw InvalidSnapshotException("Backup database does not match this app", e)
        } catch (e: SQLiteException) {
            throw InvalidSnapshotException("Backup database could not be read", e)
        } finally {
            source.close()
        }
    }

    private fun check(staged: File) {
        try {
            SQLiteDatabase.openDatabase(staged.path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
                if (raw.version !in 1..InventoryDatabase.SCHEMA_VERSION) {
                    throw InvalidSnapshotException("Backup was made by a newer version of the app")
                }
                raw.rawQuery("PRAGMA integrity_check", null).use {
                    if (!it.moveToFirst() || it.getString(0) != "ok") {
                        throw InvalidSnapshotException("Backup database is damaged")
                    }
                }
                raw.rawQuery("PRAGMA foreign_key_check", null).use {
                    if (it.moveToFirst()) throw InvalidSnapshotException("Backup database has broken links")
                }
            }
        } catch (e: SQLiteException) {
            throw InvalidSnapshotException("Backup database is damaged", e)
        }
    }

    private suspend fun InventoryDatabase.versionOrZero(): Long =
        syncMetaDao().getValue(KEY_VERSION)?.toLongOrNull() ?: 0L

    private suspend fun <T> copy(read: suspend (Int, Int) -> List<T>, write: suspend (List<T>) -> Unit) {
        var offset = 0
        while (true) {
            val rows = read(PAGE, offset)
            if (rows.isEmpty()) return
            write(rows)
            offset += rows.size
        }
    }

    private companion object {
        const val PAGE = 200
        const val KEY_VERSION = "current_sync_version"
    }
}
```

Reuse the constant from `RoomInventoryRepository` by making `KEY_SYNC_VERSION` `internal` instead of keeping `KEY_VERSION`.

- [ ] **Step 5:** Run the tests. Expected: 5 PASS. If the search assertion fails, the FTS rebuild or insert triggers are at fault; do not weaken the assertion.
- [ ] **Step 6:** Commit: `feat: add consistent database snapshot export and import (#11)`

---

### Task 3: Chunked encryption (#11)

**Files:**
- Create: `backup/BackupCrypto.kt`
- Test: `backup/BackupCryptoTest.kt`

**Interfaces:**
- Produces:
  - `class BackupException(val reason: Reason, message: String, cause: Throwable? = null) : IOException`, where `Reason` is `PASSPHRASE_REQUIRED, WRONG_PASSPHRASE, DAMAGED, UNSUPPORTED_VERSION, NOT_A_BACKUP, BUSY, LOW_STORAGE`
  - `class EncryptingOutputStream(out: OutputStream, passphrase: CharArray, iterations: Int = 600_000) : OutputStream`
  - `fun openBackupStream(input: InputStream, passphrase: CharArray?): InputStream` returns plaintext ZIP bytes for either format

- [ ] **Step 1: Write the failing tests**

```kotlin
class BackupCryptoTest {
    private val pass = "correct horse".toCharArray()

    private fun encrypt(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> EncryptingOutputStream(out, pass, 1_000).use { it.write(data) } }.toByteArray()

    private fun reasonOf(bytes: ByteArray, p: CharArray?): BackupException.Reason? =
        (runCatching { openBackupStream(ByteArrayInputStream(bytes), p).readBytes() }
            .exceptionOrNull() as? BackupException)?.reason

    @Test fun `round trips empty, exact-chunk and multi-chunk data`() {
        for (size in listOf(0, 1, CHUNK_BYTES, CHUNK_BYTES + 1, 2 * CHUNK_BYTES, 2 * CHUNK_BYTES + 77)) {
            val data = Random(size).nextBytes(size)
            assertArrayEquals("size $size", data, openBackupStream(ByteArrayInputStream(encrypt(data)), pass).readBytes())
        }
    }

    @Test fun `wrong and missing passphrases have distinct reasons`() {
        val bytes = encrypt(ByteArray(10))
        assertEquals(BackupException.Reason.WRONG_PASSPHRASE, reasonOf(bytes, "nope".toCharArray()))
        assertEquals(BackupException.Reason.PASSPHRASE_REQUIRED, reasonOf(bytes, null))
    }

    @Test fun `truncation at a chunk boundary is detected`() {
        val bytes = encrypt(ByteArray(2 * CHUNK_BYTES + 5))
        val cut = bytes.copyOf(HEADER_BYTES + 2 * (CHUNK_BYTES + TAG_BYTES))
        assertEquals(BackupException.Reason.DAMAGED, reasonOf(cut, pass))
    }

    @Test fun `reordered chunks are detected`() {
        val bytes = encrypt(ByteArray(3 * CHUNK_BYTES))
        val c = CHUNK_BYTES + TAG_BYTES
        val first = bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + c)
        val swapped = bytes.clone()
        bytes.copyInto(swapped, HEADER_BYTES, HEADER_BYTES + c, HEADER_BYTES + 2 * c)
        first.copyInto(swapped, HEADER_BYTES + c)
        assertNotNull(reasonOf(swapped, pass))
    }

    @Test fun `absurd iteration count is rejected`() {
        val bytes = encrypt(ByteArray(1))
        ByteBuffer.wrap(bytes).putInt(8 + SALT_BYTES, Int.MAX_VALUE)
        assertEquals(BackupException.Reason.DAMAGED, reasonOf(bytes, pass))
    }

    @Test fun `non-backup input is rejected`() {
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reasonOf("hello world".toByteArray(), null))
    }
}
```

- [ ] **Step 2:** `TEST com.inventory.app.backup.BackupCryptoTest`. Expected: unresolved references.

- [ ] **Step 3: Implement**

```kotlin
package com.inventory.app.backup

class BackupException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason { PASSPHRASE_REQUIRED, WRONG_PASSPHRASE, DAMAGED, UNSUPPORTED_VERSION, NOT_A_BACKUP, BUSY, LOW_STORAGE }
}

internal const val CHUNK_BYTES = 1024 * 1024
internal const val TAG_BYTES = 16
internal const val SALT_BYTES = 16
private const val PREFIX_BYTES = 7
private const val MAX_ITERATIONS = 2_000_000
private val MAGIC = "INVBKUP1".toByteArray(Charsets.US_ASCII)
internal val HEADER_BYTES = MAGIC.size + SALT_BYTES + 4 + PREFIX_BYTES

private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
    val spec = PBEKeySpec(passphrase, salt, iterations, 256)
    try {
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    } finally {
        spec.clearPassword()
    }
}

/** Nonce = random prefix | chunk index | final flag, so reordering and truncation fail authentication. */
private fun chunkCipher(mode: Int, key: SecretKeySpec, header: ByteArray, index: Int, final: Boolean): Cipher {
    val nonce = ByteBuffer.allocate(12)
        .put(header, header.size - PREFIX_BYTES, PREFIX_BYTES)
        .putInt(index)
        .put(if (final) 1 else 0)
        .array()
    return Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        updateAAD(header)
    }
}

class EncryptingOutputStream(
    private val out: OutputStream,
    passphrase: CharArray,
    iterations: Int = 600_000,
) : OutputStream() {
    private val buffer = ByteArray(CHUNK_BYTES)
    private var used = 0
    private var index = 0
    private var closed = false
    private val header: ByteArray
    private val key: SecretKeySpec

    init {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val prefix = ByteArray(PREFIX_BYTES).also(random::nextBytes)
        header = ByteBuffer.allocate(HEADER_BYTES).put(MAGIC).put(salt).putInt(iterations).put(prefix).array()
        key = deriveKey(passphrase, salt, iterations)
        out.write(header)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var pos = off
        var left = len
        while (left > 0) {
            if (used == CHUNK_BYTES) emit(final = false)
            val n = minOf(left, CHUNK_BYTES - used)
            b.copyInto(buffer, used, pos, pos + n)
            used += n
            pos += n
            left -= n
        }
    }

    private fun emit(final: Boolean) {
        out.write(chunkCipher(Cipher.ENCRYPT_MODE, key, header, index, final).doFinal(buffer, 0, used))
        index = Math.addExact(index, 1)
        used = 0
    }

    override fun flush() = out.flush()

    override fun close() {
        if (closed) return
        closed = true
        out.use { emit(final = true) }
    }
}

fun openBackupStream(input: InputStream, passphrase: CharArray?): InputStream {
    val source = BufferedInputStream(input, 64 * 1024)
    source.mark(MAGIC.size)
    val magic = source.readNBytes(MAGIC.size)
    source.reset()
    if (magic.contentEquals(MAGIC)) {
        if (passphrase == null || passphrase.isEmpty()) {
            throw BackupException(BackupException.Reason.PASSPHRASE_REQUIRED, "This backup is encrypted")
        }
        return DecryptingInputStream(source, passphrase)
    }
    if (magic.size >= 2 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) return source
    throw BackupException(BackupException.Reason.NOT_A_BACKUP, "This file is not an Inventory backup")
}

private class DecryptingInputStream(private val source: BufferedInputStream, passphrase: CharArray) : InputStream() {
    private val header = source.readNBytes(HEADER_BYTES)
    private val key: SecretKeySpec
    private var plain = ByteArray(0)
    private var pos = 0
    private var index = 0
    private var done = false

    init {
        if (header.size != HEADER_BYTES) throw damaged()
        val buf = ByteBuffer.wrap(header).position(MAGIC.size) as ByteBuffer
        val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
        val iterations = buf.getInt()
        if (iterations !in 1..MAX_ITERATIONS) throw damaged()
        key = deriveKey(passphrase, salt, iterations)
    }

    private fun damaged(cause: Throwable? = null) =
        BackupException(BackupException.Reason.DAMAGED, "Backup is damaged or incomplete", cause)

    private fun fill(): Boolean {
        while (pos == plain.size) {
            if (done) return false
            val chunk = source.readNBytes(CHUNK_BYTES + TAG_BYTES)
            if (chunk.size < TAG_BYTES) throw damaged()
            source.mark(1)
            val final = source.read() == -1
            if (!final) source.reset()
            plain = try {
                chunkCipher(Cipher.DECRYPT_MODE, key, header, index, final).doFinal(chunk)
            } catch (e: AEADBadTagException) {
                // A truncated single-chunk file is indistinguishable from a wrong passphrase.
                throw if (index == 0) {
                    BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase, or the backup is damaged", e)
                } else {
                    damaged(e)
                }
            }
            pos = 0
            index++
            done = final
        }
        return true
    }

    override fun read(): Int = if (fill()) plain[pos++].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, plain.size - pos)
        plain.copyInto(b, off, pos, pos + n)
        pos += n
        return n
    }

    override fun close() = source.close()
}
```

`InputStream.readNBytes(int)` needs API 33 and `minSdk` is 31. Add this private helper and use it in place of every `readNBytes` call above:

```kotlin
private fun InputStream.readUpTo(max: Int): ByteArray {
    val out = ByteArray(max)
    var n = 0
    while (n < max) {
        val r = read(out, n, max - n)
        if (r < 0) break
        n += r
    }
    return if (n == max) out else out.copyOf(n)
}
```

- [ ] **Step 4:** Run the tests. Expected: 6 PASS.
- [ ] **Step 5:** Commit: `feat: add chunked AES-GCM backup encryption (#11)`

---

### Task 4: Archive format and engine (#11)

**Files:**
- Create: `backup/BackupArchive.kt`, `backup/BackupEngine.kt`
- Test: `backup/LocalBackupEngineTest.kt`

**Interfaces:**
- Consumes: Tasks 1 to 3.
- Produces:

```kotlin
interface BackupEngine {
    /** Calls [sink] once the manifest is final. The sink opens the output and calls `write` exactly once. */
    suspend fun export(passphrase: CharArray?, sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit): BackupManifest
    suspend fun verify(input: InputStream, passphrase: CharArray?): BackupManifest
    suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest
}
```

- [ ] **Step 1: Write the failing tests**

```kotlin
@RunWith(RobolectricTestRunner::class)
class LocalBackupEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var blobs: LocalMediaBlobStore
    private lateinit var engine: LocalBackupEngine
    private lateinit var photoHash: String
    private var free = 500L * 1024 * 1024

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(context)
        repo = RoomInventoryRepository(db) { 1_000L }
        blobs = LocalMediaBlobStore(temp.newFolder("files"), { free }, 0L)
        engine = LocalBackupEngine(
            snapshots = InventorySnapshotStore(context, db),
            repository = repo,
            blobStore = blobs,
            thumbnails = null,
            stagingRoot = temp.newFolder("staging"),
            appVersion = "test",
            scope = CoroutineScope(Dispatchers.Unconfined),
            kdfIterations = 1_000,
        )
        repo.upsertItem(Item(id = "drill", name = "Drill", createdAt = 1, updatedAt = 1))
        photoHash = blobs.put(ByteArrayInputStream("photo".toByteArray())).sha256
        repo.upsertAttachment(
            Attachment(
                id = "a1", itemId = "drill", sha256 = photoHash, originalFilename = "p.jpg", mimeType = "image/jpeg",
                sizeBytes = 5, kind = AttachmentKind.PHOTO, createdAt = 1, updatedAt = 1,
            ),
        )
        Unit
    }

    @After fun tearDown() = db.close()

    private suspend fun export(pass: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        engine.export(pass?.toCharArray()) { _, write -> write(out) }
        return out.toByteArray()
    }

    private suspend fun reason(bytes: ByteArray, pass: String? = null) =
        (runCatching { engine.restore(ByteArrayInputStream(bytes), pass?.toCharArray()) }.exceptionOrNull() as? BackupException)?.reason

    /** Rewrites a plain archive; [edit] maps each entry and [extra] is appended. */
    private fun rewrite(zip: ByteArray, extra: Pair<String, ByteArray>? = null, edit: (String, ByteArray) -> ByteArray? = { _, b -> b }): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                generateSequence { input.nextEntry }.forEach { e ->
                    edit(e.name, input.readBytes())?.let { z.putNextEntry(ZipEntry(e.name)); z.write(it); z.closeEntry() }
                }
            }
            extra?.let { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return out.toByteArray()
    }

    private suspend fun wipe() {
        repo.deleteItem("drill")
        blobs.fileFor(photoHash).delete()
    }

    @Test fun `plain and encrypted backups restore items and media`() = runTest {
        for (pass in listOf(null, "secret")) {
            val bytes = export(pass)
            wipe()
            engine.restore(ByteArrayInputStream(bytes), pass?.toCharArray())
            assertEquals("Drill", repo.getItem("drill")?.name)
            assertEquals("photo", blobs.fileFor(photoHash).readText())
        }
    }

    @Test fun `tampered archives are rejected and live data survives`() = runTest {
        val zip = export()
        val cases = mapOf(
            "changed blob" to rewrite(zip) { n, b -> if (n.startsWith("media/")) "phota".toByteArray() else b },
            "oversized blob" to rewrite(zip) { n, b -> if (n.startsWith("media/")) b + b else b },
            "missing blob" to rewrite(zip) { n, b -> b.takeUnless { n.startsWith("media/") } },
            "undeclared entry" to rewrite(zip, extra = "notes.txt" to byteArrayOf(1)),
            "path traversal" to rewrite(zip, extra = "../../evil" to byteArrayOf(1)),
            "truncated" to zip.copyOf(zip.size / 2),
        )
        for ((name, bytes) in cases) {
            assertEquals(name, BackupException.Reason.DAMAGED, reason(bytes))
            assertEquals(name, "Drill", repo.getItem("drill")?.name)
        }
        assertFalse(File(temp.root.parentFile, "evil").exists())
    }

    @Test fun `newer format is rejected`() = runTest {
        val bytes = rewrite(export()) { n, b ->
            if (n == "manifest.json") b.decodeToString().replace("\"formatVersion\":1", "\"formatVersion\":2").toByteArray() else b
        }
        assertEquals(BackupException.Reason.UNSUPPORTED_VERSION, reason(bytes))
    }

    @Test fun `wrong passphrase and low storage are reported`() = runTest {
        val bytes = export("secret")
        assertEquals(BackupException.Reason.WRONG_PASSPHRASE, reason(bytes, "other"))
        free = 10L
        assertEquals(BackupException.Reason.LOW_STORAGE, reason(bytes, "secret"))
    }

    @Test fun `missing blob is reported but does not stop the backup`() = runTest {
        blobs.fileFor(photoHash).delete()
        var manifest: BackupManifest? = null
        engine.export(null) { m, write -> manifest = m; write(ByteArrayOutputStream()) }
        assertEquals(listOf(photoHash), manifest!!.missingBlobs)
    }

    @Test fun `second operation while busy is refused and staging is cleaned`() = runTest {
        engine.export(null) { _, write ->
            assertEquals(BackupException.Reason.BUSY, reason(ByteArray(0)))
            write(ByteArrayOutputStream())
        }
        assertTrue(File(temp.root, "staging").list().isNullOrEmpty())
    }
}
```

- [ ] **Step 2:** `TEST com.inventory.app.backup.LocalBackupEngineTest`. Expected: unresolved references.

- [ ] **Step 3: Implement `BackupArchive.kt`**

```kotlin
package com.inventory.app.backup

const val BACKUP_FORMAT_VERSION = 1
internal const val MANIFEST_NAME = "manifest.json"
internal const val DATABASE_NAME = "inventory.db"
private const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024
private val MEDIA_NAME = Regex("^media/([0-9a-f]{2})/(\\1[0-9a-f]{62})$")
private val archiveJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class BackupEntry(val sha256: String, val sizeBytes: Long)

@Serializable
data class BackupManifest(
    val formatVersion: Int = BACKUP_FORMAT_VERSION,
    val appVersion: String,
    val schemaVersion: Int,
    val syncVersion: Long,
    val createdAt: Long,
    val encrypted: Boolean,
    val entries: Map<String, BackupEntry>,
    val missingBlobs: List<String> = emptyList(),
)

internal fun mediaEntryName(sha256: String) = "media/${sha256.take(2)}/$sha256"

private fun damaged(message: String, cause: Throwable? = null) =
    BackupException(BackupException.Reason.DAMAGED, message, cause)

internal fun writeArchive(out: OutputStream, manifest: BackupManifest, fileFor: (String) -> File) {
    ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry(MANIFEST_NAME))
        zip.write(archiveJson.encodeToString(manifest).toByteArray())
        zip.closeEntry()
        manifest.entries.keys.forEach { name ->
            // Photos and videos are already compressed.
            zip.setLevel(if (name == DATABASE_NAME) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION)
            zip.putNextEntry(ZipEntry(name))
            fileFor(name).inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

/**
 * Reads the whole archive and checks every declared size and checksum.
 * [target] returns where to store an entry, or null to check it without storing.
 */
internal fun readArchive(
    input: InputStream,
    passphrase: CharArray?,
    onManifest: (BackupManifest) -> Unit = {},
    target: (String) -> File?,
): BackupManifest {
    val plain = openBackupStream(input, passphrase)
    try {
        val zip = ZipInputStream(plain)
        if (zip.nextEntry?.name != MANIFEST_NAME) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP, "This file is not an Inventory backup")
        }
        val manifest = parseManifest(zip)
        onManifest(manifest)
        val seen = mutableSetOf<String>()
        while (true) {
            val name = zip.nextEntry?.name ?: break
            val expected = manifest.entries[name] ?: throw damaged("Backup contains an unexpected file")
            if (!seen.add(name)) throw damaged("Backup contains a duplicate file")
            checkEntry(zip, expected, target(name))
        }
        if (seen != manifest.entries.keys) throw damaged("Backup is incomplete")
        // Read to the end so the final encrypted chunk is authenticated.
        val drain = ByteArray(8192)
        while (plain.read(drain) >= 0) Unit
        return manifest
    } catch (e: ZipException) {
        throw damaged("Backup is damaged", e)
    } catch (e: EOFException) {
        throw damaged("Backup is incomplete", e)
    }
}

private fun parseManifest(zip: ZipInputStream): BackupManifest {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = zip.read(buffer)
        if (n < 0) break
        bytes.write(buffer, 0, n)
        if (bytes.size() > MAX_MANIFEST_BYTES) throw damaged("Backup manifest is too large")
    }
    val manifest = try {
        archiveJson.decodeFromString<BackupManifest>(bytes.toString("UTF-8"))
    } catch (e: IllegalArgumentException) {
        throw damaged("Backup manifest is unreadable", e)
    }
    if (manifest.formatVersion != BACKUP_FORMAT_VERSION || manifest.schemaVersion > InventoryDatabase.SCHEMA_VERSION) {
        throw BackupException(BackupException.Reason.UNSUPPORTED_VERSION, "Update the app to restore this backup")
    }
    if (DATABASE_NAME !in manifest.entries) throw damaged("Backup has no database")
    manifest.entries.forEach { (name, entry) ->
        val validName = name == DATABASE_NAME || MEDIA_NAME.matchEntire(name)?.groupValues?.get(2) == entry.sha256
        if (!validName || entry.sizeBytes < 0) throw damaged("Backup manifest is invalid")
    }
    return manifest
}

private fun checkEntry(zip: InputStream, expected: BackupEntry, target: File?) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    target?.parentFile?.mkdirs()
    (target?.outputStream() ?: OutputStream.nullOutputStream()).use { out ->
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            size += n
            if (size > expected.sizeBytes) throw damaged("Backup file is larger than declared")
            digest.update(buffer, 0, n)
            out.write(buffer, 0, n)
        }
    }
    if (size != expected.sizeBytes || digest.digest().toHex() != expected.sha256) throw damaged("Backup checksum does not match")
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun File.toBackupEntry(): BackupEntry {
    val digest = MessageDigest.getInstance("SHA-256")
    val size = DigestInputStream(inputStream(), digest).use { it.copyTo(OutputStream.nullOutputStream()) }
    return BackupEntry(digest.digest().toHex(), size)
}
```

- [ ] **Step 4: Implement `BackupEngine.kt`** (the interface above, plus)

```kotlin
class LocalBackupEngine(
    private val snapshots: InventorySnapshotStore,
    private val repository: InventoryRepository,
    private val blobStore: MediaBlobStore,
    private val thumbnails: ThumbnailGenerator?,
    private val stagingRoot: File,
    private val appVersion: String,
    private val scope: CoroutineScope,
    private val kdfIterations: Int = 600_000,
    private val clock: () -> Long = System::currentTimeMillis,
) : BackupEngine {
    private val mutex = Mutex()

    override suspend fun export(
        passphrase: CharArray?,
        sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit,
    ): BackupManifest = exclusive { staging ->
        val snapshot = File(staging, DATABASE_NAME)
        snapshots.exportTo(snapshot)
        val entries = linkedMapOf(DATABASE_NAME to snapshot.toBackupEntry())
        val missing = mutableListOf<String>()
        for (hash in snapshots.activeBlobHashes()) {
            coroutineContext.ensureActive()
            val file = blobStore.fileFor(hash)
            val entry = if (file.isFile) file.toBackupEntry() else null
            if (entry?.sha256 == hash) entries[mediaEntryName(hash)] = entry else missing += hash
        }
        val manifest = BackupManifest(
            appVersion = appVersion,
            schemaVersion = InventoryDatabase.SCHEMA_VERSION,
            syncVersion = snapshots.syncVersion(),
            createdAt = clock(),
            encrypted = passphrase != null,
            entries = entries,
            missingBlobs = missing,
        )
        sink(manifest) { raw ->
            runInterruptible(Dispatchers.IO) {
                val out = if (passphrase != null) EncryptingOutputStream(raw, passphrase, kdfIterations) else raw
                writeArchive(out, manifest) { name ->
                    if (name == DATABASE_NAME) snapshot else blobStore.fileFor(name.substringAfterLast('/'))
                }
            }
        }
        manifest
    }

    override suspend fun verify(input: InputStream, passphrase: CharArray?): BackupManifest =
        runInterruptible(Dispatchers.IO) { readArchive(input, passphrase) { null } }

    override suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest = exclusive { staging ->
        val manifest = runInterruptible(Dispatchers.IO) {
            readArchive(input, passphrase, onManifest = ::requireSpace) { name -> File(staging, name) }
        }
        for (name in manifest.entries.keys - DATABASE_NAME) {
            val file = File(staging, name)
            file.inputStream().use { blobStore.put(it, file.length()) }
            file.delete()
        }
        try {
            snapshots.replaceWith(File(staging, DATABASE_NAME))
        } catch (e: InvalidSnapshotException) {
            throw BackupException(BackupException.Reason.DAMAGED, e.message ?: "Backup database is damaged", e)
        }
        scope.launch { tidyMedia() }
        manifest
    }

    private fun requireSpace(manifest: BackupManifest) {
        // Blobs move out of staging one at a time, so the peak is the total plus the largest file.
        var needed = SPACE_MARGIN
        for (entry in manifest.entries.values) needed = saturatedAdd(needed, entry.sizeBytes)
        needed = saturatedAdd(needed, manifest.entries.values.maxOf { it.sizeBytes })
        if (blobStore.availableStorageBytes() < needed) {
            throw BackupException(BackupException.Reason.LOW_STORAGE, "Not enough free storage to restore this backup")
        }
    }

    private fun saturatedAdd(a: Long, b: Long) = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    private suspend fun tidyMedia() {
        try {
            blobStore.deleteUnreferenced(repository.listReferencedBlobHashes())
            val generator = thumbnails ?: return
            repository.listAttachments().distinctBy { it.sha256 }.forEach { a ->
                val source = blobStore.fileFor(a.sha256)
                val thumb = blobStore.thumbFileFor(a.sha256)
                if (source.isFile && !thumb.isFile) {
                    try {
                        generator.generate(source, thumb, a.kind, a.mimeType)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // One unreadable file must not stop the rest.
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BackupEngine", "Media cleanup after restore failed", e)
        }
    }

    private suspend fun <T> exclusive(block: suspend (File) -> T): T {
        if (!mutex.tryLock()) {
            throw BackupException(BackupException.Reason.BUSY, "Another backup or restore is running")
        }
        try {
            // The lock is held, so anything left here is from a killed process.
            stagingRoot.deleteRecursively()
            val staging = File(stagingRoot, UUID.randomUUID().toString())
            if (!staging.mkdirs()) throw IOException("Unable to create staging folder")
            return withContext(Dispatchers.IO) { block(staging) }
        } finally {
            stagingRoot.listFiles()?.forEach { it.deleteRecursively() }
            mutex.unlock()
        }
    }

    private companion object {
        const val SPACE_MARGIN = 50L * 1024 * 1024
    }
}
```

`listAttachments()` with no argument must return active attachments; confirm in `RoomInventoryRepository` before relying on it.

- [ ] **Step 5:** Run the tests. Expected: 6 PASS. The low-storage test sets `free` to 10 bytes, below the 50 MiB margin.
- [ ] **Step 6:** Commit: `feat: add verified backup archive and restore engine (#11)`

---

### Task 5: Settings, folder access and backup runner (#13)

**Files:**
- Create: `backup/SecretStore.kt`, `backup/BackupSettings.kt`, `backup/BackupDestination.kt`, `backup/BackupRunner.kt`
- Test: `backup/BackupRunnerTest.kt`, `backup/BackupFakes.kt`

**Interfaces:**
- Consumes: `BackupEngine`, `BackupException`, `SyncMetaDao`.
- Produces:

```kotlin
interface SecretStore { fun get(name: String): String?; fun put(name: String, value: String?) }
const val BACKUP_PASSPHRASE = "backup.passphrase"

@Serializable enum class BackupFrequency(val days: Long) { DAILY(1), WEEKLY(7) }
@Serializable data class BackupSettings(
    val enabled: Boolean = false, val frequency: BackupFrequency = BackupFrequency.DAILY,
    val chargingOnly: Boolean = false, val unmeteredOnly: Boolean = false,
    val retentionCount: Int = 5, val folderUri: String? = null, val encrypt: Boolean = false,
    val installTag: String = "",
)
@Serializable data class BackupLastResult(val at: Long, val success: Boolean, val sizeBytes: Long? = null, val error: String? = null, val missingFiles: Int = 0)

class BackupSettingsStore(private val dao: SyncMetaDao) {
    suspend fun settings(): BackupSettings
    suspend fun save(settings: BackupSettings)
    suspend fun lastResult(): BackupLastResult?
    suspend fun record(result: BackupLastResult)
}

class BackupFile(val id: String, val name: String)
interface BackupDestination {
    fun list(): List<BackupFile>
    fun create(name: String): BackupFile
    fun output(file: BackupFile): OutputStream
    fun input(file: BackupFile): InputStream
    /** Returns null when the provider cannot rename. */
    fun rename(file: BackupFile, name: String): BackupFile?
    fun delete(file: BackupFile)
}

class BackupRunner(engine: BackupEngine, store: BackupSettingsStore, secrets: SecretStore, openFolder: (String) -> BackupDestination, clock: () -> Long = System::currentTimeMillis) {
    suspend fun run(automatic: Boolean): BackupLastResult   // throws on failure, after recording it
}
internal fun backupsToPrune(names: List<String>, installTag: String, keep: Int): List<String>
```

- [ ] **Step 1: Write the fakes and failing tests**

`BackupFakes.kt`:

```kotlin
class FakeSecretStore : SecretStore {
    val values = mutableMapOf<String, String>()
    override fun get(name: String) = values[name]
    override fun put(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
}

class FakeBackupEngine : BackupEngine {
    var failure: Exception? = null
    var verifyFailure: Exception? = null
    var lastPassphrase: String? = null
    var restored: ByteArray? = null
    val manifest = BackupManifest(appVersion = "t", schemaVersion = 1, syncVersion = 1, createdAt = 1, encrypted = false, entries = emptyMap())
    override suspend fun export(passphrase: CharArray?, sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit): BackupManifest {
        lastPassphrase = passphrase?.concatToString()
        sink(manifest) { out -> out.write("backup".toByteArray()); failure?.let { throw it }; out.close() }
        return manifest
    }
    override suspend fun verify(input: InputStream, passphrase: CharArray?) = manifest.also { input.readBytes(); verifyFailure?.let { throw it } }
    override suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest {
        failure?.let { throw it }
        lastPassphrase = passphrase?.concatToString()
        restored = input.readBytes()
        return manifest
    }
}

class FakeDestination(val canRename: Boolean = true) : BackupDestination {
    val files = linkedMapOf<String, ByteArray>()
    override fun list() = files.keys.map { BackupFile(it, it) }
    override fun create(name: String) = BackupFile(name, name).also { files[name] = ByteArray(0) }
    override fun output(file: BackupFile): OutputStream = object : ByteArrayOutputStream() {
        override fun close() { files[file.id] = toByteArray() }
    }
    override fun input(file: BackupFile): InputStream = ByteArrayInputStream(files.getValue(file.id))
    override fun rename(file: BackupFile, name: String): BackupFile? {
        if (!canRename) return null
        files[name] = files.remove(file.id)!!
        return BackupFile(name, name)
    }
    override fun delete(file: BackupFile) { files.remove(file.id) }
}
```

`BackupRunnerTest.kt`:

```kotlin
@RunWith(RobolectricTestRunner::class)
class BackupRunnerTest {
    private lateinit var db: InventoryDatabase
    private lateinit var store: BackupSettingsStore
    private val engine = FakeBackupEngine()
    private val secrets = FakeSecretStore()
    private var folder = FakeDestination()
    private var now = 1_800_000_000_000L
    private val runner by lazy { BackupRunner(engine, store, secrets, { folder }, { now }) }

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        store.save(BackupSettings(folderUri = "content://folder", retentionCount = 2))
    }

    @After fun tearDown() = db.close()

    @Test fun `automatic runs keep the newest and never touch other files`() = runTest {
        folder.files["holiday.zip"] = byteArrayOf(1)
        folder.files["inventory-auto-ffffff-20200101-000000.zip"] = byteArrayOf(1)
        runner.run(automatic = false)
        repeat(4) { now += 60_000; runner.run(automatic = true) }

        val tag = store.settings().installTag
        assertEquals(2, folder.files.keys.count { it.startsWith("inventory-auto-$tag-") })
        assertEquals(1, folder.files.keys.count { it.startsWith("inventory-manual-") })
        assertTrue("holiday.zip" in folder.files)
        assertTrue("inventory-auto-ffffff-20200101-000000.zip" in folder.files)
        assertTrue(store.lastResult()!!.success)
        assertEquals(6L, store.lastResult()!!.sizeBytes)
    }

    @Test fun `failed verification keeps older backups and removes the partial file`() = runTest {
        repeat(2) { now += 60_000; runner.run(automatic = true) }
        val before = folder.files.keys.toSet()
        engine.verifyFailure = BackupException(BackupException.Reason.DAMAGED, "bad copy")
        now += 60_000

        assertTrue(runCatching { runner.run(automatic = true) }.isFailure)

        assertEquals(before, folder.files.keys.toSet())
        assertEquals("bad copy", store.lastResult()!!.error)
    }

    @Test fun `leftover partial from a killed run is removed`() = runTest {
        runner.run(automatic = true)
        val stale = "inventory-auto-${store.settings().installTag}-20200101-000000.zip.partial"
        folder.files[stale] = byteArrayOf(1)
        now += 60_000
        runner.run(automatic = true)
        assertFalse(stale in folder.files)
    }

    @Test fun `folder without rename support still gets a finished backup`() = runTest {
        folder = FakeDestination(canRename = false)
        runner.run(automatic = true)
        assertEquals(1, folder.files.size)
        assertTrue(folder.files.keys.single().endsWith(".zip"))
        assertEquals("backup", folder.files.values.single().decodeToString())
    }

    @Test fun `encryption uses the saved passphrase and refuses to run without it`() = runTest {
        store.save(store.settings().copy(encrypt = true))
        assertTrue(runCatching { runner.run(automatic = true) }.isFailure)
        assertTrue(folder.files.isEmpty())

        secrets.put(BACKUP_PASSPHRASE, "secret")
        runner.run(automatic = true)
        assertEquals("secret", engine.lastPassphrase)
        assertTrue(folder.files.keys.single().endsWith(".invbackup"))
    }
}
```

- [ ] **Step 2:** `TEST com.inventory.app.backup.BackupRunnerTest`. Expected: unresolved references.

- [ ] **Step 3: Implement `SecretStore.kt`**

```kotlin
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    @Synchronized
    override fun get(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        } catch (_: GeneralSecurityException) {
            null // Key was lost, for example after a device migration. The user must enter the secret again.
        }
    }

    @Synchronized
    override fun put(name: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(name).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
    }

    private companion object {
        const val ALIAS = "inventory.secrets"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
```

- [ ] **Step 4: Implement `BackupSettings.kt`** (the data classes above, plus)

```kotlin
class BackupSettingsStore(private val dao: SyncMetaDao) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun settings(): BackupSettings {
        val saved = read<BackupSettings>("backup.settings") ?: BackupSettings()
        if (saved.installTag.isNotEmpty()) return saved
        val tag = ByteArray(3).also(SecureRandom()::nextBytes).toHex()
        return saved.copy(installTag = tag).also { save(it) }
    }

    suspend fun save(settings: BackupSettings) {
        require(settings.retentionCount in 1..100) { "Keep between 1 and 100 backups" }
        dao.put(SyncMetaEntity("backup.settings", json.encodeToString(settings)))
    }

    suspend fun lastResult(): BackupLastResult? = read("backup.last_result")

    suspend fun record(result: BackupLastResult) =
        dao.put(SyncMetaEntity("backup.last_result", json.encodeToString(result)))

    private suspend inline fun <reified T> read(key: String): T? =
        dao.getValue(key)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}
```

- [ ] **Step 5: Implement `SafBackupDestination` in `BackupDestination.kt`**

```kotlin
class SafBackupDestination(private val resolver: ContentResolver, private val tree: Uri) : BackupDestination {
    private val rootId = DocumentsContract.getTreeDocumentId(tree)

    private fun uri(file: BackupFile): Uri = Uri.parse(file.id)

    override fun list(): List<BackupFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("Backup folder is unavailable")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                    add(BackupFile(doc.toString(), it.getString(1).orEmpty()))
                }
            }
        }
    }

    override fun create(name: String): BackupFile {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: throw IOException("Could not create a file in the backup folder")
        return BackupFile(doc.toString(), name)
    }

    override fun output(file: BackupFile): OutputStream =
        resolver.openOutputStream(uri(file), "w") ?: throw IOException("Could not write to the backup folder")

    override fun input(file: BackupFile): InputStream =
        resolver.openInputStream(uri(file)) ?: throw IOException("Could not read from the backup folder")

    override fun rename(file: BackupFile, name: String): BackupFile? = try {
        DocumentsContract.renameDocument(resolver, uri(file), name)?.let { BackupFile(it.toString(), name) }
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    override fun delete(file: BackupFile) {
        DocumentsContract.deleteDocument(resolver, uri(file))
    }
}
```

- [ ] **Step 6: Implement `BackupRunner.kt`**

```kotlin
private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

internal fun backupsToPrune(names: List<String>, installTag: String, keep: Int): List<String> {
    val own = Regex("^inventory-auto-${Regex.escape(installTag)}-\\d{8}-\\d{6}\\.(zip|invbackup)$")
    return names.filter(own::matches).sortedByDescending { it.substringBeforeLast('.') }.drop(keep)
}

class BackupRunner(
    private val engine: BackupEngine,
    private val store: BackupSettingsStore,
    private val secrets: SecretStore,
    private val openFolder: (String) -> BackupDestination,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(automatic: Boolean): BackupLastResult = withContext(Dispatchers.IO) {
        try {
            backUp(automatic).also { store.record(it) }
        } catch (e: Exception) {
            val message = when (e) {
                is CancellationException -> "Backup was stopped before it finished"
                is SecurityException -> "Access to the backup folder was lost. Choose the folder again."
                else -> e.message ?: "Backup failed"
            }
            withContext(NonCancellable) { store.record(BackupLastResult(clock(), success = false, error = message)) }
            throw e
        }
    }

    private suspend fun backUp(automatic: Boolean): BackupLastResult {
        val settings = store.settings()
        val folder = openFolder(settings.folderUri ?: throw IllegalStateException("Choose a backup folder first"))
        val passphrase = if (settings.encrypt) {
            secrets.get(BACKUP_PASSPHRASE)?.toCharArray() ?: throw IllegalStateException("Enter the backup passphrase again")
        } else {
            null
        }
        val kind = if (automatic) "auto" else "manual"
        val extension = if (settings.encrypt) "invbackup" else "zip"
        val name = "inventory-$kind-${settings.installTag}-${STAMP.format(Instant.ofEpochMilli(clock()))}.$extension"
        var working: BackupFile? = null
        try {
            var size = 0L
            val manifest = engine.export(passphrase) { _, write ->
                // The engine lock is held here, so no other run can own these partial files.
                val stale = Regex("^inventory-(auto|manual)-${settings.installTag}-.*\\.partial$")
                folder.list().filter { stale.matches(it.name) }.forEach { quietly { folder.delete(it) } }
                val partial = folder.create("$name.partial").also { working = it }
                val out = CountingOutputStream(folder.output(partial))
                out.use { write(it) }
                size = out.count
            }
            folder.input(working!!).use { engine.verify(it, passphrase) }
            val renamed = folder.rename(working!!, name)
            if (renamed != null) {
                working = null
            } else {
                val partial = working!!
                val copy = folder.create(name).also { working = it }
                try {
                    folder.input(partial).use { input -> folder.output(copy).use { input.copyTo(it) } }
                    folder.input(copy).use { engine.verify(it, passphrase) }
                    working = null
                } finally {
                    quietly { folder.delete(partial) }
                }
            }
            if (automatic) {
                // The new backup is safe already, so a pruning problem is not a backup failure.
                quietly {
                    val files = folder.list()
                    val doomed = backupsToPrune(files.map { it.name }, settings.installTag, settings.retentionCount).toSet()
                    files.filter { it.name in doomed }.forEach { file -> quietly { folder.delete(file) } }
                }
            }
            return BackupLastResult(clock(), success = true, sizeBytes = size, missingFiles = manifest.missingBlobs.size)
        } finally {
            working?.let { file -> quietly { folder.delete(file) } }
        }
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w("BackupRunner", "Backup folder cleanup failed: ${e.javaClass.simpleName}")
        }
    }
}

private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    var count = 0L
        private set
    override fun write(b: Int) { out.write(b); count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
}
```

- [ ] **Step 7:** Run the tests. Expected: 5 PASS.
- [ ] **Step 8:** Commit: `feat: add backup settings, folder access, runner and retention (#13)`

---

### Task 6: Worker, schedule, notification and wiring (#13)

**Files:**
- Create: `backup/AutomaticBackupWorker.kt`
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `AndroidManifest.xml`, `AppContainer.kt`, `res/values/strings.xml`
- Test: `backup/AutomaticBackupWorkerTest.kt`

**Interfaces:**
- Consumes: `BackupRunner`, `BackupSettings`.
- Produces: `class BackupScheduler(context: Context) { fun apply(settings: BackupSettings) }`, `internal fun backupRequest(settings: BackupSettings): PeriodicWorkRequest?`, `internal fun shouldRetry(error: Exception, attempt: Int): Boolean`, and `AppContainer` properties `backupEngine`, `backupSettings`, `secretStore`, `backupRunner`, `backupScheduler`.

- [ ] **Step 1: Add dependencies**

```toml
work = "2.10.0"
androidx-work-runtime = { group = "androidx.work", name = "work-runtime-ktx", version.ref = "work" }
androidx-work-testing = { group = "androidx.work", name = "work-testing", version.ref = "work" }
```

```kotlin
implementation(libs.androidx.work.runtime)
testImplementation(libs.androidx.work.testing)
```

- [ ] **Step 2: Write the failing tests**

```kotlin
@RunWith(RobolectricTestRunner::class)
class AutomaticBackupWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun worker(attempt: Int = 0, run: suspend () -> Unit) =
        TestListenableWorkerBuilder<AutomaticBackupWorker>(context)
            .setRunAttemptCount(attempt)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(c: Context, name: String, p: WorkerParameters) = AutomaticBackupWorker(c, p, run)
            }).build()

    private fun notifications() = shadowOf(context.getSystemService(NotificationManager::class.java)).size()

    @Test fun `disabled or folderless settings schedule nothing`() {
        assertNull(backupRequest(BackupSettings(enabled = false, folderUri = "content://x")))
        assertNull(backupRequest(BackupSettings(enabled = true, folderUri = null)))
    }

    @Test fun `settings map to interval and constraints`() {
        val spec = backupRequest(
            BackupSettings(true, BackupFrequency.WEEKLY, chargingOnly = true, unmeteredOnly = true, folderUri = "content://x"),
        )!!.workSpec
        assertEquals(TimeUnit.DAYS.toMillis(7), spec.intervalDuration)
        assertTrue(spec.constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
        val plain = backupRequest(BackupSettings(true, folderUri = "content://x"))!!.workSpec
        assertEquals(NetworkType.NOT_REQUIRED, plain.constraints.requiredNetworkType)
    }

    @Test fun `success returns success without a notification`() = runTest {
        assertEquals(ListenableWorker.Result.success(), worker { }.doWork())
        assertEquals(0, notifications())
    }

    @Test fun `io errors retry then fail with a notification`() = runTest {
        assertEquals(ListenableWorker.Result.retry(), worker(0) { throw IOException("offline") }.doWork())
        assertEquals(0, notifications())
        assertEquals(ListenableWorker.Result.failure(), worker(2) { throw IOException("offline") }.doWork())
        assertEquals(1, notifications())
    }

    @Test fun `lost folder access and bad configuration never retry`() {
        assertFalse(shouldRetry(SecurityException(), 0))
        assertFalse(shouldRetry(IllegalStateException(), 0))
        assertFalse(shouldRetry(FileNotFoundException(), 0))
        assertTrue(shouldRetry(BackupException(BackupException.Reason.BUSY, "busy"), 0))
        assertFalse(shouldRetry(BackupException(BackupException.Reason.WRONG_PASSPHRASE, "x"), 0))
    }
}
```

Add `shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)` in `@Before`.

- [ ] **Step 3:** `TEST com.inventory.app.backup.AutomaticBackupWorkerTest`. Expected: unresolved references.

- [ ] **Step 4: Implement**

```kotlin
private const val WORK_NAME = "automatic-backup"
private const val CHANNEL_ID = "backups"
private const val PROGRESS_ID = 8746
private const val FAILURE_ID = 8747

internal fun backupRequest(settings: BackupSettings): PeriodicWorkRequest? {
    if (!settings.enabled || settings.folderUri == null) return null
    val constraints = Constraints.Builder()
        .setRequiresCharging(settings.chargingOnly)
        .setRequiredNetworkType(if (settings.unmeteredOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
        .build()
    return PeriodicWorkRequestBuilder<AutomaticBackupWorker>(settings.frequency.days, TimeUnit.DAYS)
        .setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
        .build()
}

class BackupScheduler(private val context: Context) {
    fun apply(settings: BackupSettings) {
        val manager = WorkManager.getInstance(context)
        val request = backupRequest(settings)
        if (request == null) {
            manager.cancelUniqueWork(WORK_NAME)
        } else {
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}

internal fun shouldRetry(error: Exception, attempt: Int): Boolean = attempt < 2 && when (error) {
    is BackupException -> error.reason == BackupException.Reason.BUSY || error.reason == BackupException.Reason.DAMAGED
    is FileNotFoundException -> false
    is IOException -> true
    else -> false
}

class AutomaticBackupWorker(
    context: Context,
    params: WorkerParameters,
    private val runBackup: suspend () -> Unit,
) : CoroutineWorker(context, params) {
    @Suppress("unused") // WorkManager creates the worker through this constructor.
    constructor(context: Context, params: WorkerParameters) : this(
        context,
        params,
        { (context.applicationContext as InventoryApplication).container.backupRunner.run(automatic = true) },
    )

    override suspend fun doWork(): Result {
        try {
            setForeground(foregroundInfo())
        } catch (e: IllegalStateException) {
            // ponytail: Android can refuse this from the background, leaving a ~10 minute limit.
            // Incremental backups are the upgrade path if large libraries time out.
            Log.i("BackupWorker", "Running without foreground priority")
        }
        return try {
            runBackup()
            Result.success()
        } catch (e: CancellationException) {
            notifyFailure("The backup was stopped before it finished")
            throw e
        } catch (e: Exception) {
            if (shouldRetry(e, runAttemptCount)) {
                Result.retry()
            } else {
                notifyFailure(if (e is SecurityException) "Choose the backup folder again" else e.message ?: "Backup failed")
                Result.failure()
            }
        }
    }

    private fun manager(): NotificationManager =
        applicationContext.getSystemService(NotificationManager::class.java).also {
            it.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, applicationContext.getString(R.string.backup_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

    private fun notification(title: Int, text: String?, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(applicationContext.getString(title))
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun foregroundInfo(): ForegroundInfo {
        manager()
        return ForegroundInfo(
            PROGRESS_ID,
            notification(R.string.backup_running, null, ongoing = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun notifyFailure(message: String) =
        manager().notify(FAILURE_ID, notification(R.string.backup_failed, message, ongoing = false))
}
```

A user turning the schedule off also cancels a running worker. Skip the notification in that case: check `stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP` on API 31+ before calling `notifyFailure`.

Strings: `backup_channel_name` "Backups", `backup_running` "Backing up inventory", `backup_failed` "Inventory backup failed".

Manifest (add `xmlns:tools`):

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```

`AppContainer`:

```kotlin
private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
val secretStore: SecretStore = KeystoreSecretStore(appContext)
val backupSettings = BackupSettingsStore(database.syncMetaDao())
val backupEngine: BackupEngine = LocalBackupEngine(
    snapshots = InventorySnapshotStore(appContext, database),
    repository = repository,
    blobStore = blobStore,
    thumbnails = thumbnailGenerator,
    stagingRoot = File(appContext.filesDir, "backup-staging"),
    appVersion = appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty(),
    scope = appScope,
)
val backupRunner = BackupRunner(
    backupEngine, backupSettings, secretStore,
    { SafBackupDestination(appContext.contentResolver, Uri.parse(it)) },
)
val backupScheduler = BackupScheduler(appContext)
```

Staging is in `filesDir` because Android may clear `cacheDir` during a restore.

- [ ] **Step 5:** Run the worker tests, then the full suite. Expected: all PASS.
- [ ] **Step 6:** Commit: `feat: schedule automatic backups with WorkManager (#13)`

---

### Task 7: LAN routes and web UI (#15)

**Files:**
- Create: `server/BackupRoutes.kt`
- Modify: `server/InventoryServerModule.kt`, `server/LanServerService.kt`, `InventoryApplication.kt`, `assets/lan-ui/{index.html,api.js,app.js}`
- Test: `server/BackupRoutesTest.kt`, `server/LanWebUiAssetTest.kt`

**Interfaces:**
- Consumes: `BackupEngine`, `BackupSettingsStore`.
- Produces: `class LanBackups(val engine: BackupEngine, val settings: BackupSettingsStore)`; `inventoryServerModule(..., backups: LanBackups? = null)`; `LanServerDependencies.backups: LanBackups? = null`.

- [ ] **Step 1: Write the failing tests**

Build `BackupRoutesTest` with the same `setUp` as `LanServerApiTest`, plus `FakeBackupEngine` and a `BackupSettingsStore`, and pass `backups = LanBackups(engine, settings)` to `inventoryServerModule`. Pair with:

```kotlin
private suspend fun ApplicationTestBuilder.token(): String {
    val body = client.post("/api/v1/auth/pair") {
        contentType(ContentType.Application.Json)
        setBody("""{"pin":"${pairingManager.currentPin().pin}","clientLabel":"t"}""")
    }.bodyAsText()
    return Json.parseToJsonElement(body).jsonObject.getValue("token").jsonPrimitive.content
}

private suspend fun ApplicationTestBuilder.restore(token: String?, fields: List<Pair<String, String>>, file: ByteArray) =
    client.post("/api/v1/backups/restore") {
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        setBody(MultiPartFormDataContent(formData {
            fields.forEach { (k, v) -> append(k, v) }
            append("file", file, Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"b.zip\"") })
        }))
    }

@Test fun `all routes need a session`() = testServer {
    assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/backups/status").status)
    assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/backups/export").status)
    assertEquals(HttpStatusCode.Unauthorized, restore(null, listOf("confirm" to "true"), byteArrayOf(1)).status)
    assertNull(engine.restored)
}

@Test fun `status hides the folder uri`() = testServer {
    settings.save(BackupSettings(enabled = true, folderUri = "content://SECRET"))
    val body = client.get("/api/v1/backups/status") { header(HttpHeaders.Authorization, "Bearer ${token()}") }.bodyAsText()
    assertFalse(body.contains("SECRET"))
    assertTrue(body.contains("\"folderConfigured\":true"))
}

@Test fun `export downloads an attachment with the given passphrase`() = testServer {
    val token = token()
    val response = client.submitForm("/api/v1/backups/export", parameters { append("passphrase", "pw") }) {
        header(HttpHeaders.Authorization, "Bearer $token")
    }
    assertEquals("backup", response.bodyAsText())
    assertTrue(response.headers[HttpHeaders.ContentDisposition]!!.contains(".invbackup"))
    assertEquals("pw", engine.lastPassphrase)
}

@Test fun `restore needs confirmation before the file`() = testServer {
    val token = token()
    assertEquals(HttpStatusCode.BadRequest, restore(token, emptyList(), byteArrayOf(1)).status)
    assertNull(engine.restored)
    assertEquals(HttpStatusCode.OK, restore(token, listOf("confirm" to "true"), byteArrayOf(1, 2)).status)
    assertArrayEquals(byteArrayOf(1, 2), engine.restored)
}

@Test fun `restore accepts archives over 50 MiB`() = testServer {
    val big = ByteArray(51 * 1024 * 1024)
    assertEquals(HttpStatusCode.OK, restore(token(), listOf("confirm" to "true"), big).status)
    assertEquals(big.size, engine.restored!!.size)
}

@Test fun `engine errors map to a clear status`() = testServer {
    engine.failure = BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase")
    val response = restore(token(), listOf("confirm" to "true"), byteArrayOf(1))
    assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    assertTrue(response.bodyAsText().contains("wrong_passphrase"))
}
```

In `LanWebUiAssetTest`, add `assertTrue("Missing backups view", lower.contains("view-backups"))`.

- [ ] **Step 2:** `TEST com.inventory.app.server.*`. Expected: unresolved reference `LanBackups`.

- [ ] **Step 3: Implement `BackupRoutes.kt`**

```kotlin
class LanBackups(val engine: BackupEngine, val settings: BackupSettingsStore)

@Serializable
data class BackupStatusDto(
    val enabled: Boolean, val frequency: String, val chargingOnly: Boolean, val unmeteredOnly: Boolean,
    val retentionCount: Int, val encrypted: Boolean, val folderConfigured: Boolean, val last: BackupLastResult?,
)

@Serializable
data class BackupRestoreResponse(val restored: Boolean, val createdAt: Long, val missingFiles: Int)

internal fun BackupException.httpStatus(): HttpStatusCode = when (reason) {
    BackupException.Reason.BUSY -> HttpStatusCode.Conflict
    BackupException.Reason.LOW_STORAGE -> HttpStatusCode.InsufficientStorage
    else -> HttpStatusCode.UnprocessableEntity
}

internal fun Route.backupRoutes(backups: LanBackups, clock: () -> Long, onRestored: (ApplicationCall) -> Unit) {
    route("/backups") {
        get("/status") {
            val s = backups.settings.settings()
            call.respond(
                BackupStatusDto(
                    s.enabled, s.frequency.name, s.chargingOnly, s.unmeteredOnly, s.retentionCount,
                    s.encrypt, s.folderUri != null, backups.settings.lastResult(),
                ),
            )
        }

        post("/export") {
            val passphrase = call.receiveParameters()["passphrase"]?.takeIf { it.isNotEmpty() }?.toCharArray()
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(clock()))
            val extension = if (passphrase != null) "invbackup" else "zip"
            // The sink runs after the snapshot succeeds, so earlier failures still produce a normal error response.
            backups.engine.export(passphrase) { _, write ->
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"inventory-$stamp.$extension\"")
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondOutputStream(ContentType.Application.OctetStream) { write(this) }
            }
        }

        post("/restore") {
            var confirmed = false
            var passphrase: CharArray? = null
            var manifest: BackupManifest? = null
            // Archives hold the whole media library, so the default 50 MiB part limit does not fit.
            call.receiveMultipart(formFieldLimit = Long.MAX_VALUE).forEachPart { part ->
                try {
                    when (part) {
                        is PartData.FormItem -> when (part.name) {
                            "confirm" -> confirmed = part.value == "true"
                            "passphrase" -> passphrase = part.value.takeIf { it.isNotEmpty() }?.toCharArray()
                        }
                        is PartData.FileItem -> if (manifest == null) {
                            require(confirmed) { "Send confirm=true before the file to replace the inventory" }
                            manifest = part.provider().toInputStream().use { backups.engine.restore(it, passphrase) }
                        }
                        else -> Unit
                    }
                } finally {
                    part.dispose()
                }
            }
            val done = manifest ?: throw IllegalArgumentException("Multipart file part is required")
            onRestored(call)
            call.respond(BackupRestoreResponse(true, done.createdAt, done.missingBlobs.size))
        }
    }
}
```

In `inventoryServerModule`: add the `backups` parameter; call `backups?.let { backupRoutes(it, clock, ::clearSessionCookie) }` beside the `/stats` route; and add to `StatusPages`:

```kotlin
exception<BackupException> { call, cause ->
    call.respond(cause.httpStatus(), ApiErrorResponse(cause.message ?: "Backup failed", cause.reason.name.lowercase()))
}
```

Pass `backups` through `LanServerDependencies`, `createAndStartServer` and `InventoryApplication` (`LanBackups(container.backupEngine, container.backupSettings)`).

- [ ] **Step 4:** Run the server tests. Expected: PASS.

- [ ] **Step 5: Web UI.** In `api.js`:

```js
getBackupStatus() {
  return request('/backups/status');
},

restoreBackup(file, passphrase) {
  const fd = new FormData();
  fd.append('confirm', 'true');
  fd.append('passphrase', passphrase || '');
  fd.append('file', file, file.name);
  return request('/backups/restore', { method: 'POST', body: fd });
},
```

In `index.html`, add a `data-view="backups"` nav tab before Storage & Sessions, reusing the Import tab's markup, and this section after `view-import`:

```html
<section id="view-backups" class="view-panel" aria-labelledby="backups-heading" hidden>
  <div class="page-header">
    <div class="workspace-title-group"><h1 id="backups-heading" tabindex="-1">Backups</h1></div>
  </div>
  <div id="backups-error" class="inline-alert inline-alert-danger" role="alert" hidden></div>
  <div class="card-surface import-card">
    <h2>Automatic backups</h2>
    <p id="backup-schedule"></p>
    <p id="backup-last" class="meta-text"></p>
    <p class="meta-text">Change the schedule and folder in the Android app under Tools, Backups.</p>
  </div>
  <form id="backup-export-form" class="card-surface import-card" method="post" action="/api/v1/backups/export" target="backup-export-frame">
    <h2>Download a backup</h2>
    <label for="backup-export-pass">Passphrase (optional)</label>
    <input id="backup-export-pass" name="passphrase" type="password" autocomplete="new-password">
    <p class="meta-text">This page is not encrypted. Other people on this network could read the passphrase or an unprotected download. A lost passphrase cannot be recovered.</p>
    <button type="submit" class="btn btn-primary">Download backup</button>
  </form>
  <iframe name="backup-export-frame" id="backup-export-frame" title="Backup download" hidden></iframe>
  <form id="backup-restore-form" class="card-surface import-card">
    <h2>Restore a backup</h2>
    <label for="backup-restore-file">Backup file</label>
    <input id="backup-restore-file" type="file" accept=".zip,.invbackup" required>
    <label for="backup-restore-pass">Passphrase, if encrypted</label>
    <input id="backup-restore-pass" type="password" autocomplete="off">
    <p class="meta-text">Restoring replaces every item, location, label and attachment, and signs out all browsers.</p>
    <button id="backup-restore-btn" type="submit" class="btn btn-danger">Restore and replace</button>
  </form>
</section>
```

In `app.js`, add `'backups'` to `valid`, its title, and `else if (next === 'backups') refreshBackups();` in `switchView`, and to the manual refresh handler. Then:

```js
async function refreshBackups() {
  showAlert($('backups-error'), '');
  try {
    const s = await api.getBackupStatus();
    $('backup-schedule').textContent = s.enabled
      ? (s.frequency === 'WEEKLY' ? 'Weekly' : 'Daily') + ', keeping the last ' + s.retentionCount + (s.encrypted ? ', encrypted.' : ', not encrypted.')
      : 'Off.';
    const last = s.last;
    $('backup-last').textContent = !last ? 'No backup has run yet.'
      : new Date(last.at).toLocaleString() + (last.success ? ': succeeded, ' + formatBytes(last.sizeBytes || 0) : ': failed. ' + (last.error || ''));
  } catch (err) {
    showAlert($('backups-error'), err?.message || 'Failed to load backup status.');
  }
}

async function restoreBackup(event) {
  event.preventDefault();
  const file = $('backup-restore-file').files[0];
  if (!file) return;
  const ok = await confirmDialog({
    title: 'Replace the whole inventory?',
    message: 'Everything on the phone is replaced with this backup. This cannot be undone.',
    confirmLabel: 'Restore and replace',
  });
  if (!ok) return;
  const btn = $('backup-restore-btn');
  btn.disabled = true;
  showAlert($('backups-error'), '');
  try {
    await api.restoreBackup(file, $('backup-restore-pass').value);
    $('backup-restore-form').reset();
    showPairScreen('Backup restored. Pair again with a new PIN from the app.');
  } catch (err) {
    showAlert($('backups-error'), err?.message || 'Restore failed. Nothing was changed.');
  } finally {
    btn.disabled = false;
  }
}

// A successful download does not load the frame; only an error response does.
function showExportError() {
  const text = $('backup-export-frame').contentDocument?.body?.textContent?.trim();
  if (!text) return;
  let message = 'Backup download failed.';
  try { message = JSON.parse(text).error || message; } catch { /* Not JSON. */ }
  showAlert($('backups-error'), message);
}
```

Register `submit` on the restore form and `load` on the frame beside the other listeners. Match `confirmDialog` to the helper `revokeAllSessions` already uses at `app.js:1848`.

- [ ] **Step 6:** Run `node --check` on both JS files and `TEST com.inventory.app.server.*`. Expected: PASS.
- [ ] **Step 7:** Commit: `feat: add backup routes and web UI (#15)`

---

### Task 8: Android Backups screen (#15)

**Files:**
- Create: `ui/tools/BackupsViewModel.kt`, `ui/tools/BackupsScreen.kt`
- Modify: `ui/tools/ToolsScreen.kt`, `ui/navigation/AppNavHost.kt`
- Test: `ui/tools/BackupsViewModelTest.kt`

**Interfaces:**
- Consumes: `BackupSettingsStore`, `BackupRunner`, `BackupEngine`, `SecretStore`, `BackupScheduler.apply`.
- Produces: `BackupsScreen(viewModel, onBack)`, `Routes.BACKUPS = "tools/backups"`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupsViewModelTest {
    private lateinit var db: InventoryDatabase
    private lateinit var store: BackupSettingsStore
    private val engine = FakeBackupEngine()
    private val secrets = FakeSecretStore()
    private val scheduled = mutableListOf<BackupSettings>()
    private lateinit var vm: BackupsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = BackupSettingsStore(db.syncMetaDao())
        vm = BackupsViewModel(store, BackupRunner(engine, store, secrets, { FakeDestination() }), engine, secrets, scheduled::add)
    }

    @After fun tearDown() { Dispatchers.resetMain(); db.close() }

    private suspend fun await(match: (BackupsUiState) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.uiState.first(match) }
    }

    @Test fun `changing settings saves and reschedules`() = runTest {
        await { it.loaded }
        vm.update { it.copy(folderUri = "content://x", enabled = true) }
        await { it.settings.enabled }
        assertTrue(store.settings().enabled)
        assertTrue(scheduled.last().enabled)
    }

    @Test fun `encryption needs a passphrase of eight characters`() = runTest {
        await { it.loaded }
        vm.setPassphrase("short")
        await { it.message != null }
        assertFalse(store.settings().encrypt)
        vm.setPassphrase("long enough")
        await { it.settings.encrypt }
        assertEquals("long enough", secrets.get(BACKUP_PASSPHRASE))
    }

    @Test fun `encrypted restore asks for a passphrase and ignores the saved one`() = runTest {
        secrets.put(BACKUP_PASSPHRASE, "current")
        engine.failure = BackupException(BackupException.Reason.PASSPHRASE_REQUIRED, "encrypted")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, null)
        await { it.restore == RestoreState.NEEDS_PASSPHRASE }

        engine.failure = null
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, "older")
        await { it.restore == RestoreState.DONE }
        assertEquals("older", engine.lastPassphrase)
    }

    @Test fun `failed restore says nothing changed`() = runTest {
        engine.failure = BackupException(BackupException.Reason.DAMAGED, "Backup is damaged")
        vm.restore({ ByteArrayInputStream(byteArrayOf(1)) }, null)
        val state = await { it.message != null }
        assertEquals("Backup is damaged. Your inventory was not changed.", state.message)
        assertEquals(RestoreState.IDLE, state.restore)
    }

    @Test fun `back up now records the result`() = runTest {
        await { it.loaded }
        vm.update { it.copy(folderUri = "content://x") }
        await { it.settings.folderUri != null }
        vm.backUpNow()
        assertTrue(await { it.last != null }.last!!.success)
    }
}
```

- [ ] **Step 2:** `TEST com.inventory.app.ui.tools.BackupsViewModelTest`. Expected: unresolved references.

- [ ] **Step 3: Implement the view model**

```kotlin
enum class RestoreState { IDLE, RUNNING, NEEDS_PASSPHRASE, DONE }

data class BackupsUiState(
    val loaded: Boolean = false,
    val settings: BackupSettings = BackupSettings(),
    val last: BackupLastResult? = null,
    val backingUp: Boolean = false,
    val restore: RestoreState = RestoreState.IDLE,
    val message: String? = null,
)

class BackupsViewModel(
    private val store: BackupSettingsStore,
    private val runner: BackupRunner,
    private val engine: BackupEngine,
    private val secrets: SecretStore,
    private val schedule: (BackupSettings) -> Unit,
) : ViewModel() {
    private val _uiState = MutableStateFlow(BackupsUiState())
    val uiState: StateFlow<BackupsUiState> = _uiState.asStateFlow()
    private val saveLock = Mutex()

    init { refresh() }

    fun refresh() = guarded("Could not load backup settings") { reload() }

    private suspend fun reload() {
        val settings = store.settings()
        val last = store.lastResult()
        _uiState.update { it.copy(loaded = true, settings = settings, last = last) }
    }

    fun update(change: (BackupSettings) -> BackupSettings) = guarded("Could not save backup settings") {
        saveLock.withLock {
            val next = change(store.settings())
            store.save(next)
            schedule(next)
        }
        reload()
    }

    fun setPassphrase(value: String) {
        if (value.length < 8) {
            _uiState.update { it.copy(message = "Use at least 8 characters") }
            return
        }
        guarded("Could not save the passphrase") {
            withContext(Dispatchers.IO) { secrets.put(BACKUP_PASSPHRASE, value) }
            saveLock.withLock { store.save(store.settings().copy(encrypt = true)) }
            reload()
        }
    }

    fun disableEncryption() = guarded("Could not change encryption") {
        saveLock.withLock { store.save(store.settings().copy(encrypt = false)) }
        withContext(Dispatchers.IO) { secrets.put(BACKUP_PASSPHRASE, null) }
        reload()
    }

    fun backUpNow() {
        if (_uiState.value.backingUp) return
        _uiState.update { it.copy(backingUp = true) }
        viewModelScope.launch {
            try {
                runner.run(automatic = false)
                _uiState.update { it.copy(message = "Backup finished") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: "Backup failed") }
            } finally {
                _uiState.update { it.copy(backingUp = false) }
            }
            reload()
        }
    }

    fun restore(open: () -> InputStream, passphrase: String?) {
        if (_uiState.value.restore == RestoreState.RUNNING) return
        _uiState.update { it.copy(restore = RestoreState.RUNNING, message = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { open().use { engine.restore(it, passphrase?.toCharArray()) } }
                _uiState.update { it.copy(restore = RestoreState.DONE, message = "Backup restored") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = (e as? BackupException)?.reason
                val askAgain = reason == BackupException.Reason.PASSPHRASE_REQUIRED || reason == BackupException.Reason.WRONG_PASSPHRASE
                _uiState.update {
                    it.copy(
                        restore = if (askAgain) RestoreState.NEEDS_PASSPHRASE else RestoreState.IDLE,
                        message = if (reason == BackupException.Reason.PASSPHRASE_REQUIRED) null
                        else "${(e.message ?: "Restore failed").trimEnd('.')}. Your inventory was not changed.",
                    )
                }
            }
        }
    }

    fun endRestore() = _uiState.update { it.copy(restore = RestoreState.IDLE) }

    fun clearMessage() = _uiState.update { it.copy(message = null) }

    private fun guarded(fallback: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: fallback) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                BackupsViewModel(
                    container.backupSettings, container.backupRunner, container.backupEngine,
                    container.secretStore, container.backupScheduler::apply,
                )
            }
        }
    }
}
```

Leaving the screen cancels a restore. That is safe, because an uncommitted transaction rolls back. The view model is created in `AppNavHost`, so it survives navigation within the app.

- [ ] **Step 4:** Run the tests. Expected: 5 PASS.

- [ ] **Step 5: Implement the screen**

```kotlin
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupsScreen(viewModel: BackupsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val resolver = LocalContext.current.contentResolver
    val snackbar = remember { SnackbarHostState() }
    var restoreUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var askNewPassphrase by rememberSaveable { mutableStateOf(false) }
    val busy = state.backingUp || state.restore == RestoreState.RUNNING

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() } }
    LaunchedEffect(state.restore) { if (state.restore == RestoreState.DONE) { restoreUri = null; viewModel.endRestore() } }

    val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val previous = state.settings.folderUri
            resolver.takePersistableUriPermission(uri, access)
            viewModel.update { it.copy(folderUri = uri.toString()) }
            if (previous != null && previous != uri.toString()) {
                runCatching { resolver.releasePersistableUriPermission(Uri.parse(previous), access) }
            }
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoreUri = it }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun startRestore(passphrase: String?) {
        val uri = restoreUri ?: return
        viewModel.restore({ resolver.openInputStream(uri) ?: throw IOException("Could not open the backup") }, passphrase)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backups") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val settings = state.settings
            LastBackup(state.last)
            Button(onClick = viewModel::backUpNow, enabled = settings.folderUri != null && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.backingUp) "Backing up…" else "Back up now")
            }
            OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (settings.folderUri == null) "Choose backup folder" else "Change backup folder")
            }
            settings.folderUri?.let {
                Text(Uri.parse(it).lastPathSegment.orEmpty(), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Toggle("Automatic backups", settings.enabled, settings.folderUri != null) { on ->
                if (on && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                viewModel.update { it.copy(enabled = on) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupFrequency.entries.forEach { f ->
                    FilterChip(
                        selected = settings.frequency == f,
                        onClick = { viewModel.update { it.copy(frequency = f) } },
                        label = { Text(if (f == BackupFrequency.DAILY) "Daily" else "Weekly") },
                    )
                }
            }
            Toggle("Only while charging", settings.chargingOnly) { on -> viewModel.update { it.copy(chargingOnly = on) } }
            Toggle("Only on unmetered Wi-Fi", settings.unmeteredOnly) { on -> viewModel.update { it.copy(unmeteredOnly = on) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep last ${settings.retentionCount} backups", Modifier.weight(1f))
                IconButton(onClick = { viewModel.update { it.copy(retentionCount = (it.retentionCount - 1).coerceAtLeast(1)) } }) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Keep fewer backups")
                }
                IconButton(onClick = { viewModel.update { it.copy(retentionCount = (it.retentionCount + 1).coerceAtMost(100)) } }) {
                    Icon(Icons.Rounded.Add, contentDescription = "Keep more backups")
                }
            }
            Toggle("Encrypt backups", settings.encrypt) { on -> if (on) askNewPassphrase = true else viewModel.disableEncryption() }
            if (settings.encrypt) TextButton(onClick = { askNewPassphrase = true }) { Text("Change passphrase") }
            HorizontalDivider()
            OutlinedButton(onClick = { pickBackup.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.restore == RestoreState.RUNNING) "Restoring…" else "Restore from backup")
            }
        }
    }

    if (askNewPassphrase) {
        PassphraseDialog(
            title = "Set backup passphrase",
            text = "You need this passphrase to restore. If you lose it, encrypted backups cannot be opened. Older backups keep their old passphrase.",
            confirmTwice = true,
            onConfirm = { viewModel.setPassphrase(it); askNewPassphrase = false },
            onDismiss = { askNewPassphrase = false },
        )
    }
    if (restoreUri != null && state.restore == RestoreState.IDLE) {
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text("Replace the whole inventory?") },
            text = { Text("Every item, location, label and attachment is replaced with this backup, and all paired browsers are signed out. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { startRestore(null) }) { Text("Restore and replace") } },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("Cancel") } },
        )
    }
    if (state.restore == RestoreState.NEEDS_PASSPHRASE) {
        PassphraseDialog(
            title = "Enter backup passphrase",
            text = "Use the passphrase that was set when this backup was made.",
            confirmTwice = false,
            onConfirm = ::startRestore,
            onDismiss = { restoreUri = null; viewModel.endRestore() },
        )
    }
}

@Composable
private fun LastBackup(last: BackupLastResult?) {
    val text = when {
        last == null -> "No backup yet"
        last.success -> "Last backup: ${DateFormat.getDateTimeInstance().format(Date(last.at))}, ${formatStorageBytes(last.sizeBytes ?: 0)}"
        else -> "Last backup failed: ${last.error}"
    }
    Text(text, color = if (last?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    if (last != null && last.missingFiles > 0) {
        Text("${last.missingFiles} media files were missing or damaged and are not in the backup.", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun PassphraseDialog(title: String, text: String, confirmTwice: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val options = KeyboardOptions(keyboardType = KeyboardType.Password)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                OutlinedTextField(first, { first = it }, label = { Text("Passphrase") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = options)
                if (confirmTwice) {
                    OutlinedTextField(second, { second = it }, label = { Text("Repeat passphrase") }, singleLine = true,
                        isError = second.isNotEmpty() && second != first,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = options)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(first) },
                enabled = if (confirmTwice) first.length >= 8 && first == second else first.isNotEmpty(),
            ) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
```

In `ToolsScreen`, add `onOpenBackups: () -> Unit` and a `ToolNavigationCard` with `Icons.Rounded.Backup`, title "Backups", subtitle "Automatic backups, encryption and restore". In `AppNavHost`, add `Routes.BACKUPS`, create the view model with `BackupsViewModel.factory(container)`, and register the destination like `Routes.LABELS`.

- [ ] **Step 6:** Run the full suite, `:app:lintDebug` and `:app:assembleDebug`. Expected: PASS, 0 lint errors.
- [ ] **Step 7:** Commit: `feat: add Android backup and restore screen (#15)`

---

### Task 9: Emulator check, review and pull request

- [ ] **Step 1:** Install on the `captr36` emulator. Add an item with a photo, choose a folder under Downloads, set a passphrase and run Back up now. Confirm the `.invbackup` file exists.
- [ ] **Step 2:** Delete the item and restore. Enter a wrong passphrase first, then the right one. Confirm the item, photo, thumbnail and search result are back.
- [ ] **Step 3:** Enable daily backups and force the job with `adb shell cmd jobscheduler run -f com.inventory.app <jobId>` (find the ID with `adb shell dumpsys jobscheduler | grep com.inventory.app`). Confirm an `inventory-auto-` file appears.
- [ ] **Step 4:** Delete the folder and force the job again. Confirm the failure notification and the error on the Backups screen.
- [ ] **Step 5:** Start the LAN server, run `adb forward tcp:8745 tcp:8745`, then pair, download and restore from a desktop browser. Confirm it returns to the pairing screen.
- [ ] **Step 6:** Run a whole-branch review and fix what it finds.
- [ ] **Step 7:** Run every verification command in `docs/HANDOFF.md`, update that file, and ask the user before pushing or opening the pull request (closes #11, #13, #15).
