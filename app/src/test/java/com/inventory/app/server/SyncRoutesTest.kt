package com.inventory.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import com.inventory.app.sync.FakeMirror
import com.inventory.app.sync.TestPhone
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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
class SyncRoutesTest {
    @get:Rule val temp = TemporaryFolder()
    private val mirror = FakeMirror()
    private lateinit var phone: TestPhone
    private lateinit var pairing: PairingManager

    @Before fun setUp() {
        phone = TestPhone(ApplicationProvider.getApplicationContext<Context>(), temp.newFolder(), mirror)
        pairing = PairingManager(phone.repo)
    }

    @After fun tearDown() = phone.db.close()

    private fun testServer(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val thumbnails = object : ThumbnailGenerator {
            override suspend fun generate(sourceFile: File, thumbOutputFile: File, kind: AttachmentKind, mimeType: String) = MediaMetadata()
        }
        application {
            inventoryServerModule(
                phone.repo, phone.blobs, HomeboxImportCoordinator(phone.repo, phone.blobs, thumbnails, temp.newFolder()), pairing,
                sync = LanSync(phone.engine, phone.settings, CoroutineScope(Dispatchers.IO)),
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

    private suspend fun ApplicationTestBuilder.status(token: String) =
        client.get("/api/v1/sync/status") { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText()

    private suspend fun ApplicationTestBuilder.now(token: String) =
        client.post("/api/v1/sync/now") { header(HttpHeaders.Authorization, "Bearer $token") }

    @Test fun `both routes need a session`() = testServer {
        phone.engine.connect("https://mirror.example", "SECRET")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/sync/status").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/sync/now").status)
        assertEquals(0, mirror.deltas.size)
    }

    @Test fun `without a mirror there is nothing to start`() = testServer {
        val token = token()
        assertTrue(status(token).contains("\"configured\":false"))
        assertEquals(HttpStatusCode.UnprocessableEntity, now(token).status)
    }

    @Test fun `it starts one sync and reports it without the token or the full address`() = testServer {
        phone.engine.connect("https://mirror.example:8443/private-path", "SECRET")
        val token = token()
        val release = CompletableDeferred<Unit>()
        mirror.onHealth = { release.await() }
        val started = now(token)
        assertEquals(HttpStatusCode.Accepted, started.status)
        withTimeout(5_000) { phone.engine.running.first { it } }
        assertEquals(HttpStatusCode.Conflict, now(token).status)
        val during = status(token)
        assertTrue(during, during.contains("\"running\":true") && during.contains("\"host\":\"mirror.example\""))
        release.complete(Unit)
        withTimeout(5_000) { phone.engine.running.first { !it } }
        val after = status(token)
        assertTrue(after, after.contains("\"success\":true"))
        for (body in listOf(started.bodyAsText(), during, after)) assertFalse(body.contains("SECRET") || body.contains("private-path"))
        assertEquals(1, mirror.deltas.size)
    }
}
