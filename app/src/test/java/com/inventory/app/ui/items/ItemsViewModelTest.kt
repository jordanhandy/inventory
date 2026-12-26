package com.inventory.app.ui.items

import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.model.Item
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.SearchField
import com.inventory.app.ui.FakeInventoryRepository
import com.inventory.app.ui.FakeMediaBlobStore
import com.inventory.app.ui.FakeThumbnailGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ItemsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeInventoryRepository
    private lateinit var blobStore: FakeMediaBlobStore
    private lateinit var thumbnailGenerator: FakeThumbnailGenerator
    private var nextId = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeInventoryRepository()
        blobStore = FakeMediaBlobStore(tempFolder.newFolder("media"))
        thumbnailGenerator = FakeThumbnailGenerator()
        nextId = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private var savedFields = SearchField.STANDARD

    private fun createViewModel(): ItemsViewModel = ItemsViewModel(
        repository = repository,
        blobStore = blobStore,
        thumbnailGenerator = thumbnailGenerator,
        ioDispatcher = testDispatcher,
        clock = { 5_000L },
        idGenerator = { "gen-${++nextId}" },
        loadSearchFields = { savedFields },
        saveSearchFields = { savedFields = it },
    )

    private suspend fun seedSampleData() {
        repository.upsertLocation(Location(id = "loc-garage", name = "Garage", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "loc-office", name = "Office", createdAt = 1L, updatedAt = 1L))
        repository.upsertLabel(Label(id = "lbl-power", name = "Power Tool", createdAt = 1L, updatedAt = 1L))
        repository.upsertLabel(Label(id = "lbl-cable", name = "Cable", createdAt = 1L, updatedAt = 1L))

        repository.upsertItem(
            Item(
                id = "item-drill",
                locationId = "loc-garage",
                name = "Cordless Drill",
                manufacturer = "Makita",
                modelNumber = "XFD131",
                createdAt = 1L,
                updatedAt = 1L,
            ),
            labelIds = listOf("lbl-power"),
        )
        repository.upsertItem(
            Item(
                id = "item-monitor",
                locationId = "loc-office",
                name = "Studio Monitor",
                manufacturer = "Dell",
                createdAt = 1L,
                updatedAt = 1L,
            ),
            labelIds = listOf("lbl-cable"),
        )
        repository.upsertItem(
            Item(
                id = "item-old",
                locationId = "loc-garage",
                name = "Broken Sander",
                archived = true,
                createdAt = 1L,
                updatedAt = 1L,
            ),
            labelIds = listOf("lbl-power"),
        )
    }

    @Test
    fun initialLoad_excludesArchivedItemsAndClearsLoading() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals(listOf("item-monitor", "item-drill"), state.items.map { it.item.id })
        assertEquals(2, state.locations.size)
        assertEquals(2, state.labels.size)
    }

    @Test
    fun searchQuery_filtersByMetadata() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onSearchQueryChange("Makita")
        advanceUntilIdle()

        assertEquals(listOf("item-drill"), vm.uiState.value.items.map { it.item.id })
    }

    @Test
    fun searchFields_areLoadedSavedAndKeptWhenFiltersAreCleared() = runTest(testDispatcher) {
        seedSampleData()
        savedFields = setOf(SearchField.NOTES)
        val vm = createViewModel()
        vm.onSearchQueryChange("Makita")
        advanceUntilIdle()
        assertEquals(setOf(SearchField.NOTES), vm.uiState.value.searchFields)
        assertTrue(vm.uiState.value.items.isEmpty())

        vm.onSearchFieldsChange(setOf(SearchField.MANUFACTURER))
        advanceUntilIdle()
        assertEquals(listOf("item-drill"), vm.uiState.value.items.map { it.item.id })
        assertEquals(setOf(SearchField.MANUFACTURER), savedFields)

        vm.clearFilters()
        vm.onSearchQueryChange("Makita")
        advanceUntilIdle()
        assertEquals(setOf(SearchField.MANUFACTURER), vm.uiState.value.searchFields)
        assertEquals(listOf("item-drill"), vm.uiState.value.items.map { it.item.id })
    }

    @Test
    fun locationAndLabelFilters_narrowAndClear() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLocationFilterChange("loc-office")
        advanceUntilIdle()
        assertEquals(listOf("item-monitor"), vm.uiState.value.items.map { it.item.id })

        vm.onLabelFilterChange("lbl-power")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.items.isEmpty())

        vm.clearFilters()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.items.size)
    }

    @Test
    fun showArchivedToggle_includesArchivedItems() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onShowArchivedChange(true)
        advanceUntilIdle()

        assertEquals(setOf("item-drill", "item-monitor", "item-old"), vm.uiState.value.items.map { it.item.id }.toSet())
    }

    @Test
    fun bulkMoveAndDelete_updateSelectedItemsAndClearSelection() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.toggleItemSelection("item-drill")
        vm.toggleItemSelection("item-monitor")
        assertTrue(vm.uiState.value.isSelectionMode)

        vm.bulkMoveLocation("loc-garage")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSelectionMode)
        assertEquals("loc-garage", repository.getItem("item-monitor")?.locationId)
        assertEquals("loc-garage", repository.getItem("item-drill")?.locationId)

        vm.toggleItemSelection("item-monitor")
        vm.bulkDelete()
        advanceUntilIdle()

        assertNull(repository.getItem("item-monitor"))
        assertEquals(listOf("item-drill"), vm.uiState.value.items.map { it.item.id })
    }

    @Test
    fun startSelection_staysOnWithoutItemsUntilCleared() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startSelection()
        assertTrue(vm.uiState.value.isSelectionMode)
        assertTrue(vm.uiState.value.selectedItemIds.isEmpty())

        vm.toggleItemSelection("item-drill")
        vm.toggleItemSelection("item-drill")
        assertTrue(vm.uiState.value.isSelectionMode)

        vm.clearSelection()
        assertFalse(vm.uiState.value.isSelectionMode)
    }

    @Test
    fun startSelection_endsAfterBulkAction() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startSelection()
        vm.toggleItemSelection("item-drill")
        vm.bulkMoveLocation("loc-office")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSelectionMode)
    }

    @Test
    fun longPressSelection_endsWithLastItem() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.toggleItemSelection("item-drill")
        assertTrue(vm.uiState.value.isSelectionMode)
        vm.toggleItemSelection("item-drill")

        assertFalse(vm.uiState.value.isSelectionMode)
    }

    @Test
    fun bulkAddRemoveLabelAndArchive_applyCorrectly() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        vm.toggleItemSelection("item-drill")
        vm.bulkAddLabel("lbl-cable")
        advanceUntilIdle()
        assertEquals(
            setOf("lbl-power", "lbl-cable"),
            repository.getItemDetail("item-drill")?.labels?.map { it.id }?.toSet(),
        )

        vm.toggleItemSelection("item-drill")
        vm.bulkRemoveLabel("lbl-power")
        advanceUntilIdle()
        assertEquals(
            setOf("lbl-cable"),
            repository.getItemDetail("item-drill")?.labels?.map { it.id }?.toSet(),
        )

        vm.toggleItemSelection("item-drill")
        vm.bulkSetArchived(true)
        advanceUntilIdle()
        assertTrue(repository.getItem("item-drill")?.archived == true)
        assertEquals(listOf("item-monitor"), vm.uiState.value.items.map { it.item.id })
    }

    @Test
    fun validationErrors_nameTheSectionsThatHoldThem() {
        assertEquals(emptySet<EditorSection>(), ItemValidationErrors().sections)
        assertEquals(emptySet<EditorSection>(), ItemValidationErrors(nameError = "Required", quantityError = "Bad").sections)
        assertEquals(setOf(EditorSection.PURCHASE), ItemValidationErrors(priceError = "Bad").sections)
        assertEquals(setOf(EditorSection.PURCHASE), ItemValidationErrors(currencyError = "Bad").sections)
        assertEquals(
            setOf(EditorSection.PURCHASE, EditorSection.NOTES),
            ItemValidationErrors(priceError = "Bad", customFieldsError = "Bad").sections,
        )
    }

    @Test
    fun saveItem_validatesRequiredNameQuantityPriceAndCustomFields() = runTest(testDispatcher) {
        val vm = createViewModel()

        val invalid = vm.saveItem(
            ItemDraft(
                name = "   ",
                quantityText = "-2",
                purchasePriceText = "12.345",
                customFields = listOf("Voltage" to "18V", "voltage" to "20V", "" to "orphan"),
            ),
        )
        assertTrue(invalid is ItemSaveResult.Invalid)
        val errors = (invalid as ItemSaveResult.Invalid).errors
        assertNotNull(errors.nameError)
        assertNotNull(errors.quantityError)
        assertNotNull(errors.priceError)
        assertNotNull(errors.customFieldsError)
    }

    @Test
    fun saveItem_createsAndUpdatesItemWithParsedCentsAndLabels() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()

        val created = vm.saveItem(
            ItemDraft(
                name = "  Laser Level  ",
                locationId = "loc-garage",
                labelIds = listOf("lbl-power"),
                assetId = "  HB-42 ",
                quantityText = "2",
                purchasePriceText = "149.99",
                currency = "eur",
                customFields = listOf("Color" to "Green", "" to ""),
            ),
        )
        assertTrue(created is ItemSaveResult.Saved)
        val savedItem = (created as ItemSaveResult.Saved).item
        assertEquals("Laser Level", savedItem.name)
        assertEquals("HB-42", savedItem.assetId)
        assertEquals(2, savedItem.quantity)
        assertEquals(14999L, savedItem.purchasePriceCents)
        assertEquals("EUR", savedItem.currency)
        assertEquals(mapOf("Color" to "Green"), savedItem.customFields)
        assertEquals(listOf("lbl-power"), repository.getItemDetail(savedItem.id)?.labels?.map { it.id })

        val updated = vm.saveItem(
            ItemDraft(
                id = savedItem.id,
                name = "Bosch Laser Level",
                quantityText = "1",
                purchasePriceText = "150",
            ),
        )
        assertTrue(updated is ItemSaveResult.Saved)
        val updatedItem = (updated as ItemSaveResult.Saved).item
        assertEquals(savedItem.id, updatedItem.id)
        assertEquals("Bosch Laser Level", updatedItem.name)
        assertEquals(15000L, updatedItem.purchasePriceCents)
    }

    @Test
    fun mediaAttachmentFlow_storesGeneratesThumbSetsPrimaryAndDeletes() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()

        val photo = vm.addAttachmentFromStream(
            itemId = "item-drill",
            originalFilename = "drill.jpg",
            mimeType = "image/jpeg",
            expectedSizeBytes = 5L,
            openInputStream = { ByteArrayInputStream(byteArrayOf(10, 20, 30, 40, 50)) },
        ).getOrThrow()

        assertEquals(AttachmentKind.PHOTO, photo.kind)
        assertEquals(1280, photo.width)
        assertEquals(720, photo.height)
        assertTrue(photo.isPrimary)
        assertEquals(AttachmentKind.PHOTO, thumbnailGenerator.lastKind)

        val video = vm.addAttachmentFromStream(
            itemId = "item-drill",
            originalFilename = "clip.mp4",
            mimeType = "video/mp4",
            expectedSizeBytes = 3L,
            openInputStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
        ).getOrThrow()

        assertEquals(AttachmentKind.VIDEO, video.kind)
        assertEquals(4_200L, video.durationMs)
        assertFalse(video.isPrimary)

        vm.setPrimaryAttachment("item-drill", video.id)
        advanceUntilIdle()
        val attachments = repository.listAttachmentsForItem("item-drill")
        assertEquals(video.id, attachments.first().id)
        assertTrue(attachments.first().isPrimary)

        vm.deleteAttachment(photo.id)
        advanceUntilIdle()
        assertEquals(listOf(video.id), repository.listAttachmentsForItem("item-drill").map { it.id })
    }

    @Test
    fun addAttachment_recognisesPhotoByContentAndKeepsTheFirstPhotoInFront() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val first = vm.addAttachmentFromStream("item-drill", "scan", "application/octet-stream") { jpeg.inputStream() }.getOrThrow()
        assertEquals(AttachmentKind.PHOTO to "image/jpeg", first.kind to first.mimeType)

        // Imported photos have no primary mark. A later photo must not push ahead of them.
        repository.upsertAttachment(first.copy(isPrimary = false))
        val second = vm.addAttachmentFromStream("item-drill", "b.jpg", "image/jpeg") { (jpeg + 1).inputStream() }.getOrThrow()
        assertFalse(second.isPrimary)
    }

    @Test
    fun addAttachment_surfacesInsufficientStorageFailure() = runTest(testDispatcher) {
        seedSampleData()
        blobStore.failNextPut = InsufficientStorageException("Disk full")
        val vm = createViewModel()

        val result = vm.addAttachmentFromStream(
            itemId = "item-drill",
            originalFilename = "big.pdf",
            mimeType = "application/pdf",
            expectedSizeBytes = 999L,
            openInputStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is InsufficientStorageException)
    }

    @Test
    fun repositoryError_surfacesErrorAndRetryRecovers() = runTest(testDispatcher) {
        seedSampleData()
        repository.failNextObserveItems = IllegalStateException("DB read error")
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("DB read error", vm.uiState.value.errorMessage)

        vm.retry()
        advanceUntilIdle()

        assertNull(vm.uiState.value.errorMessage)
        assertEquals(2, vm.uiState.value.items.size)
    }

    @Test
    fun saveItem_rejectsOversizedPriceOverflow() = runTest(testDispatcher) {
        val vm = createViewModel()

        val result = vm.saveItem(
            ItemDraft(
                name = "Spacecraft",
                quantityText = "1",
                purchasePriceText = "9999999999999999999999.99",
            ),
        )

        assertTrue(result is ItemSaveResult.Invalid)
        assertNotNull((result as ItemSaveResult.Invalid).errors.priceError)
    }

    @Test
    fun failedBulkAction_preservesLoadedItemsAndSetsStatusMessage() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        advanceUntilIdle()

        repository.failNextBulkAction = IllegalStateException("Bulk move failed")
        vm.toggleItemSelection("item-drill")
        vm.bulkMoveLocation("loc-office")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.errorMessage)
        assertEquals("Bulk move failed", state.statusMessage)
        assertEquals(2, state.items.size)
        assertFalse(state.isApplyingBulkAction)
    }

    @Test
    fun importCapturedFile_ingestsMediaSetsStatusAndDeletesTempFile() = runTest(testDispatcher) {
        seedSampleData()
        val vm = createViewModel()
        val tempCapture = File(tempFolder.newFolder("captures"), "photo_1.jpg").apply {
            writeBytes(byteArrayOf(7, 8, 9, 10))
        }

        vm.importCapturedFile(
            itemId = "item-drill",
            file = tempCapture,
            mimeType = "image/jpeg",
        )
        advanceUntilIdle()

        assertFalse(tempCapture.exists())
        assertFalse(vm.uiState.value.isImportingMedia)
        assertEquals(1, repository.listAttachmentsForItem("item-drill").size)
        assertEquals("Added photo_1.jpg", vm.uiState.value.statusMessage)
    }

    @Test
    fun importCapturedFile_deletesTempFileEvenWhenIngestFails() = runTest(testDispatcher) {
        seedSampleData()
        blobStore.failNextPut = InsufficientStorageException("No space left")
        val vm = createViewModel()
        val tempCapture = File(tempFolder.newFolder("captures2"), "photo_2.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }

        vm.importCapturedFile(
            itemId = "item-drill",
            file = tempCapture,
            mimeType = "image/jpeg",
        )
        advanceUntilIdle()

        assertFalse(tempCapture.exists())
        assertFalse(vm.uiState.value.isImportingMedia)
        assertEquals("No space left", vm.uiState.value.statusMessage)
        assertTrue(repository.listAttachmentsForItem("item-drill").isEmpty())
    }

    private fun photo(name: String) = PendingFile("test:$name", name, "image/jpeg", null)

    @Test
    fun newItem_isSavedWithItsFiles() = runTest(testDispatcher) {
        val vm = createViewModel()
        val result = vm.saveNewItem(ItemDraft(id = "new-1", name = "Lamp"), listOf(photo("a.jpg"), photo("b.jpg"))) { it.name.byteInputStream() }
        assertEquals("new-1", (result as NewItemResult.Saved).item.id)
        assertEquals(emptyList<PendingFile>(), result.failed)
        val files = repository.listAttachmentsForItem("new-1")
        assertEquals(setOf("a.jpg", "b.jpg"), files.map { it.originalFilename }.toSet())
        assertEquals("a.jpg", files.single { it.isPrimary }.originalFilename)
    }

    @Test
    fun newItem_reportsUnreadableFilesAndASecondSaveDoesNotDuplicateTheItem() = runTest(testDispatcher) {
        val vm = createViewModel()
        val draft = ItemDraft(id = "new-1", name = "Lamp")
        val bad = photo("bad.jpg")
        val first = vm.saveNewItem(draft, listOf(bad, photo("good.jpg"))) { if (it == bad) null else it.name.byteInputStream() }
        assertEquals(listOf(bad), (first as NewItemResult.Saved).failed)
        val second = vm.saveNewItem(draft, first.failed) { it.name.byteInputStream() }
        assertEquals(emptyList<PendingFile>(), (second as NewItemResult.Saved).failed)
        advanceUntilIdle()
        assertEquals(listOf("new-1"), vm.uiState.value.items.map { it.item.id })
        assertEquals(2, repository.listAttachmentsForItem("new-1").size)
    }

    @Test
    fun newItem_withoutANameSavesNothing() = runTest(testDispatcher) {
        val vm = createViewModel()
        var opened = false
        val result = vm.saveNewItem(ItemDraft(id = "new-1"), listOf(photo("a.jpg"))) { opened = true; null }
        assertTrue((result as NewItemResult.NotSaved).reason is ItemSaveResult.Invalid)
        assertFalse(opened)
        assertNull(repository.getItem("new-1"))
    }

    @Test
    fun nextDraft_keepsOnlyLocationAndLabels() {
        val draft = ItemDraft(id = "a", name = "Lamp", locationId = "loc", labelIds = listOf("l"), notes = "n", quantityText = "3")
        assertEquals(ItemDraft(id = "b", locationId = "loc", labelIds = listOf("l")), draft.next("b"))
    }
}
