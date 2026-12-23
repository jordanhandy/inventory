package com.inventory.app.backup

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

class BackupFile(val id: String, val name: String)

interface BackupDestination {
    fun list(): List<BackupFile>
    fun create(name: String): BackupFile

    /** Stores what [block] writes. If [block] fails, the file is incomplete or missing. */
    suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit)
    fun input(file: BackupFile): InputStream

    /** Returns null when the provider cannot rename. */
    fun rename(file: BackupFile, name: String): BackupFile?
    fun delete(file: BackupFile)
}

/** Its message is shown to the user, so it must not contain a password or an address. */
class BackupServerException(message: String, val temporary: Boolean = false, cause: Throwable? = null) : IOException(message, cause)

/** Does everything a backup needs with a small file, so a wrong setting shows up now and not at night. */
suspend fun BackupDestination.check() {
    val content = ByteArray(32).also(SecureRandom()::nextBytes)
    val name = "inventory-test-${newBackupId()}"
    var file = create(name)
    try {
        write(file) { it.write(content) }
        if (list().none { it.name == name } || !input(file).use { it.readBytes() }.contentEquals(content)) {
            throw BackupServerException("The server did not return the test file as it was sent")
        }
        rename(file, "$name-2")?.let { file = it }
    } catch (e: Exception) {
        runCatching { delete(file) }
        throw e
    }
    delete(file)
}

class SafBackupDestination(private val resolver: ContentResolver, private val tree: Uri) : BackupDestination {
    private val rootId = DocumentsContract.getTreeDocumentId(tree)

    private fun uri(file: BackupFile): Uri = Uri.parse(file.id)

    override fun list(): List<BackupFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("Backup folder is unavailable")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                    add(BackupFile(doc.toString(), it.getString(1).orEmpty()))
                }
            }
        }
    }

    override fun create(name: String): BackupFile {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: throw IOException("Could not create a file in the backup folder")
        return BackupFile(doc.toString(), name)
    }

    override suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit) =
        (resolver.openOutputStream(uri(file), "w") ?: throw IOException("Could not write to the backup folder")).use { block(it) }

    override fun input(file: BackupFile): InputStream =
        resolver.openInputStream(uri(file)) ?: throw IOException("Could not read from the backup folder")

    override fun rename(file: BackupFile, name: String): BackupFile? = try {
        DocumentsContract.renameDocument(resolver, uri(file), name)?.let { BackupFile(it.toString(), name) }
    } catch (e: SecurityException) {
        throw e
    } catch (_: Exception) {
        null // Providers signal "cannot rename" in different ways. The caller falls back to copying.
    }

    override fun delete(file: BackupFile) {
        DocumentsContract.deleteDocument(resolver, uri(file))
    }
}
