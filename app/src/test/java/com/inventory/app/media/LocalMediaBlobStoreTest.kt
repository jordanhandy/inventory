package com.inventory.app.media

import com.inventory.app.model.InsufficientStorageException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class LocalMediaBlobStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `identical content deduplicates to single sha256 blob path`() = runTest {
        val root = tempFolder.newFolder("store")
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { 500L * 1024 * 1024 },
        )
        val payload = "home-inventory-media-payload".toByteArray()
        val expectedHash = sha256Hex(payload)

        val first = store.put(ByteArrayInputStream(payload), expectedSizeBytes = payload.size.toLong())
        val second = store.put(ByteArrayInputStream(payload), expectedSizeBytes = payload.size.toLong())

        assertEquals(expectedHash, first.sha256)
        assertEquals(payload.size.toLong(), first.sizeBytes)
        assertFalse(first.deduplicated)
        assertEquals(File(root, "media/${expectedHash.take(2)}/$expectedHash"), first.file)
        assertArrayEquals(payload, first.file.readBytes())

        assertEquals(expectedHash, second.sha256)
        assertEquals(payload.size.toLong(), second.sizeBytes)
        assertTrue(second.deduplicated)
        assertEquals(first.file, second.file)

        val allMediaFiles = File(root, "media").walkTopDown().filter { it.isFile }.toList()
        assertEquals(1, allMediaFiles.size)
        assertEquals(0, File(root, "tmp").listFiles().orEmpty().size)
        assertEquals(payload.size.toLong(), store.totalMediaBytes())
    }

    @Test
    fun `stream failure cleans up staging temp file and leaves no partial blob`() = runTest {
        val root = tempFolder.newFolder("store-fail")
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { 500L * 1024 * 1024 },
        )
        val failingStream = object : InputStream() {
            private var emitted = false

            override fun read(): Int {
                val single = ByteArray(1)
                val count = read(single, 0, 1)
                return if (count == -1) -1 else single[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!emitted) {
                    emitted = true
                    val chunk = "partial-data".toByteArray()
                    chunk.copyInto(b, off)
                    return chunk.size
                }
                throw IOException("Simulated stream interruption")
            }
        }

        try {
            store.put(failingStream, expectedSizeBytes = 1024L)
            throw AssertionError("Expected IOException from failing stream")
        } catch (expected: IOException) {
            assertEquals("Simulated stream interruption", expected.message)
        }

        assertEquals(0, File(root, "tmp").walkTopDown().filter { it.isFile }.count())
        assertEquals(0, File(root, "media").walkTopDown().filter { it.isFile }.count())
    }

    @Test
    fun `low free space throws InsufficientStorageException before writing`() = runTest {
        val root = tempFolder.newFolder("store-low-space")
        val minFree = 50L * 1024 * 1024
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { minFree + 100L },
            minFreeBytes = minFree,
        )
        var readCalled = false
        val trackedStream = object : InputStream() {
            override fun read(): Int {
                readCalled = true
                return -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                readCalled = true
                return -1
            }
        }

        try {
            store.put(trackedStream, expectedSizeBytes = 200L)
            throw AssertionError("Expected InsufficientStorageException")
        } catch (_: InsufficientStorageException) {
            // Expected
        }

        assertFalse(readCalled)
        assertEquals(0, File(root, "tmp").walkTopDown().filter { it.isFile }.count())
        assertEquals(0, File(root, "media").walkTopDown().filter { it.isFile }.count())
    }

    @Test
    fun `unknown stream size exceeding free space margin throws InsufficientStorageException and cleans up`() = runTest {
        val root = tempFolder.newFolder("store-unknown-low")
        val minFree = 50L * 1024 * 1024
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { minFree + 16L },
            minFreeBytes = minFree,
        )

        try {
            store.put(ByteArrayInputStream(ByteArray(64) { 1 }), expectedSizeBytes = null)
            throw AssertionError("Expected InsufficientStorageException")
        } catch (_: InsufficientStorageException) {
            // Expected
        }

        assertEquals(0, File(root, "tmp").walkTopDown().filter { it.isFile }.count())
        assertEquals(0, File(root, "media").walkTopDown().filter { it.isFile }.count())
    }

    @Test
    fun `deleteUnreferenced removes orphan blobs and thumbs while preserving referenced blobs`() = runTest {
        val root = tempFolder.newFolder("store-gc")
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { 500L * 1024 * 1024 },
            gcMinAgeMillis = 0L,
        )

        val kept = store.put(ByteArrayInputStream("keep-me".toByteArray()))
        val orphan1 = store.put(ByteArrayInputStream("orphan-one".toByteArray()))
        val orphan2 = store.put(ByteArrayInputStream("orphan-two".toByteArray()))

        val keptThumb = store.thumbFileFor(kept.sha256).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val orphanThumb1 = store.thumbFileFor(orphan1.sha256).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(4, 5, 6))
        }
        val orphanThumbOnly = store.thumbFileFor("f".repeat(64)).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(7, 8, 9))
        }

        val deletedCount = store.deleteUnreferenced(setOf(kept.sha256))

        assertEquals(2, deletedCount)
        assertTrue(kept.file.exists())
        assertTrue(keptThumb.exists())
        assertFalse(orphan1.file.exists())
        assertFalse(orphan2.file.exists())
        assertFalse(orphanThumb1.exists())
        assertFalse(orphanThumbOnly.exists())
        assertEquals(kept.sizeBytes + keptThumb.length(), store.totalMediaBytes())
    }

    @Test
    fun `fileFor and thumbFileFor reject invalid sha256 hashes`() {
        val root = tempFolder.newFolder("store-validate")
        val store = LocalMediaBlobStore(
            rootDir = root,
            freeSpaceProvider = { 500L * 1024 * 1024 },
        )

        val invalidHashes = listOf(
            "",
            "../" + "a".repeat(61),
            "A".repeat(64),
            "g".repeat(64),
            "a".repeat(63),
            "a".repeat(65),
        )
        for (invalid in invalidHashes) {
            assertThrows(IllegalArgumentException::class.java) { store.fileFor(invalid) }
            assertThrows(IllegalArgumentException::class.java) { store.thumbFileFor(invalid) }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `deleteUnreferenced keeps temp thumbnails and recent files`() = runTest {
        var now = System.currentTimeMillis()
        val store = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("store-gc-age"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
            clock = { now },
        )
        val orphan = store.put(ByteArrayInputStream("orphan".toByteArray()))
        val tmpThumb = File(store.thumbFileFor(orphan.sha256).parentFile, ".x.jpg.1.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }

        assertEquals(0, store.deleteUnreferenced(emptySet()))
        assertTrue(orphan.file.exists())

        now += 2 * 86_400_000L
        assertEquals(1, store.deleteUnreferenced(emptySet()))
        assertFalse(orphan.file.exists())
        assertTrue(tmpThumb.exists())
    }

    @Test
    fun `re-adding an old blob protects it from cleanup`() = runTest {
        val store = LocalMediaBlobStore(
            rootDir = tempFolder.newFolder("store-gc-dedupe"),
            freeSpaceProvider = { 500L * 1024 * 1024 },
        )
        val blob = store.put(ByteArrayInputStream("same".toByteArray()))
        blob.file.setLastModified(System.currentTimeMillis() - 3 * 86_400_000L)

        store.put(ByteArrayInputStream("same".toByteArray()))

        assertEquals(0, store.deleteUnreferenced(emptySet()))
    }
}
