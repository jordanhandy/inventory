package com.inventory.app.ui.locations

import com.inventory.app.model.Item
import com.inventory.app.model.Location
import com.inventory.app.ui.FakeInventoryRepository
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
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeInventoryRepository
    private var nextId = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeInventoryRepository()
        nextId = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): LocationsViewModel = LocationsViewModel(
        repository = repository,
        clock = { 9_000L },
        idGenerator = { "loc-gen-${++nextId}" },
    )

    @Test
    fun treeRows_ordersNestedLocationsAndRollsUpItemCounts() = runTest(testDispatcher) {
        repository.upsertLocation(Location(id = "loc-house", name = "House", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "loc-garage", parentId = "loc-house", name = "Garage", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "loc-bench", parentId = "loc-garage", name = "Workbench", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "loc-storage", name = "Storage", createdAt = 1L, updatedAt = 1L))

        repository.upsertItem(Item(id = "i1", locationId = "loc-house", name = "Ladder", createdAt = 1L, updatedAt = 1L))
        repository.upsertItem(Item(id = "i2", locationId = "loc-bench", name = "Drill", createdAt = 1L, updatedAt = 1L))
        repository.upsertItem(Item(id = "i3", locationId = "loc-bench", name = "Saw", createdAt = 1L, updatedAt = 1L))

        val vm = createViewModel()
        advanceUntilIdle()

        val rows = vm.uiState.value.treeRows
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(listOf("loc-house", "loc-garage", "loc-bench", "loc-storage"), rows.map { it.location.id })
        assertEquals(listOf(0, 1, 2, 0), rows.map { it.depth })
        assertEquals(1, rows[0].directItemCount)
        assertEquals(3, rows[0].totalItemCount)
        assertEquals(0, rows[1].directItemCount)
        assertEquals(2, rows[1].totalItemCount)
        assertEquals(2, rows[2].directItemCount)
        assertEquals(2, rows[2].totalItemCount)
        assertEquals("House > Garage > Workbench", rows[2].pathLabel)
    }

    private fun tree(vararg parents: Pair<String, String?>) = LocationsViewModel.buildLocationTreeRows(
        parents.map { (id, parent) -> Location(id = id, parentId = parent, name = id, createdAt = 1L, updatedAt = 1L) },
        emptyMap(),
    )

    private fun visible(rows: List<LocationTreeRow>, vararg open: String) =
        LocationsViewModel.visibleRows(rows, open.toSet()).map { it.location.id }

    @Test
    fun visibleRows_showsOnlyRowsWhoseAncestorsAreAllOpen() {
        val rows = tree("garage" to null, "shelf" to "garage", "bin" to "shelf", "office" to null)

        assertEquals(listOf("garage", "office"), visible(rows))
        assertEquals(listOf("garage", "shelf", "office"), visible(rows, "garage"))
        assertEquals(listOf("garage", "office"), visible(rows, "shelf"))
        assertEquals(listOf("garage", "shelf", "bin", "office"), visible(rows, "garage", "shelf"))
        assertEquals(listOf("garage", "office"), visible(rows, "deleted"))
    }

    @Test
    fun visibleRows_keepsCyclesAndOrphansReachable() {
        val rows = tree("a" to "b", "b" to "a", "lost" to "missing")

        assertEquals(listOf("lost", "a"), visible(rows))
        assertEquals(listOf("lost", "a", "b"), visible(rows, "a"))
    }

    @Test
    fun treeRows_handlesParentCycleWithoutLooping() = runTest(testDispatcher) {
        repository.upsertLocation(Location(id = "a", parentId = "b", name = "A", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "b", parentId = "a", name = "B", createdAt = 1L, updatedAt = 1L))

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.treeRows.size)
    }

    @Test
    fun createAndReparentLocation_validatesBlankNameAndPreventsCycles() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        val blank = vm.createLocation("   ", "")
        assertTrue(blank.isFailure)

        val root = vm.createLocation("  Garage  ", "Main bay").getOrThrow()
        assertEquals("Garage", root.name)
        val child = vm.createLocation("Shelf A", "", parentId = root.id).getOrThrow()
        val other = vm.createLocation("Office", "", parentId = null).getOrThrow()
        advanceUntilIdle()

        assertEquals(listOf(other.id), vm.availableParentsFor(root.id).map { it.id })

        val selfParent = vm.updateLocation(root.id, "Garage", "", parentId = root.id)
        assertTrue(selfParent.isFailure)

        val cycleParent = vm.updateLocation(root.id, "Garage", "", parentId = child.id)
        assertTrue(cycleParent.isFailure)

        val reparented = vm.updateLocation(child.id, "Shelf B", "Top", parentId = other.id).getOrThrow()
        assertEquals("Shelf B", reparented.name)
        assertEquals(other.id, reparented.parentId)
    }

    @Test
    fun deleteLocation_surfacesIllegalStateForChildrenOrItemsAndDeletesEmptyLeaf() = runTest(testDispatcher) {
        repository.upsertLocation(Location(id = "parent", name = "Garage", createdAt = 1L, updatedAt = 1L))
        repository.upsertLocation(Location(id = "child", parentId = "parent", name = "Drawer", createdAt = 1L, updatedAt = 1L))
        repository.upsertItem(Item(id = "i1", locationId = "child", name = "Wrench", createdAt = 1L, updatedAt = 1L))

        val vm = createViewModel()
        advanceUntilIdle()

        val withChild = vm.deleteLocation("parent")
        assertTrue(withChild.isFailure)
        assertTrue(vm.uiState.value.errorMessage?.contains("child") == true)

        vm.dismissError()
        val withItem = vm.deleteLocation("child")
        assertTrue(withItem.isFailure)
        assertTrue(vm.uiState.value.errorMessage?.contains("active items") == true)

        repository.deleteItem("i1")
        vm.dismissError()
        val deletedChild = vm.deleteLocation("child")
        assertTrue(deletedChild.isSuccess)
        val deletedParent = vm.deleteLocation("parent")
        assertTrue(deletedParent.isSuccess)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.locations.isEmpty())
    }

    @Test
    fun repositoryError_surfacesAndRetryRecovers() = runTest(testDispatcher) {
        repository.failNextObserveLocations = IllegalStateException("Location stream failed")
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Location stream failed", vm.uiState.value.errorMessage)

        vm.retry()
        advanceUntilIdle()

        assertNull(vm.uiState.value.errorMessage)
        assertNotNull(vm.uiState.value.treeRows)
    }
}
