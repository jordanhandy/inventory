package com.inventory.app.importer

import com.inventory.app.media.sniffMimeType
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.ImportFormat
import com.inventory.app.model.ImportPreview
import com.inventory.app.model.ImportReport
import com.inventory.app.model.ImportRowWarning
import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemDetail
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.StoredBlob
import com.inventory.app.model.ThumbnailGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

class HomeboxImportCoordinator(
    private val repository: InventoryRepository,
    private val blobStore: MediaBlobStore,
    private val thumbnailGenerator: ThumbnailGenerator,
    private val tempDir: File,
    private val sqliteRunnerFactory: (File) -> SqliteQueryRunner = { AndroidSqliteQueryRunner(it) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val maxZipUncompressedBytes: Long = DEFAULT_MAX_ZIP_UNCOMPRESSED_BYTES,
    private val maxZipEntries: Int = DEFAULT_MAX_ZIP_ENTRIES,
) {
    init {
        require(maxZipUncompressedBytes > 0L) { "maxZipUncompressedBytes must be positive" }
        require(maxZipEntries > 0) { "maxZipEntries must be positive" }
    }

    private val csvParser = HomeboxCsvParser()
    private val sqliteReader = HomeboxSqliteReader()

    suspend fun previewCsv(inputStream: InputStream): ImportPreview = withContext(Dispatchers.IO) {
        val token = newToken()
        val stagedDir = createStagedDir(token)
        try {
            val csvFile = File(stagedDir, STAGED_CSV_NAME)
            copyStreamToFile(inputStream, csvFile, remainingBytes = minOf(maxZipUncompressedBytes, MAX_TABLE_BYTES))
            previewCsvFile(token, csvFile)
        } catch (t: Throwable) {
            stagedDir.deleteRecursively()
            throw t
        }
    }

    suspend fun previewZip(inputStream: InputStream): ImportPreview = withContext(Dispatchers.IO) {
        val token = newToken()
        val stagedDir = createStagedDir(token)
        val extractDir = File(stagedDir, EXTRACTED_DIR_NAME).apply { mkdirs() }
        try {
            try {
                extractZipSafely(inputStream, extractDir)
            } catch (e: ZipException) {
                throw IllegalArgumentException("This ZIP is damaged or incomplete", e)
            } catch (e: EOFException) {
                throw IllegalArgumentException("This ZIP is damaged or incomplete", e)
            }
            previewExtractedDirectory(token, extractDir)
        } catch (t: Throwable) {
            stagedDir.deleteRecursively()
            throw t
        }
    }

    suspend fun previewDirectory(dir: File): ImportPreview = withContext(Dispatchers.IO) {
        require(dir.exists() && dir.isDirectory) { "Import directory does not exist: $dir" }
        val token = newToken()
        val stagedDir = createStagedDir(token)
        val extractDir = File(stagedDir, EXTRACTED_DIR_NAME).apply { mkdirs() }
        try {
            copyDirectorySafely(dir, extractDir)
            previewExtractedDirectory(token, extractDir)
        } catch (t: Throwable) {
            stagedDir.deleteRecursively()
            throw t
        }
    }

    suspend fun commit(
        stagedToken: String,
        conflictMode: ConflictMode,
    ): ImportReport = withContext(Dispatchers.IO) {
        val stagedDir = resolveStagedDir(stagedToken)
        try {
            val csvFile = File(stagedDir, STAGED_CSV_NAME)
            if (csvFile.isFile) {
                return@withContext commitCsvFile(csvFile, conflictMode)
            }
            val extractDir = File(stagedDir, EXTRACTED_DIR_NAME)
            require(extractDir.isDirectory) { "Invalid staged import directory for token: $stagedToken" }
            val source = detectBackupSource(extractDir)
            when (source) {
                is BackupSource.Tables -> commitTables(source, extractDir, conflictMode)
                is BackupSource.Csv -> commitCsvFile(source.csvFile, conflictMode)
            }
        } finally {
            stagedDir.deleteRecursively()
        }
    }

    fun discard(stagedToken: String) {
        require(TOKEN_REGEX.matches(stagedToken)) {
            "Invalid staged import token"
        }
        val canonicalTemp = tempDir.canonicalFile
        val resolved = File(canonicalTemp, stagedToken).canonicalFile
        if (resolved.parentFile == canonicalTemp && resolved.exists()) {
            resolved.deleteRecursively()
        }
    }

    private suspend fun previewCsvFile(token: String, csvFile: File): ImportPreview {
        val parsed = csvFile.inputStream().use { csvParser.parse(it) }
        val existingLocations = repository.listLocations()
        val locationById = existingLocations.associateBy { it.id }
        val locationKeySet = existingLocations.map { LocationKey(it.parentId, it.name.normalizeKey()) }.toMutableSet()
        val plannedLocationIds = HashMap<LocationKey, String>()
        existingLocations.forEach { plannedLocationIds[LocationKey(it.parentId, it.name.normalizeKey())] = it.id }

        val labelKeySet = repository.listLabels().map { it.name.normalizeKey() }.toMutableSet()
        val existingItemKeys = loadAllItems()
            .map { detail -> buildCsvItemKey(detail.item.name, reconstructLocationPath(detail.item.locationId, locationById), detail.item.assetId) }
            .toMutableSet()

        var locationsToCreate = 0
        var labelsToCreate = 0
        var itemsToCreate = 0
        var itemsExisting = 0

        for (row in parsed.items) {
            var parentId: String? = null
            for (segment in row.locationPath) {
                val key = LocationKey(parentId, segment.normalizeKey())
                val existingId = plannedLocationIds[key]
                if (existingId != null) {
                    parentId = existingId
                } else {
                    val syntheticId = "planned-${locationKeySet.size}"
                    locationKeySet.add(key)
                    plannedLocationIds[key] = syntheticId
                    parentId = syntheticId
                    locationsToCreate++
                }
            }
            for (label in row.labels) {
                if (labelKeySet.add(label.normalizeKey())) {
                    labelsToCreate++
                }
            }
            val normalizedPath = row.locationPath.map { it.normalizeKey() }
            val itemKey = buildCsvItemKey(row.name, normalizedPath, row.assetId)
            if (existingItemKeys.add(itemKey)) {
                itemsToCreate++
            } else {
                itemsExisting++
            }
        }

        return ImportPreview(
            importToken = token,
            format = ImportFormat.HOMEBOX_CSV,
            locationsToCreate = locationsToCreate,
            labelsToCreate = labelsToCreate,
            itemsToCreate = itemsToCreate,
            itemsExisting = itemsExisting,
            attachmentsToImport = 0,
            warnings = parsed.warnings,
        )
    }

    private suspend fun previewExtractedDirectory(token: String, extractDir: File): ImportPreview =
        when (val source = detectBackupSource(extractDir)) {
            is BackupSource.Csv -> previewCsvFile(token, source.csvFile)
            is BackupSource.Tables -> previewTables(token, source, extractDir)
        }

    private suspend fun previewTables(
        token: String,
        source: BackupSource.Tables,
        extractDir: File,
    ): ImportPreview {
        val data = readTables(source)
        val warnings = data.warnings.toMutableList()
        val activeLocations = repository.listLocations()
        val tombstonedLocationHomeboxIds = repository.listLocations(updatedSince = -1L)
            .filter { it.deletedAt != null }
            .mapNotNull { it.homeboxId }
            .toSet()
        val plannedLocationIdByHomeboxId = activeLocations
            .mapNotNull { loc -> loc.homeboxId?.let { it to loc.id } }
            .toMap()
            .toMutableMap()
        val plannedLocationIdByKey = activeLocations
            .associate { LocationKey(it.parentId, it.name.normalizeKey()) to it.id }
            .toMutableMap()
        var locationsToCreate = 0
        for (loc in sortLocationsParentsFirst(data.locations, mutableListOf())) {
            if (plannedLocationIdByHomeboxId.containsKey(loc.homeboxId)) continue
            val parentId = loc.parentHomeboxId?.let { plannedLocationIdByHomeboxId[it] }
            val key = LocationKey(parentId, loc.name.normalizeKey())
            if (loc.homeboxId in tombstonedLocationHomeboxIds) {
                val existingByKey = plannedLocationIdByKey[key]
                if (existingByKey != null) {
                    plannedLocationIdByHomeboxId[loc.homeboxId] = existingByKey
                    continue
                }
            }
            val syntheticId = "planned-${locationsToCreate}"
            plannedLocationIdByHomeboxId[loc.homeboxId] = syntheticId
            plannedLocationIdByKey.putIfAbsent(key, syntheticId)
            locationsToCreate++
        }

        val activeLabels = repository.listLabels()
        val seenLabelHomeboxIds = activeLabels.mapNotNull { it.homeboxId }.toMutableSet()
        val labelsToCreate = data.labels.count { seenLabelHomeboxIds.add(it.homeboxId) }

        val existingItemHomeboxIds = loadAllItems().mapNotNull { it.item.homeboxId }.toMutableSet()
        var itemsToCreate = 0
        var itemsExisting = 0
        val validItemHomeboxIds = HashSet<String>()
        for (item in data.items) {
            validItemHomeboxIds.add(item.homeboxId)
            if (existingItemHomeboxIds.add(item.homeboxId)) {
                itemsToCreate++
            } else {
                itemsExisting++
            }
        }

        val dbDir = source.file.parentFile ?: extractDir
        var attachmentsToImport = 0
        data.attachments.forEachIndexed { idx, attachment ->
            if (attachment.itemHomeboxId !in validItemHomeboxIds) return@forEachIndexed
            val resolved = resolveAttachmentFile(attachment, dbDir, extractDir)
            if (resolved == null) {
                warnings.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = "attachments.path",
                        message = "Attachment file not found: ${attachment.relativePath}",
                    ),
                )
            } else {
                attachmentsToImport++
            }
        }

        return ImportPreview(
            importToken = token,
            format = source.format,
            locationsToCreate = locationsToCreate,
            labelsToCreate = labelsToCreate,
            itemsToCreate = itemsToCreate,
            itemsExisting = itemsExisting,
            attachmentsToImport = attachmentsToImport,
            warnings = warnings,
        )
    }

    private suspend fun commitCsvFile(csvFile: File, conflictMode: ConflictMode): ImportReport {
        val parsed = csvFile.inputStream().use { csvParser.parse(it) }
        val errors = parsed.warnings.toMutableList()
        var locationsCreated = 0
        var labelsCreated = 0
        var itemsCreated = 0
        var itemsUpdated = 0
        var itemsSkipped = 0

        repository.runInTransaction {
            val now = clock()
            val existingLocations = repository.listLocations()
            val locationById = existingLocations.associateBy { it.id }.toMutableMap()
            val locationIdByKey = existingLocations
                .associate { LocationKey(it.parentId, it.name.normalizeKey()) to it.id }
                .toMutableMap()

            val labelIdByKey = repository.listLabels()
                .associate { it.name.normalizeKey() to it.id }
                .toMutableMap()

            val itemDetailByKey = HashMap<CsvItemKey, ItemDetail>()
            val labelIdsByItemId = HashMap<String, List<String>>()
            for (detail in loadAllItems()) {
                val path = reconstructLocationPath(detail.item.locationId, locationById)
                itemDetailByKey[buildCsvItemKey(detail.item.name, path, detail.item.assetId)] = detail
                labelIdsByItemId[detail.item.id] = detail.labels.map { it.id }
            }

            for (row in parsed.items) {
                var currentParentId: String? = null
                for (segment in row.locationPath) {
                    val key = LocationKey(currentParentId, segment.normalizeKey())
                    val existingId = locationIdByKey[key]
                    if (existingId != null) {
                        currentParentId = existingId
                    } else {
                        val created = repository.upsertLocation(
                            Location(
                                id = idGenerator(),
                                parentId = currentParentId,
                                name = segment,
                                createdAt = now,
                                updatedAt = now,
                            ),
                        )
                        locationById[created.id] = created
                        locationIdByKey[key] = created.id
                        currentParentId = created.id
                        locationsCreated++
                    }
                }

                val labelIds = row.labels.map { labelName ->
                    val key = labelName.normalizeKey()
                    labelIdByKey[key] ?: repository.upsertLabel(
                        Label(
                            id = idGenerator(),
                            name = labelName,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ).also { created ->
                        labelIdByKey[key] = created.id
                        labelsCreated++
                    }.id
                }

                val itemKey = buildCsvItemKey(row.name, row.locationPath.map { it.normalizeKey() }, row.assetId)
                val existingDetail = itemDetailByKey[itemKey]
                if (existingDetail == null) {
                    val created = repository.upsertItem(
                        Item(
                            id = idGenerator(),
                            locationId = currentParentId,
                            assetId = row.assetId,
                            name = row.name,
                            description = row.description,
                            quantity = row.quantity ?: 1,
                            manufacturer = row.manufacturer,
                            modelNumber = row.modelNumber,
                            serialNumber = row.serialNumber,
                            purchasePriceCents = row.purchasePriceCents,
                            currency = row.currency?.takeIf { it.isNotBlank() } ?: "USD",
                            purchaseFrom = row.purchaseFrom,
                            purchaseDate = row.purchaseDate,
                            warrantyExpiresAt = row.warrantyExpiresAt,
                            notes = row.notes,
                            customFields = row.customFields,
                            archived = row.archived ?: false,
                            createdAt = now,
                            updatedAt = now,
                        ),
                        labelIds = labelIds,
                    )
                    itemDetailByKey[itemKey] = ItemDetail(
                        item = created,
                        location = currentParentId?.let { locationById[it] },
                    )
                    labelIdsByItemId[created.id] = labelIds
                    itemsCreated++
                } else if (conflictMode == ConflictMode.SKIP) {
                    itemsSkipped++
                } else {
                    val existing = existingDetail.item
                    val existingLabelIds = labelIdsByItemId[existing.id].orEmpty()
                    val mergedLabels = if (labelIds.isEmpty()) {
                        null
                    } else {
                        (existingLabelIds + labelIds).distinct()
                    }
                    val updated = repository.upsertItem(
                        existing.copy(
                            locationId = currentParentId ?: existing.locationId,
                            assetId = row.assetId ?: existing.assetId,
                            name = row.name,
                            description = row.description.ifBlank { existing.description },
                            quantity = row.quantity ?: existing.quantity,
                            manufacturer = row.manufacturer.ifBlank { existing.manufacturer },
                            modelNumber = row.modelNumber.ifBlank { existing.modelNumber },
                            serialNumber = row.serialNumber.ifBlank { existing.serialNumber },
                            purchasePriceCents = row.purchasePriceCents ?: existing.purchasePriceCents,
                            currency = row.currency?.takeIf { it.isNotBlank() } ?: existing.currency,
                            purchaseFrom = row.purchaseFrom.ifBlank { existing.purchaseFrom },
                            purchaseDate = row.purchaseDate ?: existing.purchaseDate,
                            warrantyExpiresAt = row.warrantyExpiresAt ?: existing.warrantyExpiresAt,
                            notes = row.notes.ifBlank { existing.notes },
                            customFields = existing.customFields + row.customFields,
                            archived = row.archived ?: existing.archived,
                        ),
                        labelIds = mergedLabels,
                    )
                    if (mergedLabels != null) {
                        labelIdsByItemId[updated.id] = mergedLabels
                    }
                    itemDetailByKey[itemKey] = existingDetail.copy(item = updated)
                    itemsUpdated++
                }
            }
        }

        return ImportReport(
            format = ImportFormat.HOMEBOX_CSV,
            conflictMode = conflictMode,
            locationsCreated = locationsCreated,
            labelsCreated = labelsCreated,
            itemsCreated = itemsCreated,
            itemsUpdated = itemsUpdated,
            itemsSkipped = itemsSkipped,
            attachmentsImported = 0,
            errors = errors,
        )
    }

    private suspend fun commitTables(
        source: BackupSource.Tables,
        extractDir: File,
        conflictMode: ConflictMode,
    ): ImportReport {
        val data = readTables(source)
        val errors = data.warnings.toMutableList()
        val dbDir = source.file.parentFile ?: extractDir

        // Phase 1: Stage attachment blobs before starting the DB transaction.
        val validItemHomeboxIds = data.items.map { it.homeboxId }.toSet()
        val stagedAttachments = mutableListOf<StagedAttachment>()
        data.attachments.forEachIndexed { idx, attachment ->
            if (attachment.itemHomeboxId !in validItemHomeboxIds) return@forEachIndexed
            val resolvedFile = resolveAttachmentFile(attachment, dbDir, extractDir)
            if (resolvedFile == null) {
                errors.add(
                    ImportRowWarning(
                        rowNumber = idx + 1,
                        field = "attachments.path",
                        message = "Attachment file not found: ${attachment.relativePath}",
                    ),
                )
                return@forEachIndexed
            }
            val mimeType = sniffMimeType(resolvedFile)
                ?: attachment.mimeType.takeUnless { it.isBlank() || it == "application/octet-stream" }
                ?: inferMimeType(attachment.originalFilename)
            val kind = AttachmentKind.fromMimeType(mimeType)
            val storedBlob = resolvedFile.inputStream().use { stream ->
                blobStore.put(stream, expectedSizeBytes = resolvedFile.length())
            }
            stagedAttachments.add(
                StagedAttachment(
                    backup = attachment,
                    mimeType = mimeType,
                    kind = kind,
                    blob = storedBlob,
                ),
            )
        }

        var locationsCreated = 0
        var labelsCreated = 0
        var itemsCreated = 0
        var itemsUpdated = 0
        var itemsSkipped = 0
        var attachmentsImported = 0
        val importedForThumbnails = LinkedHashMap<String, StagedAttachment>()

        // Phase 2: Apply all DB mutations atomically.
        repository.runInTransaction {
            val now = clock()
            val allLocations = repository.listLocations(updatedSince = -1L)
            val tombstonedLocationHomeboxIds = allLocations
                .filter { it.deletedAt != null }
                .mapNotNull { it.homeboxId }
                .toSet()

            val activeLocations = repository.listLocations()
            val locationIdByHomeboxId = activeLocations
                .mapNotNull { loc -> loc.homeboxId?.let { it to loc.id } }
                .toMap()
                .toMutableMap()
            val locationIdByKey = activeLocations
                .associate { LocationKey(it.parentId, it.name.normalizeKey()) to it.id }
                .toMutableMap()

            val orderedLocations = sortLocationsParentsFirst(data.locations, errors)
            for (loc in orderedLocations) {
                if (locationIdByHomeboxId.containsKey(loc.homeboxId)) continue
                val parentId = loc.parentHomeboxId?.let { locationIdByHomeboxId[it] }
                val key = LocationKey(parentId, loc.name.normalizeKey())
                val homeboxIdToStore = if (loc.homeboxId in tombstonedLocationHomeboxIds) {
                    val existingByKey = locationIdByKey[key]
                    if (existingByKey != null) {
                        locationIdByHomeboxId[loc.homeboxId] = existingByKey
                        continue
                    }
                    errors.add(
                        ImportRowWarning(
                            rowNumber = 0,
                            field = "locations.homeboxId",
                            message = "Location '${loc.name}' homeboxId '${loc.homeboxId}' collided with a deleted location; imported without homeboxId",
                        ),
                    )
                    null
                } else {
                    loc.homeboxId
                }
                val created = repository.upsertLocation(
                    Location(
                        id = idGenerator(),
                        parentId = parentId,
                        name = loc.name,
                        description = loc.description,
                        homeboxId = homeboxIdToStore,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                locationIdByHomeboxId[loc.homeboxId] = created.id
                locationIdByKey.putIfAbsent(key, created.id)
                locationsCreated++
            }

            val labelIdByHomeboxId = repository.listLabels()
                .mapNotNull { label -> label.homeboxId?.let { it to label.id } }
                .toMap()
                .toMutableMap()

            for (label in data.labels) {
                if (labelIdByHomeboxId.containsKey(label.homeboxId)) continue
                val created = repository.upsertLabel(
                    Label(
                        id = idGenerator(),
                        name = label.name,
                        colorHex = label.colorHex,
                        description = label.description,
                        homeboxId = label.homeboxId,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                labelIdByHomeboxId[label.homeboxId] = created.id
                labelsCreated++
            }

            val itemDetailByHomeboxId = loadAllItems()
                .mapNotNull { detail -> detail.item.homeboxId?.let { it to detail } }
                .toMap()
                .toMutableMap()
            val labelIdsByItemId = itemDetailByHomeboxId.values
                .associate { it.item.id to it.labels.map { label -> label.id } }
                .toMutableMap()

            val targetItemIdByHomeboxId = HashMap<String, String>()
            val skippedItemHomeboxIds = HashSet<String>()

            for (item in data.items) {
                val resolvedLocationId = item.locationHomeboxId?.let { locationIdByHomeboxId[it] }
                val resolvedLabelIds = item.labelHomeboxIds.mapNotNull { labelIdByHomeboxId[it] }.distinct()
                val existingDetail = itemDetailByHomeboxId[item.homeboxId]

                if (existingDetail == null) {
                    val created = repository.upsertItem(
                        Item(
                            id = idGenerator(),
                            locationId = resolvedLocationId,
                            assetId = item.assetId,
                            name = item.name,
                            description = item.description,
                            quantity = item.quantity,
                            manufacturer = item.manufacturer,
                            modelNumber = item.modelNumber,
                            serialNumber = item.serialNumber,
                            purchasePriceCents = item.purchasePriceCents,
                            purchaseFrom = item.purchaseFrom,
                            purchaseDate = item.purchaseDate,
                            warrantyExpiresAt = item.warrantyExpiresAt,
                            notes = item.notes,
                            customFields = item.customFields,
                            archived = item.archived,
                            homeboxId = item.homeboxId,
                            createdAt = now,
                            updatedAt = now,
                        ),
                        labelIds = resolvedLabelIds,
                    )
                    targetItemIdByHomeboxId[item.homeboxId] = created.id
                    itemDetailByHomeboxId[item.homeboxId] = ItemDetail(item = created)
                    labelIdsByItemId[created.id] = resolvedLabelIds
                    itemsCreated++
                } else if (conflictMode == ConflictMode.SKIP) {
                    skippedItemHomeboxIds.add(item.homeboxId)
                    itemsSkipped++
                } else {
                    val existing = existingDetail.item
                    val existingLabelIds = labelIdsByItemId[existing.id].orEmpty()
                    val mergedLabels = if (resolvedLabelIds.isEmpty()) {
                        null
                    } else {
                        (existingLabelIds + resolvedLabelIds).distinct()
                    }
                    val updated = repository.upsertItem(
                        existing.copy(
                            locationId = resolvedLocationId ?: existing.locationId,
                            assetId = item.assetId ?: existing.assetId,
                            name = item.name,
                            description = item.description.ifBlank { existing.description },
                            quantity = item.quantity,
                            manufacturer = item.manufacturer.ifBlank { existing.manufacturer },
                            modelNumber = item.modelNumber.ifBlank { existing.modelNumber },
                            serialNumber = item.serialNumber.ifBlank { existing.serialNumber },
                            purchasePriceCents = item.purchasePriceCents ?: existing.purchasePriceCents,
                            purchaseFrom = item.purchaseFrom.ifBlank { existing.purchaseFrom },
                            purchaseDate = item.purchaseDate ?: existing.purchaseDate,
                            warrantyExpiresAt = item.warrantyExpiresAt ?: existing.warrantyExpiresAt,
                            notes = item.notes.ifBlank { existing.notes },
                            customFields = existing.customFields + item.customFields,
                            archived = item.archived,
                        ),
                        labelIds = mergedLabels,
                    )
                    if (mergedLabels != null) {
                        labelIdsByItemId[updated.id] = mergedLabels
                    }
                    itemDetailByHomeboxId[item.homeboxId] = existingDetail.copy(item = updated)
                    targetItemIdByHomeboxId[item.homeboxId] = updated.id
                    itemsUpdated++
                }
            }

            val existingHashesByItemId = HashMap<String, MutableSet<String>>()
            for ((index, staged) in stagedAttachments.withIndex()) {
                if (staged.backup.itemHomeboxId in skippedItemHomeboxIds) continue
                val targetItemId = targetItemIdByHomeboxId[staged.backup.itemHomeboxId] ?: continue
                val existingHashes = existingHashesByItemId.getOrPut(targetItemId) {
                    repository.listAttachmentsForItem(targetItemId).map { it.sha256 }.toMutableSet()
                }
                if (!existingHashes.add(staged.blob.sha256)) continue

                repository.upsertAttachment(
                    Attachment(
                        id = idGenerator(),
                        itemId = targetItemId,
                        sha256 = staged.blob.sha256,
                        originalFilename = staged.backup.originalFilename.ifBlank { staged.blob.file.name },
                        mimeType = staged.mimeType,
                        sizeBytes = staged.blob.sizeBytes,
                        kind = staged.kind,
                        isPrimary = staged.backup.isPrimary,
                        title = staged.backup.title,
                        // Lists show the oldest photo, so photos of one import need different times.
                        createdAt = now + index,
                        updatedAt = now,
                    ),
                )
                attachmentsImported++
                importedForThumbnails.putIfAbsent(staged.blob.sha256, staged)
            }
        }

        // Phase 3: Generate thumbnails best-effort after DB commit.
        for (staged in importedForThumbnails.values) {
            try {
                thumbnailGenerator.generate(
                    sourceFile = staged.blob.file,
                    thumbOutputFile = blobStore.thumbFileFor(staged.blob.sha256),
                    kind = staged.kind,
                    mimeType = staged.mimeType,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort thumbnail generation must not fail a committed import.
            }
        }

        return ImportReport(
            format = source.format,
            conflictMode = conflictMode,
            locationsCreated = locationsCreated,
            labelsCreated = labelsCreated,
            itemsCreated = itemsCreated,
            itemsUpdated = itemsUpdated,
            itemsSkipped = itemsSkipped,
            attachmentsImported = attachmentsImported,
            errors = errors,
        )
    }

    private fun readTables(source: BackupSource.Tables): HomeboxBackupData = when (source) {
        is BackupSource.Sqlite -> sqliteRunnerFactory(source.file).use { runner -> sqliteReader.read(runner) }
        is BackupSource.Export -> {
            val dir = source.file.parentFile!!
            val version = ((readJson(source.file) as? JsonObject)?.get("schemaVersion") as? JsonPrimitive)?.intOrNull
            require(version != null) { "The manifest.json in this ZIP is not from a Homebox export" }
            require(version <= HOMEBOX_EXPORT_VERSION) { "This export comes from a newer Homebox version that this app cannot read yet" }
            sqliteReader.read { table ->
                File(dir, "$table.json").takeIf { it.isFile }?.let { file ->
                    val rows = readJson(file) as? JsonArray ?: throw IllegalArgumentException("${file.name} in this ZIP is damaged")
                    rows.filterIsInstance<JsonObject>().map { row -> row.entries.associate { (key, value) -> key.lowercase() to value.plain() } }
                }
            }
        }
    }

    private fun readJson(file: File): JsonElement = try {
        require(file.length() <= MAX_TABLE_BYTES) { "${file.name} in this ZIP is too large" }
        Json.parseToJsonElement(file.readText())
    } catch (e: SerializationException) {
        throw IllegalArgumentException("${file.name} in this ZIP is damaged", e)
    }

    private fun JsonElement.plain(): Any? = when {
        this is JsonNull -> null
        this !is JsonPrimitive -> toString()
        isString -> content
        else -> booleanOrNull ?: longOrNull ?: doubleOrNull
    }

    private suspend fun loadAllItems(): List<ItemDetail> {
        val all = mutableListOf<ItemDetail>()
        var offset = 0
        while (true) {
            val page = repository.listItems(ItemQuery(limit = PAGE_SIZE, offset = offset))
            if (page.isEmpty()) break
            all.addAll(page)
            if (page.size < PAGE_SIZE) break
            offset += page.size
        }
        return all
    }

    private fun sortLocationsParentsFirst(
        locations: List<HomeboxBackupLocation>,
        warnings: MutableList<ImportRowWarning>,
    ): List<HomeboxBackupLocation> {
        val remaining = locations.associateBy { it.homeboxId }.toMutableMap()
        val ordered = mutableListOf<HomeboxBackupLocation>()
        val emitted = HashSet<String>()

        while (remaining.isNotEmpty()) {
            val ready = remaining.values.filter { loc ->
                val parent = loc.parentHomeboxId
                parent == null || parent in emitted || parent !in remaining
            }
            if (ready.isEmpty()) {
                // Break cycles deterministically so import does not loop forever.
                val first = remaining.values.first()
                warnings.add(
                    ImportRowWarning(
                        rowNumber = 0,
                        field = "locations.parent_id",
                        message = "Detected location cycle involving '${first.name}' (${first.homeboxId}); importing without parent",
                    ),
                )
                ordered.add(first.copy(parentHomeboxId = null))
                emitted.add(first.homeboxId)
                remaining.remove(first.homeboxId)
            } else {
                for (loc in ready) {
                    ordered.add(loc)
                    emitted.add(loc.homeboxId)
                    remaining.remove(loc.homeboxId)
                }
            }
        }
        return ordered
    }

    private fun detectBackupSource(extractDir: File): BackupSource {
        val files = extractDir.walkTopDown()
            .filter { it.isFile && !isIgnoredMetadataEntry(it, extractDir) }
            .toList()

        val dbCandidates = files.filter { file ->
            val ext = file.extension.lowercase()
            file.name.equals("homebox.db", ignoreCase = true) ||
                ext == "db" || ext == "sqlite" || ext == "sqlite3"
        }.sortedByDescending { it.name.equals("homebox.db", ignoreCase = true) }

        val sqliteFile = dbCandidates.firstOrNull { isSqliteFile(it) }
        if (sqliteFile != null) {
            return BackupSource.Sqlite(sqliteFile)
        }

        val manifest = files.firstOrNull { it.name == "manifest.json" && File(it.parentFile, "entities.json").isFile }
        if (manifest != null) {
            return BackupSource.Export(manifest)
        }

        val csvFile = files.firstOrNull { it.extension.equals("csv", ignoreCase = true) }
        if (csvFile != null) {
            return BackupSource.Csv(csvFile)
        }

        throw IllegalArgumentException("This ZIP does not contain a Homebox export, CSV file or SQLite database")
    }

    private fun isIgnoredMetadataEntry(file: File, rootDir: File): Boolean {
        val relative = file.toRelativeString(rootDir).replace('\\', '/')
        return relative.startsWith("__MACOSX/") || file.name.startsWith("._")
    }

    private fun isSqliteFile(file: File): Boolean {
        if (!file.isFile || file.length() < SQLITE_MAGIC.size) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        FileInputStream(file).use { input ->
            val read = input.read(header)
            if (read != SQLITE_MAGIC.size) return false
        }
        return header.contentEquals(SQLITE_MAGIC)
    }

    private fun extractZipSafely(inputStream: InputStream, extractDir: File) {
        val canonicalRoot = extractDir.canonicalPath
        val canonicalPrefix = canonicalRoot + File.separator
        // Leave the phone room to work. The import copies the attachments once more when it runs.
        val spaceBytes = (extractDir.usableSpace - RESERVED_BYTES).coerceAtLeast(0)
        var entryCount = 0
        var totalBytesExtracted = 0L
        ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > maxZipEntries) {
                    throw SecurityException("ZIP archive exceeds maximum entry count ($maxZipEntries)")
                }
                val targetFile = File(extractDir, entry.name)
                val canonicalTarget = targetFile.canonicalPath
                if (canonicalTarget != canonicalRoot && !canonicalTarget.startsWith(canonicalPrefix)) {
                    throw SecurityException("Zip entry escapes target directory: ${entry.name}")
                }
                if (entry.isDirectory) {
                    targetFile.mkdirs()
                } else {
                    if (!canonicalTarget.startsWith(canonicalPrefix)) {
                        throw SecurityException("Zip entry escapes target directory: ${entry.name}")
                    }
                    targetFile.parentFile?.mkdirs()
                    totalBytesExtracted += copyZipEntryWithLimit(
                        zip = zip,
                        target = targetFile,
                        remainingBytes = maxZipUncompressedBytes - totalBytesExtracted,
                        spaceBytes = spaceBytes - totalBytesExtracted,
                    )
                }
                zip.closeEntry()
            }
        }
    }

    private fun copyZipEntryWithLimit(
        zip: ZipInputStream,
        target: File,
        remainingBytes: Long,
        spaceBytes: Long,
    ): Long {
        var written = 0L
        FileOutputStream(target).use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = zip.read(buffer)
                if (read == -1) break
                written += read
                if (written > remainingBytes) {
                    throw SecurityException(
                        "ZIP archive exceeds maximum uncompressed size ($maxZipUncompressedBytes bytes)",
                    )
                }
                if (written > spaceBytes) {
                    throw InsufficientStorageException("The phone does not have enough free storage to unpack this ZIP")
                }
                output.write(buffer, 0, read)
            }
        }
        return written
    }

    private fun copyDirectorySafely(sourceDir: File, targetDir: File) {
        val sourceCanonical = sourceDir.canonicalPath
        val sourcePrefix = sourceCanonical + File.separator
        var fileCount = 0
        var totalBytesCopied = 0L
        sourceDir.walkTopDown()
            .onEnter { it == sourceDir || !Files.isSymbolicLink(it.toPath()) }
            .forEach { entry ->
                if (entry == sourceDir) return@forEach
                if (Files.isSymbolicLink(entry.toPath())) return@forEach
                val canonicalEntry = entry.canonicalPath
                if (!canonicalEntry.startsWith(sourcePrefix)) return@forEach
                val relative = entry.toRelativeString(sourceDir)
                val destination = File(targetDir, relative)
                if (entry.isDirectory) {
                    destination.mkdirs()
                } else if (entry.isFile) {
                    fileCount++
                    if (fileCount > maxZipEntries) {
                        throw SecurityException("Import directory exceeds maximum file count ($maxZipEntries)")
                    }
                    destination.parentFile?.mkdirs()
                    totalBytesCopied += entry.inputStream().use { input ->
                        copyStreamToFile(
                            input = input,
                            target = destination,
                            remainingBytes = maxZipUncompressedBytes - totalBytesCopied,
                        )
                    }
                }
            }
    }

    private fun resolveAttachmentFile(
        attachment: HomeboxBackupAttachment,
        dbDir: File,
        extractDir: File,
    ): File? {
        val normalized = attachment.relativePath.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty()) return null
        val filename = normalized.substringAfterLast('/')
        val candidates = listOf(
            dbDir to normalized,
            extractDir to normalized,
            dbDir to "attachments/$normalized",
            extractDir to "attachments/$normalized",
            dbDir to "data/attachments/$normalized",
            dbDir to "attachments/${attachment.itemHomeboxId}/$filename",
            extractDir to "attachments/${attachment.itemHomeboxId}/$filename",
            dbDir to "attachments/${attachment.homeboxId}",
        )
        for ((allowedRoot, relative) in candidates) {
            val rootCanonicalPrefix = allowedRoot.canonicalPath + File.separator
            val candidate = File(allowedRoot, relative)
            val canonicalCandidate = candidate.canonicalPath
            if (canonicalCandidate.startsWith(rootCanonicalPrefix) && candidate.isFile) {
                return candidate
            }
        }
        return null
    }

    private fun reconstructLocationPath(
        locationId: String?,
        locationById: Map<String, Location>,
    ): List<String> {
        if (locationId == null) return emptyList()
        val segments = mutableListOf<String>()
        val visited = HashSet<String>()
        var currentId: String? = locationId
        while (currentId != null && visited.add(currentId)) {
            val loc = locationById[currentId] ?: break
            segments.add(loc.name.normalizeKey())
            currentId = loc.parentId
        }
        return segments.asReversed()
    }

    private fun createStagedDir(token: String): File {
        if (!tempDir.exists() && !tempDir.mkdirs() && !tempDir.exists()) {
            throw IllegalStateException("Unable to create import temp directory: $tempDir")
        }
        sweepExpiredStagedDirs()
        val dir = File(tempDir, token)
        if (!dir.mkdirs()) {
            throw IllegalStateException("Unable to create staged import directory: $dir")
        }
        return dir
    }

    private fun sweepExpiredStagedDirs() {
        val cutoff = clock() - STAGED_DIR_TTL_MS
        val children = tempDir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory && TOKEN_REGEX.matches(child.name) && child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
    }

    private fun resolveStagedDir(stagedToken: String): File {
        require(TOKEN_REGEX.matches(stagedToken)) {
            "Invalid staged import token"
        }
        val canonicalTemp = tempDir.canonicalFile
        val resolved = File(canonicalTemp, stagedToken).canonicalFile
        require(resolved.parentFile == canonicalTemp && resolved.isDirectory) {
            "Staged import token not found: $stagedToken"
        }
        return resolved
    }

    private fun newToken(): String = UUID.randomUUID().toString().lowercase()

    private fun copyStreamToFile(input: InputStream, target: File, remainingBytes: Long): Long {
        var written = 0L
        FileOutputStream(target).use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                written += read
                if (written > remainingBytes) {
                    throw SecurityException("Import exceeds maximum size ($maxZipUncompressedBytes bytes)")
                }
                output.write(buffer, 0, read)
            }
        }
        return written
    }

    private fun String.normalizeKey(): String = trim().lowercase()

    private fun buildCsvItemKey(name: String, locationPath: List<String>, assetId: String?): CsvItemKey =
        CsvItemKey(
            name = name.normalizeKey(),
            locationPath = locationPath.joinToString("/"),
            assetId = assetId?.normalizeKey().orEmpty(),
        )

    private data class LocationKey(val parentId: String?, val normalizedName: String)

    private data class CsvItemKey(val name: String, val locationPath: String, val assetId: String)

    private data class StagedAttachment(
        val backup: HomeboxBackupAttachment,
        val mimeType: String,
        val kind: AttachmentKind,
        val blob: StoredBlob,
    )

    private sealed interface BackupSource {
        sealed class Tables(val file: File, val format: ImportFormat) : BackupSource
        class Sqlite(dbFile: File) : Tables(dbFile, ImportFormat.HOMEBOX_SQLITE_BACKUP)
        class Export(manifest: File) : Tables(manifest, ImportFormat.HOMEBOX_EXPORT)
        data class Csv(val csvFile: File) : BackupSource
    }

    companion object {
        const val DEFAULT_MAX_ZIP_UNCOMPRESSED_BYTES: Long = 16L * 1024 * 1024 * 1024
        const val DEFAULT_MAX_ZIP_ENTRIES: Int = 100_000
        private const val STAGED_DIR_TTL_MS: Long = 60L * 60L * 1000L
        private const val STAGED_CSV_NAME = "source.csv"
        private const val EXTRACTED_DIR_NAME = "extracted"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PAGE_SIZE = 500
        private const val HOMEBOX_EXPORT_VERSION = 1
        private const val RESERVED_BYTES = 256L * 1024 * 1024

        /** Tables are read into memory as a whole, attachments are not. */
        private const val MAX_TABLE_BYTES = 32L * 1024 * 1024
        private val TOKEN_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        internal fun inferMimeType(filename: String): String =
            when (filename.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic", "heif" -> "image/heic"
                "mp4" -> "video/mp4"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "pdf" -> "application/pdf"
                "txt" -> "text/plain"
                else -> "application/octet-stream"
            }
    }
}
