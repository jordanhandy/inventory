package com.inventory.app.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class FakeSecretStore : SecretStore {
    val values = mutableMapOf<String, String>()
    override fun get(name: String) = values[name]
    override fun put(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
}

class FakeBackupEngine : BackupEngine {
    var failure: Exception? = null
    var verifyFailure: Exception? = null
    var onVerify: suspend () -> Unit = {}
    var damaged: ByteArray? = null
    var lastPassphrase: String? = null
    var restored: ByteArray? = null
    val manifest = BackupManifest(appVersion = "t", schemaVersion = 1, syncVersion = 1, createdAt = 1, encrypted = false, entries = emptyMap())
    override suspend fun export(passphrase: CharArray?, sink: suspend (BackupManifest, suspend (OutputStream) -> Unit) -> Unit): BackupManifest {
        lastPassphrase = passphrase?.concatToString()
        sink(manifest) { out -> out.write("backup".toByteArray()); failure?.let { throw it }; out.close() }
        return manifest
    }
    override suspend fun verify(input: InputStream, passphrase: CharArray?) = manifest.also { onVerify()
        val bytes = input.readBytes()
        if (damaged?.contentEquals(bytes) == true) throw BackupException(BackupException.Reason.DAMAGED, "damaged")
        verifyFailure?.let { throw it } }
    override suspend fun restore(input: InputStream, passphrase: CharArray?): BackupManifest {
        failure?.let { throw it }
        lastPassphrase = passphrase?.concatToString()
        restored = input.readBytes()
        return manifest
    }
    override suspend fun restoreDatabase(build: suspend (File) -> Unit, beforeCommit: suspend () -> Unit) = error("not used")
}

class FakeDestination(val canRename: Boolean = true) : BackupDestination {
    val files = linkedMapOf<String, ByteArray>()
    override fun list() = files.keys.map { BackupFile(it, it) }
    override fun create(name: String) = BackupFile(name, name).also { files[name] = ByteArray(0) }
    override suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit) {
        files[file.id] = ByteArrayOutputStream().also { block(it) }.toByteArray()
    }
    override fun input(file: BackupFile): InputStream = ByteArrayInputStream(files.getValue(file.id))
    override fun rename(file: BackupFile, name: String): BackupFile? {
        if (!canRename) return null
        files[name] = files.remove(file.id)!!
        return BackupFile(name, name)
    }
    override fun delete(file: BackupFile) { files.remove(file.id) }
}
