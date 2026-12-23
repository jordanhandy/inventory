package com.inventory.app.server

import androidx.test.core.app.ApplicationProvider
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.FakeBackupEngine
import com.inventory.app.backup.LocalBackupEngine
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupManifest
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.MediaMetadata
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Uses a real socket, because the in-memory test host hides how uploads and downloads break off. */
@RunWith(RobolectricTestRunner::class)
class BackupRoutesHttpTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var blobs: LocalMediaBlobStore
    private lateinit var pairing: PairingManager

    @Before fun setUp() {
        db = InventoryDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repo = RoomInventoryRepository(db)
        blobs = LocalMediaBlobStore(temp.newFolder("files"), { 1L shl 40 }, 0L)
        pairing = PairingManager(repo)
    }

    @After fun tearDown() = db.close()

    private fun withServer(engine: BackupEngine, block: (String, String) -> Unit) = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            inventoryServerModule(
                repository = repo,
                blobStore = blobs,
                importCoordinator = HomeboxImportCoordinator(
                    repo, blobs,
                    object : ThumbnailGenerator {
                        override suspend fun generate(sourceFile: File, thumbOutputFile: File, kind: AttachmentKind, mimeType: String) =
                            MediaMetadata()
                    },
                    temp.newFolder("imports"),
                ),
                pairingManager = pairing,
                backups = LanBackups(engine, BackupSettingsStore(db.syncMetaDao())),
            )
        }.start(wait = false)
        try {
            val token = (pairing.pair(pairing.currentPin().pin, "t", "127.0.0.1") as PairResult.Success).token
            block("http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/backups", token)
        } finally {
            server.stop(0, 200)
        }
    }

    private fun post(url: String, token: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
        }

    private fun upload(url: String, token: String, file: ByteArray, confirm: Boolean = true, path: String = "/restore", name: String = "b"): Pair<Int, String> {
        val c = post("$url$path", token)
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=XX")
        c.setChunkedStreamingMode(64 * 1024)
        c.outputStream.use { out ->
            if (confirm) out.write("--XX\r\nContent-Disposition: form-data; name=\"confirm\"\r\n\r\ntrue\r\n".toByteArray())
            out.write("--XX\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\n\r\n".toByteArray())
            out.write(file)
            out.write("\r\n--XX--\r\n".toByteArray())
        }
        return c.responseCode to (c.errorStream ?: c.inputStream).bufferedReader().readText()
    }

    @Test fun `rejecting a large upload early still reports the real reason`() {
        val engine = LocalBackupEngine(
            InventorySnapshotStore(ApplicationProvider.getApplicationContext(), db), repo, blobs, null,
            temp.newFolder("staging"), "t", CoroutineScope(Dispatchers.Unconfined),
        )
        withServer(engine) { url, token ->
            val encrypted = "INVBKUP1".toByteArray() + ByteArray(8 * 1024 * 1024)
            upload(url, token, encrypted).let { (code, body) ->
                assertEquals(422, code)
                assertTrue(body, body.contains("passphrase_required"))
            }
            upload(url, token, ByteArray(8 * 1024 * 1024)).let { (code, body) ->
                assertEquals(422, code)
                assertTrue(body, body.contains("not_a_backup"))
            }
            assertEquals(400, upload(url, token, ByteArray(8 * 1024 * 1024), confirm = false).first)
        }
    }

    @Test fun `a refused Homebox import reports the real reason`() = withServer(FakeBackupEngine()) { url, token ->
        fun zip(name: String, bytes: ByteArray) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.setLevel(0); it.putNextEntry(ZipEntry(name)); it.write(bytes); it.closeEntry() }
        }.toByteArray()
        val large = ByteArray(8 * 1024 * 1024)
        fun import(file: ByteArray) = upload(url.removeSuffix("/backups"), token, file, confirm = false, path = "/import/homebox/preview", name = "export.zip")
        listOf(
            zip("notes.txt", ByteArray(10)) to "does not contain a Homebox",
            zip("notes.txt", large) to "does not contain a Homebox",
            zip("../evil", large) to "escapes target directory",
        ).forEach { (file, reason) ->
            val (code, body) = import(file)
            assertEquals(400, code)
            assertTrue("$reason: $body", body.contains(reason))
        }
    }

    @Test fun `an upload waits for its reader instead of filling the memory`() {
        val sent = AtomicLong()
        var sentWhileNotReading = 0L
        val engine = object : BackupEngine by FakeBackupEngine() {
            override suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest {
                input.read()
                delay(1_500)
                sentWhileNotReading = sent.get()
                throw IllegalArgumentException("done")
            }
        }
        withServer(engine) { url, token ->
            val c = post("$url/restore", token)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=XX")
            c.setChunkedStreamingMode(64 * 1024)
            val block = ByteArray(1024 * 1024)
            c.outputStream.use { out ->
                out.write("--XX\r\nContent-Disposition: form-data; name=\"confirm\"\r\n\r\ntrue\r\n".toByteArray())
                out.write("--XX\r\nContent-Disposition: form-data; name=\"file\"; filename=\"b\"\r\n\r\n".toByteArray())
                repeat(100) { out.write(block); sent.addAndGet(block.size.toLong()) }
                out.write("\r\n--XX--\r\n".toByteArray())
            }
            assertEquals(400, c.responseCode)
        }
        assertTrue("$sentWhileNotReading bytes were taken in", sentWhileNotReading < 32L * 1024 * 1024)
    }

    @Test fun `an export that fails midway is a failed download`() {
        val engine = FakeBackupEngine().apply { failure = IOException("disk error") }
        withServer(engine) { url, token ->
            val c = post("$url/export", token)
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("passphrase=".toByteArray()) }
            val result = runCatching { check(c.responseCode == 200); c.inputStream.readBytes() }
            assertTrue("download looked complete", result.exceptionOrNull() is IOException)
        }
    }
}
