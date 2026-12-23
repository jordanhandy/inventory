package com.inventory.app.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inventory.app.data.InventoryDatabase
import com.inventory.app.data.InventorySnapshotStore
import com.inventory.app.data.RoomInventoryRepository
import com.inventory.app.media.LocalMediaBlobStore
import com.inventory.app.model.Attachment
import com.inventory.app.model.AttachmentKind
import com.inventory.app.model.Item
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class LocalBackupEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InventoryDatabase
    private lateinit var repo: RoomInventoryRepository
    private lateinit var blobs: LocalMediaBlobStore
    private lateinit var engine: LocalBackupEngine
    private lateinit var photoHash: String
    private var free = 500L * 1024 * 1024

    @Before fun setUp() = runBlocking {
        db = InventoryDatabase.inMemory(context)
        repo = RoomInventoryRepository(db) { 1_000L }
        blobs = LocalMediaBlobStore(temp.newFolder("files"), { free }, 0L)
        engine = LocalBackupEngine(
            snapshots = InventorySnapshotStore(context, db),
            repository = repo,
            blobStore = blobs,
            thumbnails = null,
            stagingRoot = temp.newFolder("staging"),
            appVersion = "test",
            scope = CoroutineScope(Dispatchers.Unconfined),
            kdfIterations = 1_000,
        )
        repo.upsertItem(Item(id = "drill", name = "Drill", createdAt = 1, updatedAt = 1))
        photoHash = blobs.put(ByteArrayInputStream("photo".toByteArray())).sha256
        repo.upsertAttachment(
            Attachment(
                id = "a1", itemId = "drill", sha256 = photoHash, originalFilename = "p.jpg", mimeType = "image/jpeg",
                sizeBytes = 5, kind = AttachmentKind.PHOTO, createdAt = 1, updatedAt = 1,
            ),
        )
        Unit
    }

    @After fun tearDown() = db.close()

    private suspend fun export(pass: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        engine.export(pass?.toCharArray()) { _, write -> write(out) }
        return out.toByteArray()
    }

    private suspend fun reason(bytes: ByteArray, pass: String? = null) =
        (runCatching { engine.restore(ByteArrayInputStream(bytes), pass?.toCharArray()) }.exceptionOrNull() as? BackupException)?.reason

    /** Rewrites a plain archive; [edit] maps each entry and [extra] is appended. */
    private fun rewrite(zip: ByteArray, extra: Pair<String, ByteArray>? = null, edit: (String, ByteArray) -> ByteArray? = { _, b -> b }): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                generateSequence { input.nextEntry }.forEach { e ->
                    edit(e.name, input.readBytes())?.let { z.putNextEntry(ZipEntry(e.name)); z.write(it); z.closeEntry() }
                }
            }
            extra?.let { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
        }
        return out.toByteArray()
    }

    private suspend fun wipe() {
        repo.deleteItem("drill")
        blobs.fileFor(photoHash).delete()
    }

    @Test fun `plain and encrypted backups restore items and media`() = runTest {
        for (pass in listOf(null, "secret")) {
            val bytes = export(pass)
            wipe()
            engine.restore(ByteArrayInputStream(bytes), pass?.toCharArray())
            assertEquals("Drill", repo.getItem("drill")?.name)
            assertEquals("photo", blobs.fileFor(photoHash).readText())
        }
    }

    @Test fun `tampered archives are rejected and live data survives`() = runTest {
        val zip = export()
        val cases = mapOf(
            "changed blob" to rewrite(zip) { n, b -> if (n.startsWith("media/")) "phota".toByteArray() else b },
            "oversized blob" to rewrite(zip) { n, b -> if (n.startsWith("media/")) b + b else b },
            "missing blob" to rewrite(zip) { n, b -> b.takeUnless { n.startsWith("media/") } },
            "undeclared entry" to rewrite(zip, extra = "notes.txt" to byteArrayOf(1)),
            "path traversal" to rewrite(zip, extra = "../../evil" to byteArrayOf(1)),
            "truncated" to zip.copyOf(zip.size / 2),
        )
        for ((name, bytes) in cases) {
            assertEquals(name, BackupException.Reason.DAMAGED, reason(bytes))
            assertEquals(name, "Drill", repo.getItem("drill")?.name)
        }
        assertFalse(File(temp.root.parentFile, "evil").exists())
    }

    @Test fun `newer format is rejected`() = runTest {
        val bytes = rewrite(export()) { n, b ->
            if (n == "manifest.json") b.decodeToString().replace("\"formatVersion\":1", "\"formatVersion\":2").toByteArray() else b
        }
        assertEquals(BackupException.Reason.UNSUPPORTED_VERSION, reason(bytes))
    }

    @Test fun `wrong passphrase and low storage are reported`() = runTest {
        val bytes = export("secret")
        assertEquals(BackupException.Reason.WRONG_PASSPHRASE, reason(bytes, "other"))
        free = 10L
        assertEquals(BackupException.Reason.LOW_STORAGE, reason(bytes, "secret"))
    }

    @Test fun `missing blob is reported but does not stop the backup`() = runTest {
        blobs.fileFor(photoHash).delete()
        var manifest: BackupManifest? = null
        engine.export(null) { m, write -> manifest = m; write(ByteArrayOutputStream()) }
        assertEquals(listOf(photoHash), manifest!!.missingBlobs)
    }

    @Test fun `second operation while busy is refused and staging is cleaned`() = runTest {
        engine.export(null) { _, write ->
            assertEquals(BackupException.Reason.BUSY, reason(ByteArray(0)))
            write(ByteArrayOutputStream())
        }
        assertTrue(File(temp.root, "staging").list().isNullOrEmpty())
    }

    @Test fun `a failed write leaves no finished archive behind`() = runTest {
        for (pass in listOf(null, "secret")) {
            val out = ByteArrayOutputStream()
            val result = runCatching {
                engine.export(pass?.toCharArray()) { _, write ->
                    blobs.fileFor(photoHash).delete()
                    write(out)
                }
            }
            assertTrue(result.isFailure)
            assertTrue(runCatching { engine.verify(ByteArrayInputStream(out.toByteArray()), pass?.toCharArray()) }.isFailure)
            assertFalse("ZIP directory was written", String(out.toByteArray(), Charsets.ISO_8859_1).contains("PK\u0005\u0006"))
            blobs.put(ByteArrayInputStream("photo".toByteArray()))
        }
    }

    @Test fun `cancelling stops a large write promptly`() = runBlocking {
        val hash = blobs.put(ByteArrayInputStream(ByteArray(64 * 1024 * 1024))).sha256
        repo.upsertAttachment(repo.listAttachmentsForItem("drill").single().copy(id = "a2", sha256 = hash, isPrimary = false))
        val written = AtomicLong()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            engine.export(null) { _, write ->
                write(object : OutputStream() {
                    override fun write(b: Int) = Unit
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (written.addAndGet(len.toLong()) > 1024 * 1024) started.complete(Unit)
                        LockSupport.parkNanos(20_000)
                    }
                })
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue("wrote ${written.get()}", written.get() < 32 * 1024 * 1024)
    }

    @Test fun `a bad database is rejected before any media is stored`() = runTest {
        val bad = ByteArray(4096) { 7 }
        val entry = File(temp.root, "bad").apply { writeBytes(bad) }.toBackupEntry()
        val bytes = rewrite(export()) { n, b ->
            when (n) {
                "inventory.db" -> bad
                "manifest.json" -> b.decodeToString().replace(
                    Regex("\"inventory.db\":\\{[^}]*\\}"),
                    "\"inventory.db\":{\"sha256\":\"${entry.sha256}\",\"sizeBytes\":${entry.sizeBytes}}",
                ).toByteArray()
                else -> b
            }
        }
        blobs.fileFor(photoHash).delete()
        assertEquals(BackupException.Reason.DAMAGED, reason(bytes))
        assertFalse(blobs.fileFor(photoHash).exists())
    }
}
