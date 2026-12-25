package com.inventory.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxCsvParser
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import com.inventory.app.model.Location
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import java.io.File
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
class LanExportAndCurrencyRoutesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private lateinit var blobStore: LocalMediaBlobStore
    private lateinit var importCoordinator: HomeboxImportCoordinator
    private lateinit var currencySettings: CurrencySettingsStore
    private lateinit var pairingManager: PairingManager
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        repository = RoomInventoryRepository(db) { 1_000_000L }
        blobStore = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("media"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
            minFreeBytes = 0L,
        )
        val thumbGenerator = object : ThumbnailGenerator {
            override suspend fun generate(
                sourceFile: File,
                thumbOutputFile: File,
                kind: AttachmentKind,
                mimeType: String,
            ): MediaMetadata = MediaMetadata()
        }
        importCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = thumbGenerator,
            tempDir = tempFolder.newFolder("imports"),
        )
        currencySettings = CurrencySettingsStore(db.syncMetaDao())
        pairingManager = PairingManager(repository, clock = { 1_000_000L })
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun getsAndUpdatesDefaultCurrencyAndExportsHomeboxCsv() = testApplication {
        application {
            inventoryServerModule(
                repository = repository,
                blobStore = blobStore,
                importCoordinator = importCoordinator,
                pairingManager = pairingManager,
                currencySettings = currencySettings,
            )
        }

        val pin = pairingManager.currentPin().pin
        val pairResp = client.post("/api/v1/auth/pair") {
            contentType(ContentType.Application.Json)
            setBody("""{"pin":"$pin","label":"test"}""")
        }
        assertEquals(HttpStatusCode.OK, pairResp.status)
        val token = json.parseToJsonElement(pairResp.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content

        // Default currency is USD
        val getDefault = client.get("/api/v1/settings/currency") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, getDefault.status)
        assertEquals("USD", json.parseToJsonElement(getDefault.bodyAsText()).jsonObject["defaultCurrency"]!!.jsonPrimitive.content)

        // Update to CAD
        val putCad = client.put("/api/v1/settings/currency") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"defaultCurrency":"cad"}""")
        }
        assertEquals(HttpStatusCode.OK, putCad.status)
        assertEquals("CAD", json.parseToJsonElement(putCad.bodyAsText()).jsonObject["defaultCurrency"]!!.jsonPrimitive.content)
        assertEquals("CAD", currencySettings.load())

        // Reject invalid code
        val putBad = client.put("/api/v1/settings/currency") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"defaultCurrency":"1234"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, putBad.status)

        // Seed location + item and export Homebox CSV
        val room = repository.upsertLocation(Location("loc-1", null, "Studio", createdAt = 1L, updatedAt = 1L))
        repository.upsertItem(
            Item(
                id = "it-1",
                locationId = room.id,
                name = "Camera",
                quantity = 1,
                purchasePriceCents = 899_00L,
                currency = "CAD",
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )

        val csvResp = client.get("/api/v1/export/homebox.csv") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, csvResp.status)
        assertTrue(csvResp.headers[HttpHeaders.ContentDisposition].orEmpty().contains("catalogic-homebox-export.csv"))
        val parsed = HomeboxCsvParser().parse(StringReader(csvResp.bodyAsText()))
        assertEquals(1, parsed.items.size)
        assertEquals("Camera", parsed.items.single().name)
        assertEquals(listOf("Studio"), parsed.items.single().locationPath)
        assertEquals("CAD", parsed.items.single().currency)
    }
}
