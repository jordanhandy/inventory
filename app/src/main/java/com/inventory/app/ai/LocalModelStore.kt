package com.inventory.app.ai

import com.inventory.app.model.InsufficientStorageException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

@Serializable
data class LocalModel(val name: String, val sizeBytes: Long, val sha256: String)

/** Holds one imported model. Backups never look in [dir]. The runtime keeps its prepared copy of the model in [cacheDir]. */
class LocalModelStore(private val dir: File, private val cacheDir: File, private val freeBytes: () -> Long = { dir.usableSpace }) {
    class Staged internal constructor(internal val file: File, internal val model: LocalModel)

    /** Each model has its own path: LiteRT-LM remembers prepared weights by path and would use them for the next model. */
    fun file(model: LocalModel) = File(dir, "${model.sha256.take(16)}.litertlm")
    private val info = File(dir, "model.json")
    private val part = File(dir, "import.part")

    init { part.delete() } // Left behind if the app was closed during an import.

    fun current(): LocalModel? =
        runCatching { Json.decodeFromString<LocalModel>(info.readText()) }.getOrNull()?.takeIf { file(it).exists() }

    /** Copies and checks a model without touching the one in use. */
    fun stage(input: InputStream, name: String, sizeBytes: Long?, expectedSha256: String?): Staged {
        val start = ByteArray(MAGIC.length)
        var total = 0L
        while (total < start.size) {
            val read = input.read(start, total.toInt(), start.size - total.toInt())
            if (read < 0) break
            total += read
        }
        require(start.decodeToString() == MAGIC) { "This is not a .litertlm model file" }
        dir.mkdirs()
        requireSpace(sizeBytes ?: 0)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(start)
            part.outputStream().use { out ->
                out.write(start)
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (Thread.interrupted()) throw InterruptedException()
                    // Some file providers do not report a size, so the space is checked along the way too.
                    if (sizeBytes == null) requireSpace(read.toLong())
                    out.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    total += read
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val expected = expectedSha256?.trim()?.lowercase().orEmpty()
            require(expected.isEmpty() || expected == hash) { "The SHA-256 does not match. The file has $hash" }
            return Staged(part, LocalModel(name, total, hash))
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }

    fun commit(staged: Staged): LocalModel {
        delete()
        check(staged.file.renameTo(file(staged.model))) { "Could not save the model" }
        info.writeText(Json.encodeToString(staged.model))
        return staged.model
    }

    fun delete() {
        info.delete() // First: without it the store counts as empty, even after a crash halfway.
        dir.listFiles { file -> file.extension == "litertlm" }?.forEach { it.delete() }
        cacheDir.deleteRecursively()
    }

    private fun requireSpace(bytes: Long) {
        if (freeBytes() < bytes + RESERVE_BYTES) throw InsufficientStorageException("Not enough free storage for this model")
    }

    private companion object {
        const val MAGIC = "LITERTLM"
        const val RESERVE_BYTES = 500L * 1024 * 1024
    }
}
