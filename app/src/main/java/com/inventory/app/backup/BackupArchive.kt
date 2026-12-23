package com.inventory.app.backup

import com.inventory.app.data.InventoryDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

const val BACKUP_FORMAT_VERSION = 1
internal const val MANIFEST_NAME = "manifest.json"
internal const val DATABASE_NAME = "inventory.db"
private const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024
private val MEDIA_NAME = Regex("^media/([0-9a-f]{2})/(\\1[0-9a-f]{62})$")
private val archiveJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class BackupEntry(val sha256: String, val sizeBytes: Long)

@Serializable
data class BackupManifest(
    val formatVersion: Int = BACKUP_FORMAT_VERSION,
    val appVersion: String,
    val schemaVersion: Int,
    val syncVersion: Long,
    val createdAt: Long,
    val encrypted: Boolean,
    val entries: Map<String, BackupEntry>,
    val missingBlobs: List<String> = emptyList(),
)

internal fun mediaEntryName(sha256: String) = "media/${sha256.take(2)}/$sha256"

/** OutputStream.nullOutputStream() needs API 33. */
private object DiscardingOutputStream : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

private fun damaged(message: String, cause: Throwable? = null) =
    BackupException(BackupException.Reason.DAMAGED, message, cause)

/** Copies in blocks and stops when the thread is interrupted, so cancelling a backup takes effect. */
internal fun InputStream.copyInterruptibly(onBlock: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        if (Thread.interrupted()) throw InterruptedException()
        val n = read(buffer)
        if (n < 0) return
        onBlock(buffer, n)
    }
}

/** Does not close [out]. After a failure the archive has no ZIP directory, so it cannot pass for a finished one. */
internal fun writeArchive(out: OutputStream, manifest: BackupManifest, fileFor: (String) -> File) {
    val zip = ZipOutputStream(out)
    zip.putNextEntry(ZipEntry(MANIFEST_NAME))
    zip.write(archiveJson.encodeToString(manifest).toByteArray())
    zip.closeEntry()
    manifest.entries.keys.forEach { name ->
        // Photos and videos are already compressed.
        zip.setLevel(if (name == DATABASE_NAME) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION)
        zip.putNextEntry(ZipEntry(name))
        fileFor(name).inputStream().use { input -> input.copyInterruptibly { block, n -> zip.write(block, 0, n) } }
        zip.closeEntry()
    }
    zip.finish()
    zip.flush()
}

/**
 * Reads the whole archive and checks every declared size and checksum.
 * [target] returns where to store an entry, or null to check it without storing.
 */
internal fun readArchive(
    input: InputStream,
    passphrase: CharArray?,
    onManifest: (BackupManifest) -> Unit = {},
    target: (String) -> File?,
): BackupManifest {
    val plain = openBackupStream(input, passphrase)
    try {
        val zip = ZipInputStream(plain)
        if (zip.nextEntry?.name != MANIFEST_NAME) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP, "This file is not an Inventory backup")
        }
        val manifest = parseManifest(zip)
        onManifest(manifest)
        val seen = mutableSetOf<String>()
        while (true) {
            val name = zip.nextEntry?.name ?: break
            val expected = manifest.entries[name] ?: throw damaged("Backup contains an unexpected file")
            if (!seen.add(name)) throw damaged("Backup contains a duplicate file")
            checkEntry(zip, expected, target(name))
        }
        if (seen != manifest.entries.keys) throw damaged("Backup is incomplete")
        // Read to the end so the final encrypted chunk is authenticated.
        val drain = ByteArray(8192)
        while (plain.read(drain) >= 0) Unit
        return manifest
    } catch (e: ZipException) {
        throw damaged("Backup is damaged", e)
    } catch (e: EOFException) {
        throw damaged("Backup is incomplete", e)
    }
}

private fun parseManifest(zip: ZipInputStream): BackupManifest {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = zip.read(buffer)
        if (n < 0) break
        bytes.write(buffer, 0, n)
        if (bytes.size() > MAX_MANIFEST_BYTES) throw damaged("Backup manifest is too large")
    }
    val manifest = try {
        archiveJson.decodeFromString<BackupManifest>(bytes.toString("UTF-8"))
    } catch (e: IllegalArgumentException) {
        throw damaged("Backup manifest is unreadable", e)
    }
    if (manifest.formatVersion != BACKUP_FORMAT_VERSION || manifest.schemaVersion > InventoryDatabase.SCHEMA_VERSION) {
        throw BackupException(BackupException.Reason.UNSUPPORTED_VERSION, "Update the app to restore this backup")
    }
    if (DATABASE_NAME !in manifest.entries) throw damaged("Backup has no database")
    manifest.entries.forEach { (name, entry) ->
        val validName = name == DATABASE_NAME || MEDIA_NAME.matchEntire(name)?.groupValues?.get(2) == entry.sha256
        if (!validName || entry.sizeBytes < 0) throw damaged("Backup manifest is invalid")
    }
    return manifest
}

private fun checkEntry(zip: InputStream, expected: BackupEntry, target: File?) {
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    target?.parentFile?.mkdirs()
    (target?.outputStream() ?: DiscardingOutputStream).use { out ->
        zip.copyInterruptibly { block, n ->
            size += n
            if (size > expected.sizeBytes) throw damaged("Backup file is larger than declared")
            digest.update(block, 0, n)
            out.write(block, 0, n)
        }
    }
    if (size != expected.sizeBytes || digest.digest().toHex() != expected.sha256) throw damaged("Backup checksum does not match")
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun File.toBackupEntry(): BackupEntry {
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    inputStream().use { input ->
        input.copyInterruptibly { block, n ->
            digest.update(block, 0, n)
            size += n
        }
    }
    return BackupEntry(digest.digest().toHex(), size)
}
