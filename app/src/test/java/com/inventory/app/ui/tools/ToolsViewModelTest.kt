package com.inventory.app.ui.tools

import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.ImportFormat
import com.inventory.app.model.Item
import com.inventory.app.model.Location
import com.inventory.app.ui.FakeInventoryRepository
import com.inventory.app.ui.FakeMediaBlobStore
import com.inventory.app.ui.FakeThumbnailGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ToolsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeInventoryRepository
    private lateinit var blobStore: FakeMediaBlobStore
    private lateinit var thumbnailGenerator: FakeThumbnailGenerator
    private lateinit var importCoordinator: HomeboxImportCoordinator
    private var nextId = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeInventoryRepository()
        blobStore = FakeMediaBlobStore(tempFolder.newFolder("media"))
        thumbnailGenerator = FakeThumbnailGenerator()
        importCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = thumbnailGenerator,
            tempDir = tempFolder.newFolder("imports"),
            clock = { 5_000L },
            idGenerator = { "imp-${++nextId}" },
        )
        nextId = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ToolsViewModel = ToolsViewModel(
        repository = repository,
        blobStore = blobStore,
        importCoordinator = importCoordinator,
        ioDispatcher = testDispatcher,
        clock = { 9_000L },
        idGenerator = { "lbl-${++nextId}" },
    )

    @Test
    fun storageStats_loadsCountsAndDiskUsageAndRefreshes() = runTest(testDispatcher) {
        repository.upsertLocation(Location(id = "loc-1", name = "Garage", createdAt = 1L, updatedAt = 1L))
        repository.upsertItem(Item(id = "item-1", locationId = "loc-1", name = "Drill", createdAt = 1L, updatedAt = 1L))
        repository.upsertAttachment(
            Attachment(
                id = "att-1",
                itemId = "item-1",
                sha256 = "abc",
                originalFilename = "drill.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 2048L,
                kind = AttachmentKind.PHOTO,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        blobStore.mediaBytes = 2_048L
        blobStore.availableStorageBytesValue = 512L * 1024 * 1024

        val vm = createViewModel()
        advanceUntilIdle()

        val stats = vm.uiState.value.storageStats
        assertNotNull(stats)
        assertFalse(vm.uiState.value.storageLoading)
        assertEquals(1, stats!!.itemCount)
        assertEquals(1, stats.locationCount)
        assertEquals(0, stats.labelCount)
        assertEquals(1, stats.attachmentCount)
        assertEquals(2_048L, stats.mediaBytes)
        assertEquals(512L * 1024 * 1024, stats.availableStorageBytes)

        repository.upsertItem(Item(id = "item-2", locationId = "loc-1", name = "Saw", createdAt = 2L, updatedAt = 2L))
        blobStore.mediaBytes = 4_096L
        vm.refreshStorageStats()
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.storageStats?.itemCount)
        assertEquals(4_096L, vm.uiState.value.storageStats?.mediaBytes)
    }

    @Test
    fun labelCrud_validatesNameAndHexNormalizesAndDeletes() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.createLabel("   ", "#FF0000").isFailure)
        assertTrue(vm.createLabel("Tools", "not-a-hex").isFailure)
        assertTrue(vm.createLabel("Tools", "#12345").isFailure)

        val created = vm.createLabel("  Power Tools  ", "#0fa", "Cordless gear").getOrThrow()
        advanceUntilIdle()
        assertEquals("Power Tools", created.name)
        assertEquals("#00FFAA", created.colorHex)
        assertEquals("Cordless gear", created.description)
        assertEquals(1, vm.uiState.value.labels.size)

        val updated = vm.updateLabel(created.id, "Shop Tools", "#1e88e5", "Updated desc").getOrThrow()
        advanceUntilIdle()
        assertEquals("Shop Tools", updated.name)
        assertEquals("#1E88E5", updated.colorHex)
        assertEquals("Updated desc", updated.description)

        val deleted = vm.deleteLabel(created.id)
        assertTrue(deleted.isSuccess)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.labels.isEmpty())
    }

    @Test
    fun importWizard_csvTransitionsIdleToPreviewReadyToImportingToCompleted() = runTest(testDispatcher) {
        val csv = """
            HB.location,HB.name,HB.labels,HB.quantity
            Garage/Bench,Impact Driver,Tools|Cordless,2
            Garage/Bench,Socket Set,Tools,1
        """.trimIndent()

        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(ImportWizardState.Idle, vm.uiState.value.importState)

        val previewJob = vm.previewCsv("homebox.csv") { ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)) }
        assertEquals(ImportWizardState.LoadingPreview("homebox.csv"), vm.uiState.value.importState)

        previewJob!!.join()
        advanceUntilIdle()
        val previewState = vm.uiState.value.importState as ImportWizardState.PreviewReady
        assertEquals("homebox.csv", previewState.sourceLabel)
        assertEquals(ImportFormat.HOMEBOX_CSV, previewState.preview.format)
        assertEquals(2, previewState.preview.locationsToCreate)
        assertEquals(2, previewState.preview.labelsToCreate)
        assertEquals(2, previewState.preview.itemsToCreate)
        assertEquals(0, previewState.preview.itemsExisting)
        assertEquals(ConflictMode.SKIP, previewState.conflictMode)

        vm.setConflictMode(ConflictMode.UPDATE)
        assertEquals(
            ConflictMode.UPDATE,
            (vm.uiState.value.importState as ImportWizardState.PreviewReady).conflictMode,
        )

        val commitJob = vm.commitImport()
        assertEquals(
            ImportWizardState.Importing("homebox.csv", ConflictMode.UPDATE),
            vm.uiState.value.importState,
        )

        commitJob!!.join()
        advanceUntilIdle()
        val completed = vm.uiState.value.importState as ImportWizardState.Completed
        assertEquals(2, completed.report.itemsCreated)
        assertEquals(2, completed.report.locationsCreated)
        assertEquals(2, completed.report.labelsCreated)
        assertEquals(ConflictMode.UPDATE, completed.report.conflictMode)
        assertEquals(2, vm.uiState.value.storageStats?.itemCount)

        vm.resetImport()
        assertEquals(ImportWizardState.Idle, vm.uiState.value.importState)
    }

    @Test
    fun importWizard_zipAndDirectoryPreviewAndSkipConflictMode() = runTest(testDispatcher) {
        val initialCsv = """
            HB.location,HB.name,HB.quantity
            Office,Desk Lamp,1
        """.trimIndent()
        val zipBytes = createZipBytes("export.csv" to initialCsv.toByteArray(Charsets.UTF_8))

        val vm = createViewModel()
        advanceUntilIdle()

        vm.previewZip("backup.zip") { ByteArrayInputStream(zipBytes) }!!.join()
        advanceUntilIdle()
        val zipPreview = vm.uiState.value.importState as ImportWizardState.PreviewReady
        assertEquals(1, zipPreview.preview.itemsToCreate)
        vm.commitImport()!!.join()
        advanceUntilIdle()
        assertEquals(1, (vm.uiState.value.importState as ImportWizardState.Completed).report.itemsCreated)

        val dir = tempFolder.newFolder("backup-dir")
        val updatedCsv = """
            HB.location,HB.name,HB.quantity
            Office,Desk Lamp,5
            Office,Monitor,2
        """.trimIndent()
        File(dir, "items.csv").writeText(updatedCsv)

        vm.resetImport()
        vm.previewDirectory("backup-dir", loadDirectory = { dir })!!.join()
        advanceUntilIdle()
        val dirPreview = vm.uiState.value.importState as ImportWizardState.PreviewReady
        assertEquals(1, dirPreview.preview.itemsExisting)
        assertEquals(1, dirPreview.preview.itemsToCreate)

        vm.commitImport()!!.join() // default SKIP
        advanceUntilIdle()
        val report = (vm.uiState.value.importState as ImportWizardState.Completed).report
        assertEquals(1, report.itemsSkipped)
        assertEquals(1, report.itemsCreated)
        assertEquals(0, report.itemsUpdated)
    }

    @Test
    fun importWizard_invalidFile_transitionsToErrorAndResetsCleanly() = runTest(testDispatcher) {
        val dir = tempFolder.newFolder("empty-dir")
        val cleanupDir = tempFolder.newFolder("temp-cleanup")
        File(cleanupDir, "marker.txt").writeText("temp")

        val vm = createViewModel()
        advanceUntilIdle()

        vm.previewDirectory("empty-dir", loadDirectory = { dir }, cleanupDir = cleanupDir)!!.join()
        advanceUntilIdle()

        val error = vm.uiState.value.importState as ImportWizardState.Error
        assertEquals("empty-dir", error.sourceLabel)
        assertTrue(error.message.isNotBlank())
        assertFalse(cleanupDir.exists())

        vm.resetImport()
        assertEquals(ImportWizardState.Idle, vm.uiState.value.importState)
        assertNull(vm.uiState.value.errorMessage)
    }

    private fun createZipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
