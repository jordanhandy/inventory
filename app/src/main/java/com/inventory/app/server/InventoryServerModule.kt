package com.inventory.app.server

import com.inventory.app.backup.copyInterruptibly
import com.inventory.app.ai.AiException
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.backup.BackupException
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.importer.HomeboxCsvExporter
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.sniffMimeType
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.BulkFieldUpdate
import com.inventory.app.model.BulkItemAction
import com.inventory.app.model.ConflictMode
import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.Item
import com.inventory.app.model.ItemQuery
import com.inventory.app.model.Label
import com.inventory.app.model.Location
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.SearchField
import com.inventory.app.model.ServerSession
import com.inventory.app.model.StoredBlob
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.model.normalizeCurrencyCode
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.decodeURLPart
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingResolveContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.File
import java.util.UUID

const val SESSION_COOKIE_NAME = "inv_session"
private const val API_PREFIX = "/api/v1"
private const val DEFAULT_LIST_LIMIT = 100
private const val MAX_LIST_LIMIT = 500
// Ktor applies this limit to file parts too. Files are streamed to disk, where free space is the real limit.
internal const val MULTIPART_PART_LIMIT = Long.MAX_VALUE
private val AuthenticatedSessionKey = AttributeKey<ServerSession>("AuthenticatedSession")

data class LanUiAsset(
    val bytes: ByteArray,
    val contentType: String,
)

fun interface LanUiAssetProvider {
    fun load(path: String): LanUiAsset?
}

@OptIn(ExperimentalSerializationApi::class)
fun Application.inventoryServerModule(
    repository: InventoryRepository,
    blobStore: MediaBlobStore,
    importCoordinator: HomeboxImportCoordinator,
    pairingManager: PairingManager = PairingManager(repository),
    thumbnailGenerator: ThumbnailGenerator? = null,
    lanUiAssetProvider: LanUiAssetProvider? = null,
    clock: () -> Long = System::currentTimeMillis,
    idGenerator: () -> String = { UUID.randomUUID().toString() },
    backups: LanBackups? = null,
    ai: AiQueryEngine? = null,
    sync: LanSync? = null,
    currencySettings: CurrencySettingsStore? = null,
) {
    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = false
            },
        )
    }
    install(PartialContent)
    install(AutoHeadResponse)
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(cause.message ?: "Bad request", "bad_request"),
            )
        }
        exception<SecurityException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(cause.message ?: "Invalid path or archive", "invalid_request"),
            )
        }
        exception<BadRequestException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(cause.message ?: "Malformed request body", "bad_request"),
            )
        }
        exception<ContentTransformationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(cause.message ?: "Invalid JSON body", "bad_request"),
            )
        }
        exception<SerializationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(cause.message ?: "Invalid JSON body", "bad_request"),
            )
        }
        exception<IllegalStateException> { call, cause ->
            call.respond(
                HttpStatusCode.Conflict,
                ApiErrorResponse(cause.message ?: "Conflict", "conflict"),
            )
        }
        exception<BackupException> { call, cause ->
            call.respond(
                cause.httpStatus(),
                ApiErrorResponse(cause.message ?: "Backup failed", cause.reason.name.lowercase()),
            )
        }
        exception<AiException> { call, cause ->
            call.respond(cause.httpStatus(), ApiErrorResponse(cause.message ?: "AI request failed", cause.reason.name.lowercase()))
        }
        exception<ExpiredPreviewException> { call, cause ->
            call.respond(HttpStatusCode.Gone, ApiErrorResponse(cause.message.orEmpty(), "expired_preview"))
        }
        exception<InsufficientStorageException> { call, cause ->
            call.respond(
                HttpStatusCode.InsufficientStorage,
                ApiErrorResponse(cause.message ?: "Insufficient storage", "insufficient_storage"),
            )
        }
        exception<NoSuchElementException> { call, cause ->
            call.respond(
                HttpStatusCode.NotFound,
                ApiErrorResponse(cause.message ?: "Not found", "not_found"),
            )
        }
        exception<Throwable> { call, cause ->
            if (cause is CancellationException) throw cause
            call.respond(
                HttpStatusCode.InternalServerError,
                ApiErrorResponse("Internal server error", "internal_error"),
            )
        }
        status(HttpStatusCode.NotFound) { call, status ->
            if (isApiPath(normalizePath(call.request.path()))) {
                call.respond(status, ApiErrorResponse("Not found", "not_found"))
            }
        }
    }

    routing {
        route(API_PREFIX) {
            get("/health") {
                call.respond(HealthResponse(serverTime = clock()))
            }

            post("/auth/pair") {
                val req = call.receive<PairRequest>()
                val clientIp = call.request.local.remoteAddress
                when (val result = pairingManager.pair(req.pin, req.clientLabel, clientIp)) {
                    is PairResult.Success -> {
                        call.response.cookies.append(
                            name = SESSION_COOKIE_NAME,
                            value = result.token,
                            path = "/",
                            httpOnly = true,
                            extensions = mapOf("SameSite" to "Strict"),
                        )
                        val sessionDto = result.session.toDto()
                        call.respond(
                            HttpStatusCode.OK,
                            PairResponse(
                                token = result.token,
                                sessionId = sessionDto.id,
                                session = sessionDto,
                            ),
                        )
                    }
                    is PairResult.InvalidPin -> {
                        call.respond(
                            HttpStatusCode.Unauthorized,
                            ApiErrorResponse("Invalid PIN", "invalid_pin"),
                        )
                    }
                    PairResult.ExpiredPin -> {
                        call.respond(
                            HttpStatusCode.Unauthorized,
                            ApiErrorResponse("PIN expired", "expired_pin"),
                        )
                    }
                    is PairResult.RateLimited -> {
                        call.response.header(HttpHeaders.RetryAfter, result.retryAfterSeconds.toString())
                        call.respond(
                            HttpStatusCode.TooManyRequests,
                            ApiErrorResponse(
                                error = "Too many failed pairing attempts",
                                code = "rate_limited",
                                retryAfterSeconds = result.retryAfterSeconds,
                            ),
                        )
                    }
                }
            }

            // Protected API routes: createChild(Transparent) produces a distinct child RoutingNode
            // (unlike route("") which returns `this` in Ktor). Calling intercept on RoutingNode
            // directly (not Route, which does not extend ApplicationCallPipeline) keeps auth
            // scoped strictly off public /health and /auth/pair. Runs after URL-decoded routing
            // and calls finish() so unauthenticated mutations never execute.
            val protectedApi = (this as RoutingNode).createChild(
                object : RouteSelector() {
                    override suspend fun evaluate(
                        context: RoutingResolveContext,
                        segmentIndex: Int,
                    ): RouteSelectorEvaluation = RouteSelectorEvaluation.Transparent
                },
            )
            protectedApi.intercept(ApplicationCallPipeline.Call) {
                val token = extractAuthToken(call)
                val session = token?.let { pairingManager.authenticate(it) }
                if (session == null) {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiErrorResponse("Authentication required", "unauthorized"),
                    )
                    finish()
                    return@intercept
                }
                call.attributes.put(AuthenticatedSessionKey, session)
            }
            protectedApi.apply {
                route("/auth") {
                    post("/logout") {
                        val session = call.attributes[AuthenticatedSessionKey]
                        repository.revokeSession(session.id)
                        clearSessionCookie(call)
                        call.respond(HttpStatusCode.NoContent)
                    }

                    get("/sessions") {
                        val sessions = repository.listSessions(includeRevoked = false).map { it.toDto() }
                        call.respond(SessionsResponse(sessions = sessions))
                    }

                    delete("/sessions") {
                        repository.revokeAllSessions()
                        clearSessionCookie(call)
                        call.respond(HttpStatusCode.NoContent)
                    }

                    delete("/sessions/{id}") {
                        val id = call.requireParam("id")
                        val existing = repository.listSessions(includeRevoked = true).firstOrNull { it.id == id }
                        if (existing == null) {
                            call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Session not found", "not_found"))
                            return@delete
                        }
                        repository.revokeSession(id)
                        call.respond(HttpStatusCode.NoContent)
                    }
                }

            route("/actions") {
                post("/ensure-asset-ids") {
                    val req = runCatching { call.receive<EnsureAssetIdsRequest>() }.getOrDefault(EnsureAssetIdsRequest())
                    val affected = repository.ensureAssetIds(req.prefix)
                    call.respond(BulkItemResponse(affectedCount = affected))
                }

                post("/set-primary-photos") {
                    val affected = repository.ensurePrimaryPhotos()
                    call.respond(BulkItemResponse(affectedCount = affected))
                }
            }

            route("/items") {
                get {
                    val qp = call.request.queryParameters
                    val limit = parseLimit(qp["limit"])
                    val offset = parseOffset(qp["offset"])
                    val updatedSince = qp["updatedSince"]?.toLongOrNull()
                    val archived = qp["archived"]?.let(::parseBooleanQuery)
                    val query = ItemQuery(
                        searchQuery = qp["q"].orEmpty(),
                        searchFields = parseSearchFields(qp["fields"]),
                        locationId = qp["locationId"]?.takeIf { it.isNotBlank() },
                        labelId = qp["labelId"]?.takeIf { it.isNotBlank() },
                        archived = archived,
                        updatedSince = updatedSince,
                        limit = limit,
                        offset = offset,
                    )
                    val items = repository.listItems(query).map { it.toDto() }
                    call.respond(
                        ItemsResponse(
                            items = items,
                            limit = limit,
                            offset = offset,
                            syncVersion = repository.currentSyncVersion(),
                        ),
                    )
                }

                post {
                    val req = call.receive<CreateItemRequest>()
                    require(req.name.isNotBlank()) { "Item name must not be blank" }
                    require(req.quantity >= 0) { "Item quantity must be non-negative" }
                    req.locationId?.let { locId ->
                        requireNotNull(repository.getLocation(locId)) { "Location not found: $locId" }
                    }
                    for (labelId in req.labelIds) {
                        requireNotNull(repository.getLabel(labelId)) { "Label not found: $labelId" }
                    }
                    val now = clock()
                    val created = repository.upsertItem(
                        Item(
                            id = idGenerator(),
                            locationId = req.locationId,
                            assetId = req.assetId,
                            name = req.name.trim(),
                            description = req.description,
                            quantity = req.quantity,
                            manufacturer = req.manufacturer,
                            modelNumber = req.modelNumber,
                            serialNumber = req.serialNumber,
                            purchasePriceCents = req.purchasePriceCents,
                            currency = req.currency.ifBlank { "USD" },
                            purchaseFrom = req.purchaseFrom,
                            purchaseDate = req.purchaseDate,
                            warrantyExpiresAt = req.warrantyExpiresAt,
                            notes = req.notes,
                            customFields = req.customFields,
                            archived = req.archived,
                            createdAt = now,
                            updatedAt = now,
                        ),
                        labelIds = req.labelIds,
                    )
                    val detail = repository.getItemDetail(created.id)
                        ?: throw IllegalStateException("Created item not found: ${created.id}")
                    call.respond(HttpStatusCode.Created, detail.toDto())
                }

                post("/bulk") {
                    val req = call.receive<BulkItemRequest>()
                    require(req.itemIds.isNotEmpty()) { "itemIds must not be empty" }
                    val action = when (req.action.trim().uppercase()) {
                        "MOVE_LOCATION" -> BulkItemAction.MoveLocation(req.locationId)
                        "ADD_LABEL" -> {
                            val labelId = req.labelId?.takeIf { it.isNotBlank() }
                                ?: throw IllegalArgumentException("labelId is required for ADD_LABEL")
                            BulkItemAction.AddLabel(labelId)
                        }
                        "REMOVE_LABEL" -> {
                            val labelId = req.labelId?.takeIf { it.isNotBlank() }
                                ?: throw IllegalArgumentException("labelId is required for REMOVE_LABEL")
                            BulkItemAction.RemoveLabel(labelId)
                        }
                        "SET_ARCHIVED" -> {
                            val archived = req.archived
                                ?: throw IllegalArgumentException("archived is required for SET_ARCHIVED")
                            BulkItemAction.SetArchived(archived)
                        }
                        "UPDATE_FIELDS" -> {
                            val clear = req.clearFields.map { it.trim().lowercase() }.toSet()
                            fun stringUpdate(key: String, value: String?): BulkFieldUpdate<String> = when {
                                key in clear -> BulkFieldUpdate.Set("")
                                value != null -> BulkFieldUpdate.Set(value)
                                else -> BulkFieldUpdate.Unchanged
                            }
                            fun nullableUpdate(key: String, value: String?): BulkFieldUpdate<String?> = when {
                                key in clear -> BulkFieldUpdate.Set(null)
                                value != null -> BulkFieldUpdate.Set(value)
                                else -> BulkFieldUpdate.Unchanged
                            }
                            BulkItemAction.UpdateFields(
                                manufacturer = stringUpdate("manufacturer", req.manufacturer),
                                purchaseFrom = stringUpdate("purchasefrom", req.purchaseFrom),
                                currency = if (req.currency != null) BulkFieldUpdate.Set(req.currency) else BulkFieldUpdate.Unchanged,
                                purchaseDate = nullableUpdate("purchasedate", req.purchaseDate),
                                warrantyExpiresAt = nullableUpdate("warrantyexpiresat", req.warrantyExpiresAt),
                            )
                        }
                        "ASSIGN_ASSET_IDS" -> BulkItemAction.AssignAssetIds(
                            prefix = req.prefix.orEmpty(),
                            overwrite = req.overwrite,
                        )
                        "CLEAR_ASSET_IDS" -> BulkItemAction.ClearAssetIds
                        "DELETE" -> BulkItemAction.Delete
                        else -> throw IllegalArgumentException("Unsupported bulk action: ${req.action}")
                    }
                    val affected = repository.applyBulkAction(req.itemIds, action)
                    call.respond(BulkItemResponse(affectedCount = affected))
                }

                get("/{id}") {
                    val id = call.requireParam("id")
                    val detail = repository.getItemDetail(id)
                    if (detail == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Item not found", "not_found"))
                        return@get
                    }
                    call.respond(detail.toDto())
                }

                patch("/{id}") {
                    val id = call.requireParam("id")
                    val existing = repository.getItem(id)
                    if (existing == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Item not found", "not_found"))
                        return@patch
                    }
                    val body = call.receive<JsonObject>()
                    val nextLocationId = if ("locationId" in body) {
                        val locId = body.nullableString("locationId")
                        if (locId != null) {
                            requireNotNull(repository.getLocation(locId)) { "Location not found: $locId" }
                        }
                        locId
                    } else {
                        existing.locationId
                    }
                    val nextName = if ("name" in body) {
                        val name = body.requiredString("name").trim()
                        require(name.isNotBlank()) { "Item name must not be blank" }
                        name
                    } else {
                        existing.name
                    }
                    val nextQuantity = if ("quantity" in body) {
                        val qty = body.requiredInt("quantity")
                        require(qty >= 0) { "Item quantity must be non-negative" }
                        qty
                    } else {
                        existing.quantity
                    }
                    val nextLabelIds = if ("labelIds" in body) {
                        val ids = body.nullableStringList("labelIds") ?: emptyList()
                        for (labelId in ids) {
                            requireNotNull(repository.getLabel(labelId)) { "Label not found: $labelId" }
                        }
                        ids
                    } else {
                        null
                    }
                    val updated = existing.copy(
                        locationId = nextLocationId,
                        assetId = if ("assetId" in body) body.nullableString("assetId") else existing.assetId,
                        name = nextName,
                        description = if ("description" in body) body.requiredString("description") else existing.description,
                        quantity = nextQuantity,
                        manufacturer = if ("manufacturer" in body) body.requiredString("manufacturer") else existing.manufacturer,
                        modelNumber = if ("modelNumber" in body) body.requiredString("modelNumber") else existing.modelNumber,
                        serialNumber = if ("serialNumber" in body) body.requiredString("serialNumber") else existing.serialNumber,
                        purchasePriceCents = if ("purchasePriceCents" in body) body.nullableLong("purchasePriceCents") else existing.purchasePriceCents,
                        currency = if ("currency" in body) body.requiredString("currency").ifBlank { "USD" } else existing.currency,
                        purchaseFrom = if ("purchaseFrom" in body) body.requiredString("purchaseFrom") else existing.purchaseFrom,
                        purchaseDate = if ("purchaseDate" in body) body.nullableString("purchaseDate") else existing.purchaseDate,
                        warrantyExpiresAt = if ("warrantyExpiresAt" in body) body.nullableString("warrantyExpiresAt") else existing.warrantyExpiresAt,
                        notes = if ("notes" in body) body.requiredString("notes") else existing.notes,
                        customFields = if ("customFields" in body) body.stringMap("customFields") else existing.customFields,
                        archived = if ("archived" in body) body.requiredBoolean("archived") else existing.archived,
                    )
                    repository.upsertItem(updated, labelIds = nextLabelIds)
                    val detail = repository.getItemDetail(id)
                        ?: throw IllegalStateException("Updated item not found: $id")
                    call.respond(detail.toDto())
                }

                delete("/{id}") {
                    val id = call.requireParam("id")
                    if (repository.getItem(id) == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Item not found", "not_found"))
                        return@delete
                    }
                    repository.deleteItem(id)
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/{id}/attachments") {
                    val itemId = call.requireParam("id")
                    if (repository.getItem(itemId) == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Item not found", "not_found"))
                        return@post
                    }
                    var storedBlob: StoredBlob? = null
                    var originalFilename = "upload.bin"
                    var declaredMimeType: String? = null
                    var title = ""
                    var isPrimary = false

                    val multipart = call.receiveMultipart(formFieldLimit = MULTIPART_PART_LIMIT)
                    multipart.forEachPart { part ->
                        try {
                            when (part) {
                                is PartData.FormItem -> {
                                    when (part.name) {
                                        "title" -> title = part.value
                                        "isPrimary" -> isPrimary = part.value.equals("true", ignoreCase = true)
                                    }
                                }
                                is PartData.FileItem -> {
                                    if (storedBlob == null) {
                                        originalFilename = part.originalFileName?.substringAfterLast('/')?.substringAfterLast('\\')
                                            ?.takeIf { it.isNotBlank() } ?: "upload.bin"
                                        declaredMimeType = part.contentType?.toString()
                                        storedBlob = part.provider().toInputStream().use { stream ->
                                            blobStore.put(stream, expectedSizeBytes = null)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                        } finally {
                            part.dispose()
                        }
                    }

                    val blob = storedBlob
                        ?: throw IllegalArgumentException("Multipart file part is required")
                    val mimeType = sniffMimeType(blob.file) ?: resolveAttachmentMimeType(declaredMimeType, originalFilename)
                    val kind = AttachmentKind.fromMimeType(mimeType)
                    val resolvedIsPrimary = if (isPrimary) {
                        require(kind == AttachmentKind.PHOTO) { "Only photo attachments can be set as primary" }
                        true
                    } else {
                        kind == AttachmentKind.PHOTO &&
                            repository.listAttachmentsForItem(itemId).none { it.kind == AttachmentKind.PHOTO }
                    }
                    val metadata = if (thumbnailGenerator != null) {
                        try {
                            thumbnailGenerator.generate(
                                sourceFile = blob.file,
                                thumbOutputFile = blobStore.thumbFileFor(blob.sha256),
                                kind = kind,
                                mimeType = mimeType,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                    val now = clock()
                    val created = repository.upsertAttachment(
                        Attachment(
                            id = idGenerator(),
                            itemId = itemId,
                            sha256 = blob.sha256,
                            originalFilename = originalFilename,
                            mimeType = mimeType,
                            sizeBytes = blob.sizeBytes,
                            kind = kind,
                            isPrimary = resolvedIsPrimary,
                            width = metadata?.width,
                            height = metadata?.height,
                            durationMs = metadata?.durationMs,
                            title = title,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    call.respond(HttpStatusCode.Created, created.toDto())
                }
            }

            route("/locations") {
                get {
                    val qp = call.request.queryParameters
                    val updatedSince = qp["updatedSince"]?.toLongOrNull()
                    val limit = parseLimit(qp["limit"])
                    val offset = parseOffset(qp["offset"])
                    val counts = repository.getLocationItemCounts()
                    val locations = repository.listLocations(updatedSince)
                        .drop(offset)
                        .take(limit)
                        .map { it.toDto(itemCount = counts[it.id] ?: 0) }
                    call.respond(LocationsResponse(locations = locations))
                }

                post {
                    val req = call.receive<CreateLocationRequest>()
                    require(req.name.isNotBlank()) { "Location name must not be blank" }
                    req.parentId?.let { parentId ->
                        requireNotNull(repository.getLocation(parentId)) { "Parent location not found: $parentId" }
                    }
                    val now = clock()
                    val created = repository.upsertLocation(
                        Location(
                            id = idGenerator(),
                            parentId = req.parentId,
                            name = req.name.trim(),
                            description = req.description,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    call.respond(HttpStatusCode.Created, created.toDto(itemCount = 0))
                }

                patch("/{id}") {
                    val id = call.requireParam("id")
                    val existing = repository.getLocation(id)
                    if (existing == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Location not found", "not_found"))
                        return@patch
                    }
                    val body = call.receive<JsonObject>()
                    val nextParentId = if ("parentId" in body) {
                        val parentId = body.nullableString("parentId")
                        if (parentId != null) {
                            require(parentId != id) { "Location cannot be its own parent" }
                            requireNotNull(repository.getLocation(parentId)) { "Parent location not found: $parentId" }
                        }
                        parentId
                    } else {
                        existing.parentId
                    }
                    val nextName = if ("name" in body) {
                        val name = body.requiredString("name").trim()
                        require(name.isNotBlank()) { "Location name must not be blank" }
                        name
                    } else {
                        existing.name
                    }
                    val updated = repository.upsertLocation(
                        existing.copy(
                            parentId = nextParentId,
                            name = nextName,
                            description = if ("description" in body) body.requiredString("description") else existing.description,
                        ),
                    )
                    val itemCount = repository.getLocationItemCounts()[id] ?: 0
                    call.respond(updated.toDto(itemCount = itemCount))
                }

                delete("/{id}") {
                    val id = call.requireParam("id")
                    if (repository.getLocation(id) == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Location not found", "not_found"))
                        return@delete
                    }
                    repository.deleteLocation(id)
                    call.respond(HttpStatusCode.NoContent)
                }
            }

            route("/labels") {
                get {
                    val qp = call.request.queryParameters
                    val updatedSince = qp["updatedSince"]?.toLongOrNull()
                    val limit = parseLimit(qp["limit"])
                    val offset = parseOffset(qp["offset"])
                    val labels = repository.listLabels(updatedSince)
                        .drop(offset)
                        .take(limit)
                        .map { it.toDto() }
                    call.respond(LabelsResponse(labels = labels))
                }

                post {
                    val req = call.receive<CreateLabelRequest>()
                    require(req.name.isNotBlank()) { "Label name must not be blank" }
                    val now = clock()
                    val created = repository.upsertLabel(
                        Label(
                            id = idGenerator(),
                            name = req.name.trim(),
                            colorHex = req.colorHex.ifBlank { "#607D8B" },
                            description = req.description,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    call.respond(HttpStatusCode.Created, created.toDto())
                }

                patch("/{id}") {
                    val id = call.requireParam("id")
                    val existing = repository.getLabel(id)
                    if (existing == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Label not found", "not_found"))
                        return@patch
                    }
                    val body = call.receive<JsonObject>()
                    val nextName = if ("name" in body) {
                        val name = body.requiredString("name").trim()
                        require(name.isNotBlank()) { "Label name must not be blank" }
                        name
                    } else {
                        existing.name
                    }
                    val updated = repository.upsertLabel(
                        existing.copy(
                            name = nextName,
                            colorHex = if ("colorHex" in body) body.requiredString("colorHex").ifBlank { "#607D8B" } else existing.colorHex,
                            description = if ("description" in body) body.requiredString("description") else existing.description,
                        ),
                    )
                    call.respond(updated.toDto())
                }

                delete("/{id}") {
                    val id = call.requireParam("id")
                    if (repository.getLabel(id) == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Label not found", "not_found"))
                        return@delete
                    }
                    repository.deleteLabel(id)
                    call.respond(HttpStatusCode.NoContent)
                }
            }

            route("/attachments") {
                patch("/{id}") {
                    val id = call.requireParam("id")
                    val existing = repository.getAttachment(id)
                    if (existing == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Attachment not found", "not_found"))
                        return@patch
                    }
                    val body = call.receive<JsonObject>()
                    val nextIsPrimary = if ("isPrimary" in body) body.requiredBoolean("isPrimary") else existing.isPrimary
                    if ("isPrimary" in body && nextIsPrimary) {
                        require(existing.kind == AttachmentKind.PHOTO) { "Only photo attachments can be set as primary" }
                    }
                    val updated = repository.upsertAttachment(
                        existing.copy(
                            title = if ("title" in body) body.requiredString("title") else existing.title,
                            isPrimary = nextIsPrimary,
                        ),
                    )
                    call.respond(updated.toDto())
                }

                delete("/{id}") {
                    val id = call.requireParam("id")
                    if (repository.getAttachment(id) == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Attachment not found", "not_found"))
                        return@delete
                    }
                    repository.deleteAttachment(id)
                    call.respond(HttpStatusCode.NoContent)
                }

                get("/{id}/content") {
                    val id = call.requireParam("id")
                    val attachment = repository.getAttachment(id)
                    if (attachment == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Attachment not found", "not_found"))
                        return@get
                    }
                    val file = blobStore.fileFor(attachment.sha256)
                    if (!file.isFile) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Attachment blob missing", "not_found"))
                        return@get
                    }
                    val etag = "\"${attachment.sha256}\""
                    call.serveBlobWithEtag(
                        file = file,
                        contentType = safeContentType(attachment.mimeType),
                        etag = etag,
                        dispositionFilename = attachment.originalFilename,
                    )
                }

                get("/{id}/thumb") {
                    val id = call.requireParam("id")
                    val attachment = repository.getAttachment(id)
                    if (attachment == null) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Attachment not found", "not_found"))
                        return@get
                    }
                    val thumbFile = blobStore.thumbFileFor(attachment.sha256)
                    if (!thumbFile.isFile) {
                        call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Thumbnail not found", "not_found"))
                        return@get
                    }
                    call.serveBlobWithEtag(
                        file = thumbFile,
                        contentType = ContentType.Image.JPEG,
                        etag = "\"${attachment.sha256}-thumb\"",
                        dispositionFilename = null,
                    )
                }
            }

            route("/import/homebox") {
                post("/preview") {
                    var filename = ""
                    var contentTypeHeader: String? = null
                    var preview: com.inventory.app.model.ImportPreview? = null
                    var failure: Exception? = null

                    val multipart = call.receiveMultipart(formFieldLimit = MULTIPART_PART_LIMIT)
                    multipart.forEachPart { part ->
                        try {
                            if (part is PartData.FileItem && preview == null && failure == null) {
                                filename = part.originalFileName.orEmpty()
                                contentTypeHeader = part.contentType?.toString()
                                val upload = part.provider().toInputStream()
                                // The importer closes what it reads, and closing the upload early breaks off the request.
                                val buffered = BufferedInputStream(object : FilterInputStream(upload) { override fun close() = Unit })
                                try {
                                    val isZip = detectZipUpload(buffered, filename, contentTypeHeader)
                                    preview = if (isZip) {
                                        importCoordinator.previewZip(buffered)
                                    } else {
                                        importCoordinator.previewCsv(buffered)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failure = e
                                }
                                // Stopping mid-upload makes Ktor replace the real error with its own, so read to the end.
                                runInterruptible(Dispatchers.IO) { upload.copyInterruptibly { _, _ -> } }
                            }
                        } finally {
                            part.dispose()
                        }
                    }

                    failure?.let { throw it }
                    val result = preview
                        ?: throw IllegalArgumentException("Multipart file part is required")
                    call.respond(result.toDto())
                }

                post("/commit") {
                    val req = call.receive<ImportCommitRequest>()
                    require(req.importToken.isNotBlank()) { "importToken must not be blank" }
                    val mode = try {
                        ConflictMode.valueOf(req.conflictMode.trim().uppercase())
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("Unsupported conflictMode: ${req.conflictMode}")
                    }
                    val report = importCoordinator.commit(req.importToken, mode)
                    call.respond(report.toDto())
                }
            }

            backups?.let { backupRoutes(it, clock, ::clearSessionCookie) }

            ai?.let { engine -> aiRoutes(engine, clock) { it.attributes[AuthenticatedSessionKey].id } }

            sync?.let { syncRoutes(it) }

            route("/settings/currency") {
                get {
                    val code = currencySettings?.load() ?: CurrencySettingsStore.DEFAULT_CURRENCY
                    call.respond(CurrencySettingsDto(defaultCurrency = code))
                }
                put {
                    val req = call.receive<CurrencySettingsDto>()
                    val normalized = normalizeCurrencyCode(req.defaultCurrency)
                        ?: throw IllegalArgumentException("Currency must be a 3-letter ISO code")
                    val saved = currencySettings?.save(normalized) ?: normalized
                    call.respond(CurrencySettingsDto(defaultCurrency = saved))
                }
            }

            get("/export/homebox.csv") {
                val allItems = mutableListOf<com.inventory.app.model.ItemDetail>()
                var offset = 0
                val pageSize = 500
                while (true) {
                    val page = repository.listItems(ItemQuery(archived = null, limit = pageSize, offset = offset))
                    allItems.addAll(page)
                    if (page.size < pageSize) break
                    offset += page.size
                }
                val locations = repository.listLocations()
                val csv = HomeboxCsvExporter().exportToString(allItems, locations)
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    "attachment; filename=\"catalogic-homebox-export.csv\"",
                )
                call.response.header("X-Content-Type-Options", "nosniff")
                call.respondBytes(
                    bytes = csv.toByteArray(Charsets.UTF_8),
                    contentType = ContentType.Text.CSV.withParameter("charset", "utf-8"),
                )
            }

            get("/stats") {
                val mediaBytes = blobStore.totalMediaBytes()
                val availableBytes = blobStore.availableStorageBytes()
                val stats = repository.getStorageStats(
                    mediaBytes = mediaBytes,
                    availableStorageBytes = availableBytes,
                )
                    call.respond(
                        StatsDto(
                            itemCount = stats.itemCount,
                            locationCount = stats.locationCount,
                            labelCount = stats.labelCount,
                            attachmentCount = stats.attachmentCount,
                            mediaBytes = stats.mediaBytes,
                            availableStorageBytes = stats.availableStorageBytes,
                            syncVersion = repository.currentSyncVersion(),
                        ),
                    )
                }
            }
        }

        get("/") {
            val provider = lanUiAssetProvider
            val asset = provider?.load("index.html")
            if (asset == null) {
                call.respond(HttpStatusCode.NotFound, "LAN UI assets not available")
                return@get
            }
            call.respondBytes(asset.bytes, safeContentType(asset.contentType))
        }

        get("/{path...}") {
            val segments = call.parameters.getAll("path").orEmpty()
            val joined = segments.joinToString("/")
            if (joined.startsWith("api/") || joined == "api") {
                call.respond(HttpStatusCode.NotFound, ApiErrorResponse("Not found", "not_found"))
                return@get
            }
            if (!isSafeAssetPath(segments)) {
                call.respond(HttpStatusCode.BadRequest, "Invalid path")
                return@get
            }
            val requested = if (joined.isBlank()) "index.html" else joined
            val asset = lanUiAssetProvider?.load(requested)
            if (asset == null) {
                call.respond(HttpStatusCode.NotFound, "Not found")
                return@get
            }
            call.respondBytes(asset.bytes, safeContentType(asset.contentType))
        }
    }
}

private suspend fun ApplicationCall.serveBlobWithEtag(
    file: File,
    contentType: ContentType,
    etag: String,
    dispositionFilename: String?,
) {
    response.header(HttpHeaders.ETag, etag)
    response.header(HttpHeaders.AcceptRanges, "bytes")
    response.header("X-Content-Type-Options", "nosniff")
    val ifNoneMatch = request.header(HttpHeaders.IfNoneMatch)
    if (ifNoneMatch != null && matchesEtag(ifNoneMatch, etag)) {
        respond(HttpStatusCode.NotModified)
        return
    }
    if (!dispositionFilename.isNullOrBlank()) {
        val safeName = dispositionFilename
            .replace("\r", "")
            .replace("\n", "")
            .replace("\"", "'")
            .replace("/", "_")
            .replace("\\", "_")
        val disposition = if (isSafeInlineMimeType(contentType)) "inline" else "attachment"
        response.header(HttpHeaders.ContentDisposition, "$disposition; filename=\"$safeName\"")
    }
    respond(LocalFileContent(file, contentType))
}

private val SAFE_INLINE_MIME_TYPES = setOf(
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
    "image/heic",
    "image/avif",
    "application/pdf",
)

private fun isSafeInlineMimeType(contentType: ContentType): Boolean {
    val mime = contentType.withoutParameters().toString().lowercase()
    return mime in SAFE_INLINE_MIME_TYPES || mime.startsWith("video/")
}

private fun clearSessionCookie(call: ApplicationCall) {
    call.response.cookies.append(
        name = SESSION_COOKIE_NAME,
        value = "",
        path = "/",
        maxAge = 0L,
        httpOnly = true,
        extensions = mapOf("SameSite" to "Strict"),
    )
}

private fun extractAuthToken(call: ApplicationCall): String? {
    val authHeader = call.request.header(HttpHeaders.Authorization)
    if (authHeader != null) {
        val prefix = "Bearer "
        return if (authHeader.startsWith(prefix, ignoreCase = true)) {
            authHeader.substring(prefix.length).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }
    return call.request.cookies[SESSION_COOKIE_NAME]?.takeIf { it.isNotBlank() }
}

private fun normalizePath(rawPath: String): String {
    val decoded = try {
        rawPath.decodeURLPart()
    } catch (_: IllegalArgumentException) {
        rawPath
    }
    val collapsed = decoded.replace(Regex("/+"), "/")
    return if (collapsed.length > 1 && collapsed.endsWith("/")) collapsed.trimEnd('/') else collapsed
}

private fun isApiPath(normalizedPath: String): Boolean =
    normalizedPath == API_PREFIX || normalizedPath.startsWith("$API_PREFIX/")

internal fun isSafeAssetPath(segments: List<String>): Boolean =
    segments.all { segment ->
        segment.isNotEmpty() &&
            segment != "." &&
            segment != ".." &&
            !segment.contains("..") &&
            !segment.contains('\\') &&
            !segment.contains('/') &&
            !segment.contains('\u0000')
    }

private fun matchesEtag(headerValue: String, currentEtag: String): Boolean {
    val normalizedTarget = currentEtag.removePrefix("W/").trim()
    return headerValue.split(',').any { candidate ->
        val trimmed = candidate.trim()
        trimmed == "*" || trimmed.removePrefix("W/").trim() == normalizedTarget
    }
}

private fun detectZipUpload(
    buffered: BufferedInputStream,
    filename: String,
    contentTypeHeader: String?,
): Boolean {
    val lowerName = filename.lowercase()
    val lowerType = contentTypeHeader?.lowercase().orEmpty()
    if (lowerName.endsWith(".zip") || lowerType.contains("zip")) {
        return true
    }
    if (lowerName.endsWith(".csv") || lowerType.contains("text/csv")) {
        return false
    }
    buffered.mark(4)
    val magic = ByteArray(4)
    val read = buffered.read(magic)
    buffered.reset()
    return read >= 4 &&
        magic[0] == 0x50.toByte() &&
        magic[1] == 0x4B.toByte() &&
        ((magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()) ||
            (magic[2] == 0x05.toByte() && magic[3] == 0x06.toByte()))
}

private fun resolveAttachmentMimeType(declared: String?, filename: String): String {
    val normalized = declared?.substringBefore(';')?.trim()?.lowercase()
    if (!normalized.isNullOrBlank() && normalized != "application/octet-stream") {
        return normalized
    }
    return when (filename.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic" -> "image/heic"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "csv" -> "text/csv"
        else -> "application/octet-stream"
    }
}

private fun safeContentType(raw: String): ContentType =
    try {
        ContentType.parse(raw)
    } catch (_: Exception) {
        ContentType.Application.OctetStream
    }

private fun parseLimit(raw: String?): Int {
    if (raw.isNullOrBlank()) return DEFAULT_LIST_LIMIT
    val parsed = raw.toIntOrNull() ?: throw IllegalArgumentException("Invalid limit: $raw")
    require(parsed >= 0) { "limit must be non-negative" }
    return parsed.coerceAtMost(MAX_LIST_LIMIT)
}

private fun parseOffset(raw: String?): Int {
    if (raw.isNullOrBlank()) return 0
    val parsed = raw.toIntOrNull() ?: throw IllegalArgumentException("Invalid offset: $raw")
    require(parsed >= 0) { "offset must be non-negative" }
    return parsed
}

private fun parseSearchFields(raw: String?): Set<SearchField> {
    if (raw.isNullOrBlank()) return SearchField.STANDARD
    return raw.split(',').map { key ->
        requireNotNull(SearchField.fromKey(key.trim())) { "Unknown search field: $key" }
    }.toSet()
}

private fun parseBooleanQuery(raw: String): Boolean = when (raw.trim().lowercase()) {
    "true", "1" -> true
    "false", "0" -> false
    else -> throw IllegalArgumentException("Invalid boolean query parameter: $raw")
}

private fun ApplicationCall.requireParam(name: String): String =
    parameters[name]?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Missing path parameter: $name")

private fun JsonObject.requiredString(key: String): String {
    val el = this[key] ?: throw IllegalArgumentException("Missing field: $key")
    val prim = el as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' must be a string")
    if (prim is JsonNull || !prim.isString) throw IllegalArgumentException("Field '$key' must be a string")
    return prim.content
}

private fun JsonObject.nullableString(key: String): String? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' must be a string or null")
    if (!prim.isString) throw IllegalArgumentException("Field '$key' must be a string or null")
    return prim.content.takeIf { it.isNotBlank() }
}

private fun JsonObject.requiredInt(key: String): Int {
    val el = this[key] as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' must be an integer")
    if (el is JsonNull || el.isString) throw IllegalArgumentException("Field '$key' must be an integer")
    return el.intOrNull ?: throw IllegalArgumentException("Field '$key' must be an integer")
}

private fun JsonObject.nullableLong(key: String): Long? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' must be a number or null")
    if (prim.isString) throw IllegalArgumentException("Field '$key' must be a number or null")
    return prim.longOrNull ?: throw IllegalArgumentException("Field '$key' must be a number or null")
}

private fun JsonObject.requiredBoolean(key: String): Boolean {
    val el = this[key] as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' must be a boolean")
    if (el is JsonNull || el.isString) throw IllegalArgumentException("Field '$key' must be a boolean")
    return el.booleanOrNull ?: throw IllegalArgumentException("Field '$key' must be a boolean")
}

private fun JsonObject.nullableStringList(key: String): List<String>? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    val array = try {
        el.jsonArray
    } catch (_: Exception) {
        throw IllegalArgumentException("Field '$key' must be an array of strings")
    }
    return array.map { item ->
        val prim = item as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' elements must be strings")
        if (prim is JsonNull || !prim.isString) throw IllegalArgumentException("Field '$key' elements must be strings")
        prim.content
    }
}

private fun JsonObject.stringMap(key: String): Map<String, String> {
    val el = this[key] ?: throw IllegalArgumentException("Missing field: $key")
    if (el is JsonNull) return emptyMap()
    val obj = try {
        el.jsonObject
    } catch (_: Exception) {
        throw IllegalArgumentException("Field '$key' must be an object")
    }
    return obj.mapValues { (_, v) ->
        val prim = v as? JsonPrimitive ?: throw IllegalArgumentException("Field '$key' values must be strings")
        if (prim is JsonNull || !prim.isString) throw IllegalArgumentException("Field '$key' values must be strings")
        prim.content
    }
}
