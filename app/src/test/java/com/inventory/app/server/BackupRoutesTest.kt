package com.inventory.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.BackupLastResult
import com.inventory.app.backup.BackupSettings
import com.inventory.app.backup.BackupTarget
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.FakeBackupEngine
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class BackupRoutesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: InventoryDatabase
    private lateinit var repository: RoomInventoryRepository
    private lateinit var blobStore: LocalMediaBlobStore
    private lateinit var importCoordinator: HomeboxImportCoordinator
    private lateinit var pairingManager: PairingManager
    private var now = 1_000_000L

    private val backupEngine = FakeBackupEngine()
    private lateinit var settings: BackupSettingsStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = InventoryDatabase.inMemory(context)
        now = 1_000_000L
        repository = RoomInventoryRepository(db) { now }
        blobStore = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("media"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
            minFreeBytes = 0L,
        )
        settings = BackupSettingsStore(db.syncMetaDao())
        importCoordinator = HomeboxImportCoordinator(
            repository = repository,
            blobStore = blobStore,
            thumbnailGenerator = object : ThumbnailGenerator {
                override suspend fun generate(sourceFile: File, thumbOutputFile: File, kind: AttachmentKind, mimeType: String) =
                    MediaMetadata()
            },
            tempDir = tempFolder.newFolder("import-staging"),
            clock = { now },
        )
        pairingManager = PairingManager(
            repository = repository,
            clock = { now },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun testServer(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                inventoryServerModule(
                    repository = repository,
                    blobStore = blobStore,
                    importCoordinator = importCoordinator,
                    pairingManager = pairingManager,
                    clock = { now },
                    backups = LanBackups(backupEngine, settings),
                )
            }
            block()
        }

    private suspend fun ApplicationTestBuilder.token(): String {
        val body = client.post("/api/v1/auth/pair") {
            contentType(ContentType.Application.Json)
            setBody("""{"pin":"${pairingManager.currentPin().pin}","clientLabel":"t"}""")
        }.bodyAsText()
        return Json.parseToJsonElement(body).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend fun ApplicationTestBuilder.restore(token: String?, fields: List<Pair<String, String>>, file: ByteArray) =
        client.post("/api/v1/backups/restore") {
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            setBody(MultiPartFormDataContent(formData {
                fields.forEach { (k, v) -> append(k, v) }
                append("file", file, Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"b.zip\"") })
            }))
        }

    @Test fun `all routes need a session`() = testServer {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/backups/status").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/backups/export").status)
        assertEquals(HttpStatusCode.Unauthorized, restore(null, listOf("confirm" to "true"), byteArrayOf(1)).status)
        assertNull(backupEngine.restored)
    }

    @Test fun `status hides the folder uri`() = testServer {
        settings.save(BackupSettings(enabled = true, destinations = listOf(BackupTarget("a", "SECRET", "content://SECRET"), BackupTarget("b", "B", "content://b"))))
        settings.record("a", BackupLastResult(1, success = false, error = "x"))
        settings.record("b", BackupLastResult(2, success = true))
        val body = client.get("/api/v1/backups/status") { header(HttpHeaders.Authorization, "Bearer ${token()}") }.bodyAsText()
        assertFalse(body.contains("SECRET"))
        assertTrue(body, body.contains("\"destinations\":2") && body.contains("\"failed\":1"))
    }

    @Test fun `export downloads an attachment with the given passphrase`() = testServer {
        val token = token()
        val response = client.submitForm("/api/v1/backups/export", parameters { append("passphrase", "pw") }) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals("backup", response.bodyAsText())
        assertTrue(response.headers[HttpHeaders.ContentDisposition]!!.contains(".invbackup"))
        assertEquals("pw", backupEngine.lastPassphrase)
    }

    @Test fun `restore needs confirmation before the file`() = testServer {
        val token = token()
        assertEquals(HttpStatusCode.BadRequest, restore(token, emptyList(), byteArrayOf(1)).status)
        assertNull(backupEngine.restored)
        assertEquals(HttpStatusCode.OK, restore(token, listOf("confirm" to "true"), byteArrayOf(1, 2)).status)
        assertArrayEquals(byteArrayOf(1, 2), backupEngine.restored)
    }

    @Test fun `restore accepts archives over 50 MiB`() = testServer {
        val big = ByteArray(51 * 1024 * 1024)
        assertEquals(HttpStatusCode.OK, restore(token(), listOf("confirm" to "true"), big).status)
        assertEquals(big.size, backupEngine.restored!!.size)
    }

    @Test fun `engine errors map to a clear status`() = testServer {
        backupEngine.failure = BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase")
        val response = restore(token(), listOf("confirm" to "true"), byteArrayOf(1))
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertTrue(response.bodyAsText().contains("wrong_passphrase"))
    }
}
