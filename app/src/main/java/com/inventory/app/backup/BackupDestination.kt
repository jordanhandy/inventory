package com.inventory.app.backup

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

class BackupFile(val id: String, val name: String)

interface BackupDestination {
    fun list(): List<BackupFile>
    fun create(name: String): BackupFile
    fun output(file: BackupFile): OutputStream
    fun input(file: BackupFile): InputStream

    /** Returns null when the provider cannot rename. */
    fun rename(file: BackupFile, name: String): BackupFile?
    fun delete(file: BackupFile)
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

    override fun output(file: BackupFile): OutputStream =
        resolver.openOutputStream(uri(file), "w") ?: throw IOException("Could not write to the backup folder")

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
