package com.inventory.app.backup

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mserref.NtStatus
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** A folder in an SMB share. The first part of the path is the share. Each step uses its own connection, as with FTP. */
class SmbDestination(private val address: ServerAddress, user: String, password: String) : BackupDestination {
    private val share = address.path.substringBefore('/')
    private val folder = address.path.substringAfter('/', "").replace('/', '\\')
    private val login = AuthenticationContext(user.substringAfter('\\'), password.toCharArray(), user.substringBefore('\\', "").ifEmpty { null })

    private fun path(name: String) = if (folder.isEmpty()) name else "$folder\\$name"

    override fun list(): List<BackupFile> = connected { disk ->
        disk.list(folder)
            .filter { !EnumWithValue.EnumUtils.isSet(it.fileAttributes, FileAttributes.FILE_ATTRIBUTE_DIRECTORY) }
            .map { BackupFile(it.fileName, it.fileName) }
    }

    /** The first [write] creates the file. */
    override fun create(name: String) = BackupFile(name, name)

    override suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit) {
        val session = open()
        try {
            coroutineScope {
                // A blocked upload ignores cancellation, so closing the connection is what stops it.
                val closer = launch { try { awaitCancellation() } finally { session.drop() } }
                try {
                    guard {
                        val target = session.disk.file(file.name, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_OVERWRITE_IF)
                        target.outputStream.use { block(it) }
                        target.close()
                    }
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    closer.cancel()
                }
            }
        } finally {
            session.drop()
        }
    }

    override fun input(file: BackupFile): InputStream {
        val session = open()
        val source = try {
            guard { session.disk.file(file.name, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN).inputStream }
        } catch (e: Throwable) {
            session.drop()
            throw e
        }
        return object : FilterInputStream(source) {
            override fun read(): Int = guard { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len) }
            override fun close() = session.drop()
        }
    }

    override fun rename(file: BackupFile, name: String): BackupFile = connected { disk ->
        disk.file(file.name, AccessMask.DELETE, SMB2CreateDisposition.FILE_OPEN).use { it.rename(path(name), false) }
        BackupFile(name, name)
    }

    override fun delete(file: BackupFile) = connected { disk -> if (disk.fileExists(path(file.name))) disk.rm(path(file.name)) }

    private fun DiskShare.file(name: String, access: AccessMask, disposition: SMB2CreateDisposition): File =
        openFile(path(name), EnumSet.of(access), null, EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ), disposition, null)

    private inline fun <T> connected(block: (DiskShare) -> T): T {
        val session = open()
        return try { guard { block(session.disk) } } finally { session.drop() }
    }

    private class Session(private val connection: Connection, val disk: DiskShare) {
        /** Closes at once, also while another thread is blocked. A clean goodbye would wait for the server. */
        fun drop() { runCatching { connection.close(true) } }
    }

    private fun open(): Session = guard {
        requirePrivate(address.host, "SMB works only on a private network")
        val connection = SMBClient(CONFIG).connect(address.host, address.port ?: SMBClient.DEFAULT_PORT)
        try {
            Session(connection, connection.authenticate(login).connectShare(share) as DiskShare)
        } catch (e: Throwable) {
            runCatching { connection.close(true) }
            throw e
        }
    }

    private inline fun <T> guard(request: () -> T): T = try {
        request()
    } catch (e: IOException) {
        throw translated(e)
    } catch (e: SMBRuntimeException) {
        throw translated(e)
    }

    private fun translated(e: Exception): IOException {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(10).toList()
        if (causes.any { it is InterruptedException }) throw InterruptedException()
        causes.firstNotNullOfOrNull { it as? SMBApiException }?.let { return refused(it) }
        return serverFailure(e as? IOException ?: IOException(e))
    }

    private fun refused(e: SMBApiException) = when (e.status) {
        NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_PASSWORD_EXPIRED, NtStatus.STATUS_ACCOUNT_DISABLED ->
            BackupServerException("The server refused the user name or password", cause = e)
        NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ->
            BackupServerException("The folder does not exist on the server", cause = e)
        NtStatus.STATUS_ACCESS_DENIED ->
            BackupServerException("The server does not allow this in that folder", cause = e)
        NtStatus.STATUS_DISK_FULL -> BackupServerException("The server has no free space", cause = e)
        else -> BackupServerException("The server failed (error 0x${e.statusCode.toString(16)})", temporary = true, cause = e)
    }

    private companion object {
        val CONFIG: SmbConfig by lazy {
            SmbConfig.builder()
                .withSigningRequired(true)
                .withEncryptData(true) // When the server supports it.
                .withAuthenticators(NtlmAuthenticator.Factory()) // Kerberos needs Java classes that Android does not have.
                .withTimeout(60, TimeUnit.SECONDS)
                .withSoTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
