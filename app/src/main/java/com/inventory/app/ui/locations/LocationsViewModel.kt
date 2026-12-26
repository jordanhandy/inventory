package com.inventory.app.ui.locations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Location
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class LocationTreeRow(
    val location: Location,
    val depth: Int,
    val directItemCount: Int,
    val totalItemCount: Int,
    val childCount: Int,
    val pathLabel: String,
)

data class LocationsUiState(
    val isLoading: Boolean = true,
    val locations: List<Location> = emptyList(),
    val itemCounts: Map<String, Int> = emptyMap(),
    val treeRows: List<LocationTreeRow> = emptyList(),
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class LocationsViewModel(
    private val repository: InventoryRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    private val retryTrigger = MutableStateFlow(0)

    private val _uiState = MutableStateFlow(LocationsUiState())
    val uiState: StateFlow<LocationsUiState> = _uiState.asStateFlow()

    init {
        observeLocations()
    }

    private fun observeLocations() {
        viewModelScope.launch {
            retryTrigger
                .flatMapLatest {
                    combine(
                        repository.observeLocations(),
                        repository.observeLocationItemCounts(),
                    ) { locations, counts ->
                        locations to counts
                    }.catch { error ->
                        if (error is CancellationException) throw error
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = error.message ?: "Failed to load locations",
                            )
                        }
                    }
                }
                .collect { (locations, counts) ->
                    val rows = buildLocationTreeRows(locations, counts)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            locations = locations,
                            itemCounts = counts,
                            treeRows = rows,
                            errorMessage = null,
                        )
                    }
                }
        }
    }

    fun availableParentsFor(locationId: String?): List<Location> {
        val all = _uiState.value.locations
        if (locationId == null) return all
        val excluded = collectDescendants(locationId, all) + locationId
        return all.filter { it.id !in excluded }
    }

    suspend fun createLocation(
        name: String,
        description: String = "",
        parentId: String? = null,
    ): Result<Location> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            val error = IllegalArgumentException("Location name is required")
            _uiState.update { it.copy(errorMessage = error.message) }
            return Result.failure(error)
        }
        return try {
            val now = clock()
            val saved = repository.upsertLocation(
                Location(
                    id = idGenerator(),
                    parentId = parentId,
                    name = trimmed,
                    description = description.trim(),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            _uiState.update { it.copy(errorMessage = null, statusMessage = "Created ${saved.name}") }
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = e.message ?: "Failed to create location") }
            Result.failure(e)
        }
    }

    suspend fun updateLocation(
        id: String,
        name: String,
        description: String = "",
        parentId: String? = null,
    ): Result<Location> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            val error = IllegalArgumentException("Location name is required")
            _uiState.update { it.copy(errorMessage = error.message) }
            return Result.failure(error)
        }
        if (parentId == id) {
            val error = IllegalArgumentException("Location cannot be its own parent")
            _uiState.update { it.copy(errorMessage = error.message) }
            return Result.failure(error)
        }
        val currentLocations = _uiState.value.locations.ifEmpty { repository.listLocations() }
        if (parentId != null && parentId in collectDescendants(id, currentLocations)) {
            val error = IllegalArgumentException("Location cannot be moved inside its own descendant")
            _uiState.update { it.copy(errorMessage = error.message) }
            return Result.failure(error)
        }
        return try {
            val existing = repository.getLocation(id)
                ?: return Result.failure(IllegalArgumentException("Location not found"))
            val saved = repository.upsertLocation(
                existing.copy(
                    parentId = parentId,
                    name = trimmed,
                    description = description.trim(),
                    updatedAt = clock(),
                ),
            )
            _uiState.update { it.copy(errorMessage = null, statusMessage = "Updated ${saved.name}") }
            Result.success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = e.message ?: "Failed to update location") }
            Result.failure(e)
        }
    }

    suspend fun deleteLocation(locationId: String): Result<Unit> = try {
        repository.deleteLocation(locationId)
        _uiState.update { it.copy(errorMessage = null, statusMessage = "Deleted location") }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _uiState.update { it.copy(errorMessage = e.message ?: "Cannot delete location") }
        Result.failure(e)
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun dismissStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun retry() {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        retryTrigger.update { it + 1 }
    }

    companion object {
        internal fun buildLocationTreeRows(
            locations: List<Location>,
            directCounts: Map<String, Int>,
        ): List<LocationTreeRow> {
            if (locations.isEmpty()) return emptyList()
            val byId = locations.associateBy { it.id }
            val childrenByParent = locations
                .filter { it.parentId != null && it.parentId in byId && it.parentId != it.id }
                .groupBy { it.parentId!! }
                .mapValues { (_, list) -> list.sortedBy { it.name.lowercase() } }
            val roots = locations
                .filter { it.parentId == null || it.parentId !in byId || it.parentId == it.id }
                .sortedBy { it.name.lowercase() }

            val result = mutableListOf<LocationTreeRow>()
            val visited = HashSet<String>()

            fun computeTotal(id: String, path: Set<String>): Int {
                if (id in path) return 0
                val nextPath = path + id
                val direct = directCounts[id] ?: 0
                val children = childrenByParent[id].orEmpty()
                return direct + children.sumOf { computeTotal(it.id, nextPath) }
            }

            fun visit(location: Location, depth: Int, parentPath: String) {
                if (!visited.add(location.id)) return
                val fullPath = if (parentPath.isEmpty()) location.name else "$parentPath > ${location.name}"
                val children = childrenByParent[location.id].orEmpty()
                val direct = directCounts[location.id] ?: 0
                val total = computeTotal(location.id, emptySet())
                result.add(
                    LocationTreeRow(
                        location = location,
                        depth = depth,
                        directItemCount = direct,
                        totalItemCount = total,
                        childCount = children.size,
                        pathLabel = fullPath,
                    ),
                )
                for (child in children) {
                    visit(child, depth + 1, fullPath)
                }
            }

            roots.forEach { visit(it, 0, "") }
            // Emit any remaining nodes that belong exclusively to a parent cycle.
            locations.sortedBy { it.name.lowercase() }.forEach { loc ->
                if (loc.id !in visited) {
                    visit(loc, 0, "")
                }
            }
            return result
        }

        /** The rows whose ancestors are all in [open]. */
        internal fun visibleRows(rows: List<LocationTreeRow>, open: Set<String>): List<LocationTreeRow> {
            // Rows deeper than this belong to a closed branch. A row at this depth or above it ends the branch.
            var shownDepth = 0
            return rows.filter { row ->
                val shown = row.depth <= shownDepth
                if (shown) shownDepth = if (row.location.id in open) row.depth + 1 else row.depth
                shown
            }
        }

        internal fun collectDescendants(rootId: String, locations: List<Location>): Set<String> {
            val childrenByParent = locations.groupBy { it.parentId }
            val descendants = HashSet<String>()
            val stack = ArrayDeque<String>()
            stack.add(rootId)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                for (child in childrenByParent[current].orEmpty()) {
                    if (child.id != rootId && descendants.add(child.id)) {
                        stack.add(child.id)
                    }
                }
            }
            return descendants
        }

        fun factory(repository: InventoryRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    LocationsViewModel(repository = repository) as T
            }
    }
}
