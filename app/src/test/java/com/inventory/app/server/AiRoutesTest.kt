package com.inventory.app.server

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.ai.AiException
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.ai.AiSettingsStore
import com.inventory.app.ai.Availability
import com.inventory.app.ai.FakeCloud
import com.inventory.app.ai.FakeOnDevice
import com.inventory.app.ai.InventoryRetriever
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import com.inventory.app.model.Location
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AiRoutesTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var settings: AiSettingsStore
    private lateinit var pairing: PairingManager
    private val local = FakeOnDevice()
    private val cloud = FakeCloud()
    private var now = 1_000_000L

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repo = RoomInventoryRepository(db)
        settings = AiSettingsStore(db.syncMetaDao())
        pairing = PairingManager(repo)
        repo.upsertLocation(Location(id = "g", name = "Garage", createdAt = 1, updatedAt = 1))
        repo.upsertItem(Item(id = "d", name = "Drill", locationId = "g", serialNumber = "SN-1234", createdAt = 1, updatedAt = 1))
        Unit
    }

    @After fun tearDown() = db.close()

    private fun testServer(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            val blobs = LocalMediaBlobStore(temp.newFolder(), { 1L shl 40 }, 0L)
            val thumbs = object : ThumbnailGenerator {
                override suspend fun generate(sourceFile: File, thumbOutputFile: File, kind: AttachmentKind, mimeType: String) = MediaMetadata()
            }
            inventoryServerModule(
                repository = repo, blobStore = blobs, pairingManager = pairing, clock = { now },
                importCoordinator = HomeboxImportCoordinator(repo, blobs, thumbs, temp.newFolder()),
                ai = AiQueryEngine(InventoryRetriever(repo), settings, listOf(local, cloud)),
            )
        }
        block()
    }

    private suspend fun ApplicationTestBuilder.token(): String {
        val body = client.post("/api/v1/auth/pair") {
            contentType(ContentType.Application.Json)
            setBody("""{"pin":"${pairing.currentPin().pin}","clientLabel":"t"}""")
        }.bodyAsText()
        return Json.parseToJsonElement(body).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend fun ApplicationTestBuilder.query(token: String?, body: String): HttpResponse = client.post("/api/v1/ai/query") {
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private fun useCloud() = runBlocking { settings.update { it.copy(cloudEnabled = true, providerId = "cloud") } }

    @Test fun `both routes need a session`() = testServer {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/ai/providers").status)
        assertEquals(HttpStatusCode.Unauthorized, query(null, """{"question":"drill"}""").status)
        assertTrue(local.prompts.isEmpty())
    }

    @Test fun `providers show availability and privacy`() = testServer {
        val list = Json.parseToJsonElement(
            client.get("/api/v1/ai/providers") { header(HttpHeaders.Authorization, "Bearer ${token()}") }.bodyAsText(),
        ).jsonObject.getValue("providers").jsonArray.map { it.jsonObject }
        assertEquals(listOf("local", "cloud"), list.map { it.text("id") })
        assertTrue(list[0].getValue("available").jsonPrimitive.boolean && list[0].getValue("selected").jsonPrimitive.boolean)
        assertEquals("Cloud AI is turned off", list[1].text("reason"))
        assertFalse(list[1].getValue("onDevice").jsonPrimitive.boolean)
    }

    @Test fun `an on-device question is answered at once with links`() = testServer {
        val result = query(token(), """{"question":"where is my drill"}""").json()
        assertEquals("It is here [#1]", result.text("answer"))
        val citation = result.getValue("citations").jsonArray.single().jsonObject
        assertEquals(listOf("1", "d", "Drill", "g", "Garage"), listOf("ref", "itemId", "name", "locationId", "location").map { citation.text(it) })
        assertFalse("confirmToken" in result)
    }

    @Test fun `earlier turns are included`() = testServer {
        query(token(), """{"question":"drill","history":[{"question":"old question","answer":"old answer"}]}""")
        assertTrue(local.prompts.single().user.contains("old answer"))
    }

    @Test fun `a cloud question returns a preview first and then sends exactly that`() = testServer {
        useCloud()
        val token = token()
        val preview = query(token, """{"question":"drill"}""").json()
        assertTrue(cloud.prompts.isEmpty())
        assertFalse("answer" in preview)
        assertTrue(preview.text("preview").contains("[SERIAL_1]"))
        assertFalse(preview.text("preview").contains("SN-1234"))
        assertEquals("1", preview.getValue("redactions").jsonObject.text("serial numbers"))

        val body = """{"confirmToken":"${preview.text("confirmToken")}"}"""
        val answer = query(token, body).json()
        assertEquals("Serial SN-1234 [#1]", answer.text("answer"))
        assertTrue(preview.text("preview").contains(cloud.prompts.single().user))
        assertEquals("Serial (hidden) [#1]", answer.getValue("sent").jsonObject.text("answer"))
        assertEquals(HttpStatusCode.Gone, query(token, body).status)
        assertEquals(1, cloud.prompts.size)
    }

    @Test fun `a preview expires and belongs to one browser`() = testServer {
        useCloud()
        val token = token()
        val first = query(token, """{"question":"drill"}""").json().text("confirmToken")
        assertEquals(HttpStatusCode.Gone, query(token(), """{"confirmToken":"$first"}""").status)
        now += 11 * 60_000
        assertEquals(HttpStatusCode.Gone, query(token, """{"confirmToken":"$first"}""").status)
        assertTrue(cloud.prompts.isEmpty())
    }

    @Test fun `provider errors never look like a lost session`() = testServer {
        useCloud()
        runBlocking { settings.update { it.copy(confirmBeforeSend = false) } }
        val token = token()
        for ((reason, status) in mapOf(
            AiException.Reason.BAD_KEY to HttpStatusCode.BadGateway,
            AiException.Reason.RATE_LIMITED to HttpStatusCode.TooManyRequests,
            AiException.Reason.TIMEOUT to HttpStatusCode.GatewayTimeout,
            AiException.Reason.OFFLINE to HttpStatusCode.ServiceUnavailable,
        )) {
            cloud.chunks = flow { throw AiException(reason, "why") }
            val response = query(token, """{"question":"drill"}""")
            assertEquals(status, response.status)
            assertEquals(reason.name.lowercase(), response.json().text("code"))
        }
        cloud.available = Availability.Unavailable("No API key is saved")
        assertEquals(HttpStatusCode.ServiceUnavailable, query(token, """{"question":"drill"}""").status)
        assertEquals(HttpStatusCode.BadRequest, query(token, """{"question":" "}""").status)
    }
}
