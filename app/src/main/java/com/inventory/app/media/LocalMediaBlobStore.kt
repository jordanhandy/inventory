package com.inventory.app.media

import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.StoredBlob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext

class LocalMediaBlobStore(
    private val rootDir: File,
    private val freeSpaceProvider: (File) -> Long = ::defaultFreeSpace,
    private val minFreeBytes: Long = DEFAULT_MIN_FREE_BYTES,
    private val gcMinAgeMillis: Long = DEFAULT_GC_MIN_AGE_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) : MediaBlobStore {
    private val mediaDir = File(rootDir, MEDIA_DIR_NAME)
    private val thumbsDir = File(rootDir, THUMBS_DIR_NAME)
    private val tmpDir = File(rootDir, TMP_DIR_NAME)

    init {
        require(minFreeBytes >= 0L) { "minFreeBytes must be non-negative" }
    }

    override suspend fun put(input: InputStream, expectedSizeBytes: Long?): StoredBlob =
        withContext(Dispatchers.IO) {
            if (expectedSizeBytes != null) {
                require(expectedSizeBytes >= 0L) { "expectedSizeBytes must be non-negative" }
            }
            val requiredFree = safeAdd(expectedSizeBytes ?: 0L, minFreeBytes)
            val availableBefore = freeSpaceProvider(rootDir)
            if (availableBefore < requiredFree) {
                throw InsufficientStorageException(
                    "Insufficient storage: available=$availableBefore bytes, required=$requiredFree bytes",
                )
            }

            if (!tmpDir.exists() && !tmpDir.mkdirs() && !tmpDir.exists()) {
                throw InsufficientStorageException("Unable to create staging directory: $tmpDir")
            }

            val tempFile = File(tmpDir, UUID.randomUUID().toString())
            val maxWritableBytes = (availableBefore - minFreeBytes).coerceAtLeast(0L)
            val digest = MessageDigest.getInstance("SHA-256")
            var bytesWritten = 0L
            var lastRecheckAtBytes = 0L
            var moved = false

            try {
                val digestStream = DigestInputStream(input, digest)
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                FileOutputStream(tempFile).use { out ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = digestStream.read(buffer)
                        if (read == -1) break
                        bytesWritten += read
                        if (bytesWritten > maxWritableBytes) {
                            throw InsufficientStorageException(
                                "Insufficient storage while writing media: wrote=$bytesWritten bytes, max=$maxWritableBytes bytes",
                            )
                        }
                        if (bytesWritten - lastRecheckAtBytes >= FREE_SPACE_RECHECK_INTERVAL_BYTES) {
                            lastRecheckAtBytes = bytesWritten
                            val availableNow = freeSpaceProvider(rootDir)
                            if (availableNow < minFreeBytes) {
                                throw InsufficientStorageException(
                                    "Insufficient storage while writing media: available=$availableNow bytes, minFreeBytes=$minFreeBytes",
                                )
                            }
                        }
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                    out.fd.sync()
                }

                val availableAfter = freeSpaceProvider(rootDir)
                if (availableAfter < minFreeBytes) {
                    throw InsufficientStorageException(
                        "Insufficient storage after writing media: available=$availableAfter bytes, minFreeBytes=$minFreeBytes",
                    )
                }

                val sha256 = digest.digest().toLowerHex()
                val target = fileFor(sha256)
                target.parentFile?.mkdirs()
                if (target.exists()) {
                    // Refresh the age so cleanup does not remove a blob that is about to be referenced again.
                    target.setLastModified(clock())
                    tempFile.delete()
                    return@withContext StoredBlob(
                        sha256 = sha256,
                        sizeBytes = bytesWritten,
                        file = target,
                        deduplicated = true,
                    )
                }

                moveAtomically(tempFile, target)
                moved = true
                StoredBlob(
                    sha256 = sha256,
                    sizeBytes = bytesWritten,
                    file = target,
                    deduplicated = false,
                )
            } finally {
                if (!moved && tempFile.exists()) {
                    tempFile.delete()
                }
            }
        }

    override fun fileFor(sha256: String): File {
        val valid = validateSha256(sha256)
        return File(File(mediaDir, valid.take(2)), valid)
    }

    override fun thumbFileFor(sha256: String): File {
        val valid = validateSha256(sha256)
        return File(thumbsDir, "$valid.jpg")
    }

    override suspend fun deleteUnreferenced(referencedHashes: Set<String>): Int =
        withContext(Dispatchers.IO) {
            var deletedBlobs = 0
            // Recent files may belong to an upload whose database row is not written yet.
            val cutoff = clock() - gcMinAgeMillis
            if (mediaDir.exists()) {
                mediaDir.walkBottomUp().forEach { entry ->
                    if (entry == mediaDir) return@forEach
                    if (entry.isFile) {
                        if (entry.name !in referencedHashes && entry.lastModified() <= cutoff && entry.delete()) {
                            deletedBlobs++
                        }
                    } else if (entry.isDirectory && entry.list().isNullOrEmpty()) {
                        entry.delete()
                    }
                }
            }
            if (thumbsDir.exists()) {
                thumbsDir.listFiles().orEmpty().forEach { entry ->
                    if (entry.isFile && !entry.name.endsWith(".tmp") && entry.lastModified() <= cutoff) {
                        val hash = entry.name.removeSuffix(".jpg")
                        if (hash !in referencedHashes) {
                            entry.delete()
                        }
                    }
                }
            }
            deletedBlobs
        }

    override suspend fun totalMediaBytes(): Long = withContext(Dispatchers.IO) {
        directoryFileBytes(mediaDir) + directoryFileBytes(thumbsDir)
    }

    override fun availableStorageBytes(): Long = freeSpaceProvider(rootDir)

    private fun validateSha256(sha256: String): String {
        require(SHA256_REGEX.matches(sha256)) {
            "Invalid SHA-256 hash: expected 64 lowercase hex characters"
        }
        return sha256
    }

    private fun directoryFileBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        const val DEFAULT_MIN_FREE_BYTES: Long = 50L * 1024 * 1024
        const val DEFAULT_GC_MIN_AGE_MILLIS: Long = 24L * 60 * 60 * 1000
        private const val MEDIA_DIR_NAME = "media"
        private const val THUMBS_DIR_NAME = "thumbs"
        private const val TMP_DIR_NAME = "tmp"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val FREE_SPACE_RECHECK_INTERVAL_BYTES = 1024L * 1024L
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun defaultFreeSpace(dir: File): Long {
            var candidate: File? = dir.absoluteFile
            while (candidate != null && !candidate.exists()) {
                candidate = candidate.parentFile
            }
            return candidate?.usableSpace ?: 0L
        }

        private fun safeAdd(a: Long, b: Long): Long =
            if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

        private fun ByteArray.toLowerHex(): String {
            val chars = CharArray(size * 2)
            for (i in indices) {
                val value = this[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[value ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(chars)
        }
    }
}

internal fun moveAtomically(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        if (!source.renameTo(target)) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } catch (_: UnsupportedOperationException) {
        if (!source.renameTo(target)) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
