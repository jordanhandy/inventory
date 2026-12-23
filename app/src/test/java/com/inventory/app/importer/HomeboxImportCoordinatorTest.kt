package com.inventory.app.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.ImportFormat
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Location
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class HomeboxImportCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private lateinit var blobStore: LocalMediaBlobStore
    private lateinit var stagingDir: File
    private lateinit var thumbCalls: MutableList<String>
    private lateinit var coordinator: HomeboxImportCoordinator
    private var now = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        now = 1_000L
        repository = RoomInventoryRepository(db) { now }
        blobStore = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("media-root"),
            freeSpaceProvider = { 100L * 1024 * 1024 },
            minFreeBytes = 0L,
        )
        stagingDir = tempFolder.newFolder("import-staging")
        thumbCalls = mutableListOf()
        val fakeThumbGenerator = object : ThumbnailGenerator {
            override suspend fun generate(
                sourceFile: File,
                thumbOutputFile: File,
                kind: AttachmentKind,
                mimeType: String,
            ): MediaMetadata {
                thumbCalls.add(sourceFile.name)
                thumbOutputFile.parentFile?.mkdirs()
                thumbOutputFile.writeText("thumb")
                return MediaMetadata(thumbnailFile = thumbOutputFile, width = 100, height = 80)
            }
        }
        coordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = fakeThumbGenerator,
            tempDir = stagingDir,
            sqliteRunnerFactory = { file -> JdbcSqliteQueryRunner(file) },
            clock = { now },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `preview CSV reports counts without mutating repository`() = runTest {
        val csv = """
            HB.name,HB.location,HB.labels,HB.asset_id,HB.quantity
            Drill,Home / Garage / Shelf A,"Tools, Power",A-1,1
            Saw,Home / Garage / Shelf B,Tools,A-2,1
            ,Home / Garage,Missing,A-3,1
        """.trimIndent()

        val preview = coordinator.previewCsv(csv.byteInputStream(Charsets.UTF_8))

        assertEquals(ImportFormat.HOMEBOX_CSV, preview.format)
        assertEquals(4, preview.locationsToCreate) // Home, Garage, Shelf A, Shelf B
        assertEquals(2, preview.labelsToCreate) // Tools, Power
        assertEquals(2, preview.itemsToCreate)
        assertEquals(0, preview.itemsExisting)
        assertEquals(0, preview.attachmentsToImport)
        assertEquals(1, preview.warnings.size)
        assertEquals(4, preview.warnings.single().rowNumber)

        assertTrue(repository.listLocations().isEmpty())
        assertTrue(repository.listLabels().isEmpty())
        assertTrue(repository.listItems().isEmpty())
    }

    @Test
    fun `commit CSV creates nested locations, labels, items, and is idempotent on re-import with SKIP vs UPDATE`() = runTest {
        val initialCsv = """
            HB.name,HB.location,HB.labels,HB.asset_id,HB.quantity,HB.description,HB.notes,HB.purchase_price,HB.custom_color
            Hammer Drill,Home / Garage / Shelf A,"Tools, Power",A-1,1,Initial description,Initial note,149.99,Blue
        """.trimIndent()

        val preview1 = coordinator.previewCsv(initialCsv.byteInputStream(Charsets.UTF_8))
        val report1 = coordinator.commit(preview1.importToken, ConflictMode.SKIP)

        assertEquals(ImportFormat.HOMEBOX_CSV, report1.format)
        assertEquals(ConflictMode.SKIP, report1.conflictMode)
        assertEquals(3, report1.locationsCreated)
        assertEquals(2, report1.labelsCreated)
        assertEquals(1, report1.itemsCreated)
        assertEquals(0, report1.itemsUpdated)
        assertEquals(0, report1.itemsSkipped)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())

        val locations = repository.listLocations()
        val home = locations.single { it.name == "Home" }
        val garage = locations.single { it.name == "Garage" }
        val shelf = locations.single { it.name == "Shelf A" }
        assertEquals(home.id, garage.parentId)
        assertEquals(garage.id, shelf.parentId)

        val storedItem = repository.listItems(ItemQuery(limit = 50)).single()
        assertEquals(shelf.id, storedItem.location?.id)
        assertEquals(setOf("Tools", "Power"), storedItem.labels.map { it.name }.toSet())
        assertEquals("Initial description", storedItem.item.description)
        assertEquals(14999L, storedItem.item.purchasePriceCents)
        assertEquals(mapOf("HB.custom_color" to "Blue"), storedItem.item.customFields)

        // Re-import modified row with SKIP leaves existing item untouched.
        val updatedCsv = """
            HB.name,HB.location,HB.labels,HB.asset_id,HB.quantity,HB.description,HB.notes,HB.purchase_price,HB.custom_color
            Hammer Drill,Home / Garage / Shelf A,"Tools, Heavy",A-1,3,Updated description,Updated note,199.99,Red
        """.trimIndent()

        val previewSkip = coordinator.previewCsv(updatedCsv.byteInputStream(Charsets.UTF_8))
        assertEquals(0, previewSkip.locationsToCreate)
        assertEquals(1, previewSkip.labelsToCreate) // Heavy
        assertEquals(0, previewSkip.itemsToCreate)
        assertEquals(1, previewSkip.itemsExisting)

        val reportSkip = coordinator.commit(previewSkip.importToken, ConflictMode.SKIP)
        assertEquals(0, reportSkip.itemsCreated)
        assertEquals(0, reportSkip.itemsUpdated)
        assertEquals(1, reportSkip.itemsSkipped)
        val afterSkip = repository.listItems().single()
        assertEquals("Initial description", afterSkip.item.description)
        assertEquals(1, afterSkip.item.quantity)
        assertEquals(setOf("Tools", "Power"), afterSkip.labels.map { it.name }.toSet())

        // Re-import modified row with UPDATE merges updated fields and preserves ID.
        val previewUpdate = coordinator.previewCsv(updatedCsv.byteInputStream(Charsets.UTF_8))
        val reportUpdate = coordinator.commit(previewUpdate.importToken, ConflictMode.UPDATE)
        assertEquals(0, reportUpdate.itemsCreated)
        assertEquals(1, reportUpdate.itemsUpdated)
        assertEquals(0, reportUpdate.itemsSkipped)

        val afterUpdate = repository.listItems().single()
        assertEquals(storedItem.item.id, afterUpdate.item.id)
        assertEquals("Updated description", afterUpdate.item.description)
        assertEquals("Updated note", afterUpdate.item.notes)
        assertEquals(3, afterUpdate.item.quantity)
        assertEquals(19999L, afterUpdate.item.purchasePriceCents)
        assertEquals(mapOf("HB.custom_color" to "Red"), afterUpdate.item.customFields)
        assertEquals(setOf("Tools", "Power", "Heavy"), afterUpdate.labels.map { it.name }.toSet())
    }

    @Test
    fun `commit Homebox ZIP backup containing sqlite db and attachment file imports items, nested locations, labels, and deduplicated media blob`() = runTest {
        val dbFile = tempFolder.newFile("homebox.db")
        createSampleHomeboxDb(dbFile)
        val sharedBytes = "fake-jpeg-bytes-shared-between-items".toByteArray(Charsets.UTF_8)

        val zipBytes = buildZip(
            mapOf(
                "homebox.db" to dbFile.readBytes(),
                "attachments/item-1/photo1.jpg" to sharedBytes,
                "attachments/item-2/photo2.jpg" to sharedBytes,
            ),
        )

        val preview = coordinator.previewZip(ByteArrayInputStream(zipBytes))
        assertEquals(ImportFormat.HOMEBOX_SQLITE_BACKUP, preview.format)
        assertEquals(2, preview.locationsToCreate)
        assertEquals(2, preview.labelsToCreate)
        assertEquals(2, preview.itemsToCreate)
        assertEquals(0, preview.itemsExisting)
        assertEquals(2, preview.attachmentsToImport)
        assertTrue(preview.warnings.isEmpty())

        val report = coordinator.commit(preview.importToken, ConflictMode.SKIP)
        assertEquals(2, report.locationsCreated)
        assertEquals(2, report.labelsCreated)
        assertEquals(2, report.itemsCreated)
        assertEquals(2, report.attachmentsImported)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())

        val locations = repository.listLocations()
        val parent = locations.single { it.homeboxId == "loc-root" }
        val child = locations.single { it.homeboxId == "loc-child" }
        assertEquals(parent.id, child.parentId)

        val drill = repository.findItemByHomeboxId("item-1")
        assertNotNull(drill)
        val drillDetail = repository.getItemDetail(drill!!.id)!!
        assertEquals(child.id, drillDetail.location?.id)
        assertEquals(setOf("Tools", "Warranty"), drillDetail.labels.map { it.name }.toSet())
        assertEquals(mapOf("voltage" to "18V", "insured" to "true"), drillDetail.item.customFields)
        assertEquals(1, drillDetail.attachments.size)
        assertTrue(drillDetail.attachments.single().isPrimary)
        assertEquals(AttachmentKind.PHOTO, drillDetail.attachments.single().kind)

        val saw = repository.findItemByHomeboxId("item-2")!!
        val sawDetail = repository.getItemDetail(saw.id)!!
        assertEquals(1, sawDetail.attachments.size)

        // Both attachments deduplicate to the same SHA-256 blob file on disk.
        val sha1 = drillDetail.attachments.single().sha256
        val sha2 = sawDetail.attachments.single().sha256
        assertEquals(sha1, sha2)
        assertTrue(blobStore.fileFor(sha1).exists())
        assertEquals(sharedBytes.size.toLong(), blobStore.fileFor(sha1).length())
        assertEquals(listOf(sha1), thumbCalls.distinct())

        // Re-importing same ZIP with UPDATE does not duplicate attachments.
        val preview2 = coordinator.previewZip(ByteArrayInputStream(zipBytes))
        assertEquals(0, preview2.itemsToCreate)
        assertEquals(2, preview2.itemsExisting)
        val report2 = coordinator.commit(preview2.importToken, ConflictMode.UPDATE)
        assertEquals(2, report2.itemsUpdated)
        assertEquals(0, report2.attachmentsImported)
        assertEquals(1, repository.listAttachmentsForItem(drill.id).size)
    }

    @Test
    fun `previewDirectory handles soft-deleted location homeboxId collision gracefully`() = runTest {
        val deletedLoc = repository.upsertLocation(
            Location(
                id = "old-loc-id",
                name = "Deleted Home",
                homeboxId = "loc-root",
                createdAt = now,
                updatedAt = now,
            ),
        )
        repository.deleteLocation(deletedLoc.id)

        val backupDir = tempFolder.newFolder("hb-backup")
        createSampleHomeboxDb(File(backupDir, "homebox.db"))
        val photoFile = File(backupDir, "attachments/item-1/photo1.jpg")
        photoFile.parentFile?.mkdirs()
        photoFile.writeBytes("img-1".toByteArray())
        val photoFile2 = File(backupDir, "attachments/item-2/photo2.jpg")
        photoFile2.parentFile?.mkdirs()
        photoFile2.writeBytes("img-2".toByteArray())

        val preview = coordinator.previewDirectory(backupDir)
        val report = coordinator.commit(preview.importToken, ConflictMode.SKIP)

        assertEquals(2, report.locationsCreated)
        assertEquals(2, report.itemsCreated)
        assertTrue(report.errors.any { it.message.contains("loc-root") })
        // Original caller directory must remain untouched after commit cleanup.
        assertTrue(File(backupDir, "homebox.db").exists())

        // Re-importing after a tombstoned homeboxId collision must reuse the active location instead of duplicating it.
        val preview2 = coordinator.previewDirectory(backupDir)
        assertEquals(0, preview2.locationsToCreate)
        val report2 = coordinator.commit(preview2.importToken, ConflictMode.UPDATE)
        assertEquals(0, report2.locationsCreated)
        assertEquals(2, repository.listLocations().size)
        assertEquals(1, repository.listLocations().count { it.name == "Home" && it.parentId == null })
    }

    @Test
    fun `previewZip rejects zip slip entry escaping temp directory`() = runTest {
        val maliciousZip = buildZip(
            mapOf("../escape.txt" to "pwned".toByteArray()),
        )

        var threw = false
        try {
            coordinator.previewZip(ByteArrayInputStream(maliciousZip))
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException for Zip Slip entry", threw)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `commit rejects invalid stagedToken preventing path traversal`() = runTest {
        var threw = false
        try {
            coordinator.commit("../outside", ConflictMode.SKIP)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException for invalid stagedToken", threw)
    }

    @Test
    fun `previewZip supports CSV-only zip backup`() = runTest {
        val csv = "name,location\nKettle,Kitchen\n"
        val zipBytes = buildZip(mapOf("export.csv" to csv.toByteArray(Charsets.UTF_8)))

        val preview = coordinator.previewZip(ByteArrayInputStream(zipBytes))
        assertEquals(ImportFormat.HOMEBOX_CSV, preview.format)
        assertEquals(1, preview.itemsToCreate)
        assertEquals(1, preview.locationsToCreate)

        val report = coordinator.commit(preview.importToken, ConflictMode.SKIP)
        assertEquals(1, report.itemsCreated)
        assertEquals(1, report.locationsCreated)
    }

    @Test
    fun `HomeboxSqliteReader tolerates missing optional tables and columns`() {
        val dbFile = tempFolder.newFile("minimal.db")
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE TABLE items (id TEXT PRIMARY KEY, name TEXT)")
                stmt.execute("INSERT INTO items (id, name) VALUES ('i-1', 'Minimal Item')")
            }
        }

        val data = JdbcSqliteQueryRunner(dbFile).use { runner ->
            HomeboxSqliteReader().read(runner)
        }

        assertTrue(data.locations.isEmpty())
        assertTrue(data.labels.isEmpty())
        assertTrue(data.attachments.isEmpty())
        assertEquals(1, data.items.size)
        assertEquals("Minimal Item", data.items.single().name)
        assertEquals("i-1", data.items.single().homeboxId)
    }

    @Test
    fun `AndroidSqliteQueryRunner reads Homebox SQLite database read-only`() {
        val dbFile = tempFolder.newFile("android-runner.db")
        createSampleHomeboxDb(dbFile)

        val data = AndroidSqliteQueryRunner(dbFile).use { runner ->
            HomeboxSqliteReader().read(runner)
        }

        assertEquals(2, data.locations.size)
        assertEquals(2, data.labels.size)
        assertEquals(2, data.items.size)
        assertEquals(2, data.attachments.size)
        val drill = data.items.single { it.homeboxId == "item-1" }
        assertEquals(19995L, drill.purchasePriceCents)
        assertEquals(mapOf("voltage" to "18V", "insured" to "true"), drill.customFields)
    }

    @Test
    fun `commit CSV UPDATE without currency column preserves existing EUR currency`() = runTest {
        val initialCsv = """
            HB.name,HB.location,HB.asset_id,HB.currency,HB.notes
            Espresso Machine,Kitchen,K-1,EUR,Original note
        """.trimIndent()
        val p1 = coordinator.previewCsv(initialCsv.byteInputStream(Charsets.UTF_8))
        coordinator.commit(p1.importToken, ConflictMode.SKIP)
        assertEquals("EUR", repository.listItems().single().item.currency)

        val updateCsv = """
            HB.name,HB.location,HB.asset_id,HB.notes
            Espresso Machine,Kitchen,K-1,Updated note
        """.trimIndent()
        val p2 = coordinator.previewCsv(updateCsv.byteInputStream(Charsets.UTF_8))
        val r2 = coordinator.commit(p2.importToken, ConflictMode.UPDATE)
        assertEquals(1, r2.itemsUpdated)

        val updated = repository.listItems().single().item
        assertEquals("EUR", updated.currency)
        assertEquals("Updated note", updated.notes)
    }

    @Test
    fun `HomeboxSqliteReader dispatches item_fields on type when boolean_value defaults to zero`() {
        val dbFile = tempFolder.newFile("typed-fields.db")
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE TABLE items (id TEXT PRIMARY KEY, name TEXT)")
                stmt.execute(
                    """
                    CREATE TABLE item_fields (
                        item_id TEXT,
                        name TEXT,
                        type TEXT,
                        text_value TEXT,
                        number_value REAL,
                        boolean_value INTEGER DEFAULT 0,
                        time_value TEXT
                    )
                    """.trimIndent(),
                )
                stmt.execute("INSERT INTO items VALUES ('i-1', 'Boiler')")
                stmt.execute("INSERT INTO item_fields (item_id, name, type, number_value, boolean_value) VALUES ('i-1', 'pressure_bar', 'number', 2.5, 0)")
                stmt.execute("INSERT INTO item_fields (item_id, name, type, time_value, boolean_value) VALUES ('i-1', 'inspected_at', 'time', '2025-06-01T10:00:00Z', 0)")
                stmt.execute("INSERT INTO item_fields (item_id, name, type, text_value, boolean_value) VALUES ('i-1', 'vendor', 'text', 'Acme', 0)")
                stmt.execute("INSERT INTO item_fields (item_id, name, type, boolean_value) VALUES ('i-1', 'active', 'boolean', 0)")
            }
        }

        val data = JdbcSqliteQueryRunner(dbFile).use { runner ->
            HomeboxSqliteReader().read(runner)
        }

        assertEquals(
            mapOf(
                "pressure_bar" to "2.5",
                "inspected_at" to "2025-06-01T10:00:00Z",
                "vendor" to "Acme",
                "active" to "false",
            ),
            data.items.single().customFields,
        )
    }

    @Test
    fun `previewZip rejects archive exceeding max uncompressed bytes and cleans up temp files`() = runTest {
        val limitedCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = object : ThumbnailGenerator {
                override suspend fun generate(
                    sourceFile: File,
                    thumbOutputFile: File,
                    kind: AttachmentKind,
                    mimeType: String,
                ): MediaMetadata = MediaMetadata()
            },
            tempDir = stagingDir,
            sqliteRunnerFactory = { file -> JdbcSqliteQueryRunner(file) },
            maxZipUncompressedBytes = 64L,
            maxZipEntries = 10,
        )
        val zipBytes = buildZip(
            mapOf("export.csv" to ("name,description\nItem," + "x".repeat(200)).toByteArray(Charsets.UTF_8)),
        )

        var threw = false
        try {
            limitedCoordinator.previewZip(ByteArrayInputStream(zipBytes))
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException for oversized ZIP", threw)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `previewZip rejects archive exceeding max entry count and cleans up temp files`() = runTest {
        val limitedCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = object : ThumbnailGenerator {
                override suspend fun generate(
                    sourceFile: File,
                    thumbOutputFile: File,
                    kind: AttachmentKind,
                    mimeType: String,
                ): MediaMetadata = MediaMetadata()
            },
            tempDir = stagingDir,
            sqliteRunnerFactory = { file -> JdbcSqliteQueryRunner(file) },
            maxZipUncompressedBytes = 1024L * 1024L,
            maxZipEntries = 2,
        )
        val zipBytes = buildZip(
            mapOf(
                "a.txt" to "1".toByteArray(),
                "b.txt" to "2".toByteArray(),
                "c.txt" to "3".toByteArray(),
            ),
        )

        var threw = false
        try {
            limitedCoordinator.previewZip(ByteArrayInputStream(zipBytes))
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException for too many ZIP entries", threw)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `previewCsv rejects csv exceeding max size and cleans up temp files`() = runTest {
        val limitedCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = object : ThumbnailGenerator {
                override suspend fun generate(
                    sourceFile: File,
                    thumbOutputFile: File,
                    kind: AttachmentKind,
                    mimeType: String,
                ): MediaMetadata = MediaMetadata()
            },
            tempDir = stagingDir,
            sqliteRunnerFactory = { file -> JdbcSqliteQueryRunner(file) },
            maxZipUncompressedBytes = 32L,
            maxZipEntries = 10,
        )
        val oversizedCsv = "HB.name,HB.description\nItem," + "x".repeat(100)

        var threw = false
        try {
            limitedCoordinator.previewCsv(oversizedCsv.byteInputStream(Charsets.UTF_8))
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException for oversized CSV", threw)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `discard removes staged directory and ignores already-discarded token`() = runTest {
        val csv = "HB.name,HB.location\nDrill,Garage\n"
        val preview = coordinator.previewCsv(csv.byteInputStream(Charsets.UTF_8))
        val stagedDir = File(stagingDir, preview.importToken)
        assertTrue(stagedDir.isDirectory)

        coordinator.discard(preview.importToken)
        assertTrue(!stagedDir.exists())

        // Idempotent when called again.
        coordinator.discard(preview.importToken)
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    /** The layout Homebox writes since version 0.26: one JSON file per table, blobs named after the attachment id. */
    private fun homeboxExport(schemaVersion: Int = 1) = linkedMapOf(
        "entity_types.json" to """[{"id":"t-loc","name":"Location","is_location":true},{"id":"t-item","name":"Item","is_location":false}]""",
        "tags.json" to """[{"id":"tag-1","name":"Tools","description":null,"color":"#ff5722"}]""",
        "entities.json" to """[
            {"id":"e-bit","name":"Drill Bit","entity_type_entities":"t-item","entity_children":"e-drill","entity_location_entities":null,"asset_id":0,"quantity":2.5,"purchase_price":0,"purchase_date":"0001-01-01T00:00:00Z","archived":false},
            {"id":"e-saw","name":"Saw","entity_type_entities":"t-item","entity_children":"e-drill","entity_location_entities":"e-home","asset_id":0,"quantity":1,"archived":true},
            {"id":"e-garage","name":"Garage","entity_type_entities":"t-loc","entity_children":"e-home"},
            {"id":"e-home","name":"Home","description":"House","entity_type_entities":"t-loc","entity_children":null},
            {"id":"e-drill","name":"Hammer Drill","description":null,"entity_type_entities":"t-item","entity_children":"e-garage","asset_id":1042,"quantity":1,"manufacturer":"Makita","purchase_price":199.95,"purchase_date":"2024-01-10T00:00:00Z","warranty_expires":null,"archived":false}
        ]""",
        "entity_fields.json" to """[{"id":"f-1","name":"voltage","type":"text","text_value":"18V","boolean_value":false,"time_value":"0001-01-01T00:00:00Z","entity_fields":"e-drill"}]""",
        "maintenance_entries.json" to """[{"id":"m-1","name":"Oil","entity_id":"e-drill"}]""",
        "attachments.json" to """[
            {"id":"a-1","type":"photo","primary":true,"title":"drill.jpg","path":"group/documents/0badcafe","mime_type":"image/jpeg","attachment_thumbnail":"a-2","entity_attachments":"e-drill"},
            {"id":"a-2","type":"thumbnail","primary":false,"title":"thumb","path":"group/documents/feedface","mime_type":"image/webp","entity_attachments":null}
        ]""",
        "tag_entities.json" to """[{"tag_id":"tag-1","entity_id":"e-drill"}]""",
        "notifiers.json" to "[]",
        "attachments/a-1" to "photo",
        "attachments/a-2" to "thumb",
        "manifest.json" to """{"schemaVersion":$schemaVersion,"counts":{}}""",
    ).mapValues { it.value.toByteArray() }

    @Test
    fun `Homebox JSON export imports locations, tags, items, fields and attachments`() = runTest {
        val preview = coordinator.previewZip(ByteArrayInputStream(buildZip(homeboxExport())))
        assertEquals(ImportFormat.HOMEBOX_EXPORT, preview.format)
        assertEquals(2, preview.locationsToCreate)
        assertEquals(1, preview.labelsToCreate)
        assertEquals(3, preview.itemsToCreate)
        assertEquals(1, preview.attachmentsToImport)
        assertEquals(listOf("entities.quantity", "maintenance_entries"), preview.warnings.map { it.field }.sortedBy { it })

        val report = coordinator.commit(preview.importToken, ConflictMode.SKIP)
        assertEquals(ImportFormat.HOMEBOX_EXPORT, report.format)
        assertEquals(1, report.attachmentsImported)

        val home = repository.listLocations().single { it.name == "Home" }
        val garage = repository.listLocations().single { it.name == "Garage" }
        assertEquals(home.id, garage.parentId)
        val drill = repository.getItemDetail(repository.findItemByHomeboxId("e-drill")!!.id)!!
        assertEquals(garage.id, drill.location?.id)
        assertEquals("001-042", drill.item.assetId)
        assertEquals(19995L, drill.item.purchasePriceCents)
        assertEquals("2024-01-10", drill.item.purchaseDate)
        assertEquals(mapOf("voltage" to "18V"), drill.item.customFields)
        assertEquals(listOf("Tools"), drill.labels.map { it.name })
        assertEquals("drill.jpg", drill.attachments.single().originalFilename)
        assertTrue(drill.attachments.single().isPrimary)
        // An item inside another item is where that item is, unless it has a place of its own.
        val bit = repository.getItemDetail(repository.findItemByHomeboxId("e-bit")!!.id)!!
        assertEquals(garage.id, bit.location?.id)
        assertEquals(null, bit.item.assetId)
        assertEquals(null, bit.item.purchaseDate)
        assertEquals(3, bit.item.quantity)
        val saw = repository.getItemDetail(repository.findItemByHomeboxId("e-saw")!!.id)!!
        assertEquals(home.id, saw.location?.id)
        assertTrue(saw.item.archived)

        val again = coordinator.previewZip(ByteArrayInputStream(buildZip(homeboxExport())))
        assertEquals(0, again.itemsToCreate)
        assertEquals(3, again.itemsExisting)
    }

    @Test
    fun `photos that Homebox did not type are recognised by content and keep their order`() = runTest {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        // Homebox gave every attachment from before June 2025 this type, and its paths have no extension.
        fun row(id: String, created: String) =
            """{"id":"$id","type":"photo","primary":false,"title":"Front","path":"group/documents/$id","mime_type":"application/octet-stream","created_at":"$created","entity_attachments":"e-drill"}"""
        val export = homeboxExport() + mapOf(
            "attachments.json" to "[${row("a-late", "2024-03-01T00:00:00Z")},${row("a-first", "2024-01-01T00:00:00Z")},${row("a-mid", "2024-02-01T00:00:00Z")}]".toByteArray(),
            "attachments/a-late" to jpeg + 3, "attachments/a-first" to jpeg + 1, "attachments/a-mid" to jpeg + 2,
        )
        val preview = coordinator.previewZip(ByteArrayInputStream(buildZip(export)))
        coordinator.commit(preview.importToken, ConflictMode.SKIP)

        val photos = repository.getItemDetail(repository.findItemByHomeboxId("e-drill")!!.id)!!.attachments
        assertEquals(List(3) { AttachmentKind.PHOTO to "image/jpeg" }, photos.map { it.kind to it.mimeType })
        assertEquals(listOf<Byte>(1, 2, 3), photos.map { blobStore.fileFor(it.sha256).readBytes().last() })
    }

    @Test
    fun `Homebox JSON export with a newer layout or broken JSON is refused with a reason`() = runTest {
        val newer = runCatching { coordinator.previewZip(ByteArrayInputStream(buildZip(homeboxExport(schemaVersion = 2)))) }
        assertTrue(newer.exceptionOrNull().toString(), newer.exceptionOrNull()!!.message!!.contains("newer Homebox"))
        val broken = homeboxExport() + ("entities.json" to "[{".toByteArray())
        val failure = runCatching { coordinator.previewZip(ByteArrayInputStream(buildZip(broken))) }.exceptionOrNull()
        assertTrue(failure.toString(), failure is IllegalArgumentException && failure.message!!.contains("entities.json"))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an incomplete ZIP is refused with a reason`() = runTest {
        val zip = buildZip(mapOf("homebox.db" to kotlin.random.Random(1).nextBytes(100_000)))
        val failure = runCatching { coordinator.previewZip(ByteArrayInputStream(zip.copyOf(50_000))) }.exceptionOrNull()
        assertTrue(failure.toString(), failure is IllegalArgumentException && failure.message!!.contains("damaged or incomplete"))
    }

    private fun readSql(vararg statements: String): HomeboxBackupData {
        val dbFile = tempFolder.newFile()
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
        }
        return JdbcSqliteQueryRunner(dbFile).use { HomeboxSqliteReader().read(it) }
    }

    @Test
    fun `SQLite database of a current Homebox version is read`() {
        val data = readSql(
            "CREATE TABLE entity_types (id TEXT, is_location BOOLEAN)",
            "INSERT INTO entity_types VALUES ('t-loc', 1), ('t-item', 0)",
            "CREATE TABLE entities (id TEXT, name TEXT, entity_type_entities TEXT, entity_children TEXT, purchase_date DATETIME)",
            "INSERT INTO entities VALUES ('e-home', 'Home', 't-loc', NULL, NULL), ('e-1', 'Drill', 't-item', 'e-home', '2024-01-10 00:00:00+00:00')",
            "CREATE TABLE tags (id TEXT, name TEXT)",
            "INSERT INTO tags VALUES ('tag-1', 'Tools')",
            "CREATE TABLE tag_entities (tag_id TEXT, entity_id TEXT)",
            "INSERT INTO tag_entities VALUES ('tag-1', 'e-1')",
        )
        assertEquals(listOf("Home"), data.locations.map { it.name })
        val drill = data.items.single()
        assertEquals("e-home", drill.locationHomeboxId)
        assertEquals("2024-01-10", drill.purchaseDate)
        assertEquals(listOf("tag-1"), drill.labelHomeboxIds)
    }

    @Test
    fun `SQLite database of an older Homebox version keeps locations, labels, fields and attachments`() {
        val data = readSql(
            "CREATE TABLE locations (id TEXT, name TEXT, location_children TEXT)",
            "INSERT INTO locations VALUES ('l-1', 'Home', NULL), ('l-2', 'Garage', 'l-1')",
            "CREATE TABLE labels (id TEXT, name TEXT)",
            "INSERT INTO labels VALUES ('lbl-1', 'Tools')",
            "CREATE TABLE items (id TEXT, name TEXT, location_items TEXT, item_children TEXT)",
            "INSERT INTO items VALUES ('i-1', 'Drill', 'l-2', NULL), ('i-2', 'Bit', NULL, 'i-1')",
            "CREATE TABLE label_items (label_id TEXT, item_id TEXT)",
            "INSERT INTO label_items VALUES ('lbl-1', 'i-1')",
            "CREATE TABLE item_fields (name TEXT, type TEXT, text_value TEXT, item_fields TEXT)",
            "INSERT INTO item_fields VALUES ('voltage', 'text', '18V', 'i-1')",
            "CREATE TABLE attachments (id TEXT, path TEXT, item_attachments TEXT)",
            "INSERT INTO attachments VALUES ('a-1', 'group/documents/x', 'i-1')",
        )
        assertEquals("l-1", data.locations.single { it.name == "Garage" }.parentHomeboxId)
        assertEquals(listOf("l-2", "l-2"), data.items.map { it.locationHomeboxId })
        assertEquals(listOf("lbl-1"), data.items.first().labelHomeboxIds)
        assertEquals(mapOf("voltage" to "18V"), data.items.first().customFields)
        assertEquals("i-1", data.attachments.single().itemHomeboxId)
    }

    private fun createSampleHomeboxDb(dbFile: File) {
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    "CREATE TABLE locations (id TEXT PRIMARY KEY, name TEXT, description TEXT, parent_id TEXT)",
                )
                stmt.execute(
                    "CREATE TABLE labels (id TEXT PRIMARY KEY, name TEXT, description TEXT, color TEXT)",
                )
                stmt.execute(
                    """
                    CREATE TABLE items (
                        id TEXT PRIMARY KEY,
                        name TEXT,
                        description TEXT,
                        location_id TEXT,
                        asset_id INTEGER,
                        quantity INTEGER,
                        manufacturer TEXT,
                        model_number TEXT,
                        serial_number TEXT,
                        purchase_price REAL,
                        purchase_from TEXT,
                        purchase_time TEXT,
                        warranty_expires TEXT,
                        notes TEXT,
                        archived INTEGER
                    )
                    """.trimIndent(),
                )
                stmt.execute("CREATE TABLE items_labels (item_id TEXT, label_id TEXT)")
                stmt.execute(
                    "CREATE TABLE attachments (id TEXT PRIMARY KEY, item_id TEXT, path TEXT, title TEXT, mime_type TEXT, `primary` INTEGER)",
                )
                stmt.execute(
                    "CREATE TABLE item_fields (item_id TEXT, name TEXT, text_value TEXT, number_value REAL, boolean_value INTEGER, time_value TEXT)",
                )

                // Deliberately insert child location before parent to verify topological ordering.
                stmt.execute(
                    "INSERT INTO locations VALUES ('loc-child', 'Garage', 'Main garage', 'loc-root')",
                )
                stmt.execute(
                    "INSERT INTO locations VALUES ('loc-root', 'Home', 'House', NULL)",
                )
                stmt.execute(
                    "INSERT INTO labels VALUES ('lbl-1', 'Tools', 'Hand tools', '#ff5722')",
                )
                stmt.execute(
                    "INSERT INTO labels VALUES ('lbl-2', 'Warranty', 'Covered', '009688')",
                )
                stmt.execute(
                    """
                    INSERT INTO items VALUES (
                        'item-1', 'Hammer Drill', '18V drill', 'loc-child', 101, 2,
                        'Makita', 'XPH14', 'SN-1', 199.95, 'Store', '2024-01-10',
                        '2027-01-10', 'Case included', 0
                    )
                    """.trimIndent(),
                )
                stmt.execute(
                    """
                    INSERT INTO items VALUES (
                        'item-2', 'Circular Saw', 'Corded', 'loc-child', 102, 1,
                        'DeWalt', 'DWE575', 'SN-2', 129.0, 'Store', '2024-02-01',
                        NULL, '', 0
                    )
                    """.trimIndent(),
                )
                stmt.execute("INSERT INTO items_labels VALUES ('item-1', 'lbl-1')")
                stmt.execute("INSERT INTO items_labels VALUES ('item-1', 'lbl-2')")
                stmt.execute("INSERT INTO items_labels VALUES ('item-2', 'lbl-1')")
                stmt.execute(
                    "INSERT INTO attachments VALUES ('att-1', 'item-1', 'attachments/item-1/photo1.jpg', 'Front', 'image/jpeg', 1)",
                )
                stmt.execute(
                    "INSERT INTO attachments VALUES ('att-2', 'item-2', 'attachments/item-2/photo2.jpg', 'Side', '', 0)",
                )
                stmt.execute(
                    "INSERT INTO item_fields VALUES ('item-1', 'voltage', '18V', NULL, NULL, NULL)",
                )
                stmt.execute(
                    "INSERT INTO item_fields VALUES ('item-1', 'insured', NULL, NULL, 1, NULL)",
                )
            }
        }
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

private class JdbcSqliteQueryRunner(dbFile: File) : SqliteQueryRunner {
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")

    override fun query(sql: String, args: List<String>): List<Map<String, Any?>> {
        connection.prepareStatement(sql).use { stmt ->
            args.forEachIndexed { index, value ->
                stmt.setString(index + 1, value)
            }
            stmt.executeQuery().use { rs ->
                val meta = rs.metaData
                val columnNames = (1..meta.columnCount).map { meta.getColumnLabel(it).lowercase() }
                val rows = mutableListOf<Map<String, Any?>>()
                while (rs.next()) {
                    val row = LinkedHashMap<String, Any?>(columnNames.size)
                    for ((i, name) in columnNames.withIndex()) {
                        row[name] = rs.getObject(i + 1)
                    }
                    rows.add(row)
                }
                return rows
            }
        }
    }

    override fun close() {
        connection.close()
    }
}
