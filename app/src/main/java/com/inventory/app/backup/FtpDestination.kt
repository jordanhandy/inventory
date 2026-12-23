package com.inventory.app.backup

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.time.Duration
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

private const val IMPLICIT_TLS_PORT = 990

/**
 * A folder on an FTP server, relative to the folder where the server puts the user. Each step uses its own connection,
 * so a long check between two steps cannot run into the idle limit of the server.
 */
class FtpDestination(
    private val address: ServerAddress,
    private val user: String,
    private val password: String,
    // Without a context of our own, Commons Net accepts any certificate that has not expired.
    private val tls: SSLContext = SSLContext.getDefault(),
) : BackupDestination {

    // Some servers answer with an error when a folder is empty.
    override fun list(): List<BackupFile> = connected { ftp ->
        val names = ftp.listNames() ?: if (ftp.replyCode in setOf(450, 550)) emptyArray() else throw refused(ftp)
        names.map { it.substringAfterLast('/') }.map { BackupFile(it, it) }
    }

    /** The first [write] creates the file. */
    override fun create(name: String) = BackupFile(name, name)

    override suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit) {
        val ftp = open()
        try {
            coroutineScope {
                // A blocked upload ignores cancellation, so closing the connection is what stops it.
                val closer = launch { try { awaitCancellation() } finally { ftp.drop() } }
                try {
                    guard {
                        val out = ftp.client.storeFileStream(file.name) ?: throw refused(ftp.client)
                        out.use { block(it) }
                        if (!ftp.client.completePendingCommand()) throw refused(ftp.client)
                    }
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    closer.cancel()
                }
            }
        } finally {
            ftp.drop()
        }
    }

    override fun input(file: BackupFile): InputStream {
        val ftp = open()
        val source = try {
            guard { ftp.client.retrieveFileStream(file.name) ?: throw refused(ftp.client) }
        } catch (e: Throwable) {
            ftp.drop()
            throw e
        }
        return object : FilterInputStream(source) {
            private var ended = false
            override fun read(): Int = guard { super.read().also { if (it < 0) end() } }
            override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len).also { if (it < 0) end() } }

            /** FTP does not send the size, so only the reply of the server tells the end of a file from a lost connection. */
            private fun end() {
                if (ended) return
                source.close()
                if (!ftp.client.completePendingCommand()) throw refused(ftp.client)
                ended = true
            }

            override fun close() = ftp.drop()
        }
    }

    override fun rename(file: BackupFile, name: String): BackupFile? =
        connected { ftp -> if (ftp.rename(file.name, name)) BackupFile(name, name) else null }

    override fun delete(file: BackupFile) {
        val problem = connected { ftp -> if (ftp.deleteFile(file.name)) null else refused(ftp) } ?: return
        // The reply for a missing file is the same as for a forbidden one.
        if (list().any { it.name == file.name }) throw problem
    }

    private inline fun <T> connected(block: (FTPClient) -> T): T {
        val ftp = open()
        return try { guard { block(ftp.client) } } finally { ftp.drop() }
    }

    private fun open(): Connection {
        val connection = if (address.scheme == "ftps") SecureConnection(tls, address.port == IMPLICIT_TLS_PORT) else PlainConnection()
        try {
            guard { signIn(connection.client) }
            return connection
        } catch (e: Throwable) {
            connection.drop()
            throw e
        }
    }

    private fun signIn(ftp: FTPClient) {
        if (ftp !is FTPSClient) requirePrivate(address.host, "Plain FTP works only on a private network. Use an ftps:// address.")
        ftp.controlEncoding = "UTF-8"
        ftp.connectTimeout = 15_000
        ftp.defaultTimeout = 60_000
        ftp.dataTimeout = Duration.ofSeconds(60)
        ftp.isUseEPSVwithIPv4 = true // Works behind address translation, because the reply has no address.
        encrypting(ftp) { ftp.connect(address.host, address.port ?: FTP.DEFAULT_PORT) }
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) throw refused(ftp)
        ftp.soTimeout = 120_000 // Servers may check a large upload before they answer.
        if (!ftp.login(user.ifEmpty { "anonymous" }, password)) throw BackupServerException("The server refused the user name or password")
        if (ftp is FTPSClient) {
            encrypting(ftp) {
                ftp.execPBSZ(0)
                ftp.execPROT("P") // Encrypts the files too.
            }
        }
        ftp.enterLocalPassiveMode()
        if (!ftp.setFileType(FTP.BINARY_FILE_TYPE)) throw refused(ftp)
        if (address.path.isNotEmpty() && !ftp.changeWorkingDirectory(address.path)) {
            throw BackupServerException("The folder does not exist on the server")
        }
    }

    /** Commons Net reports a refused command as an [SSLException] too, so the last reply tells it from a TLS problem. */
    private inline fun encrypting(ftp: FTPClient, step: () -> Unit) = try {
        step()
    } catch (e: SSLException) {
        if (e is SSLHandshakeException || e is SSLPeerUnverifiedException || FTPReply.isPositiveCompletion(ftp.replyCode)) throw e
        throw BackupServerException("The server does not offer an encrypted connection (FTPS)", cause = e)
    }

    private fun refused(ftp: FTPClient) = when (val code = ftp.replyCode) {
        452, 552 -> BackupServerException("The server has no free space")
        522 -> BackupServerException("The server demands TLS session reuse, which this app does not support. Turn that off on the server.")
        425 -> BackupServerException("The server could not open the connection for files. Check its passive ports.", temporary = true)
        530, 550, 553 -> BackupServerException("The server does not allow this in that folder")
        else -> BackupServerException("The server failed (error $code)", temporary = code in 400..499)
    }

    private inline fun <T> guard(request: () -> T): T = try {
        request()
    } catch (e: IOException) {
        throw serverFailure(e)
    }

    private interface Connection {
        val client: FTPClient
        val data: Socket?

        /** Closes at once, also while another thread is blocked. A clean goodbye would wait for the server. */
        fun drop() {
            runCatching { data?.close() }
            runCatching { client.disconnect() }
        }
    }

    private class PlainConnection : FTPClient(), Connection {
        override val client get() = this
        @Volatile override var data: Socket? = null

        override fun _openDataConnection_(command: String, arg: String?): Socket? = super._openDataConnection_(command, arg).also { data = it }
    }

    private class SecureConnection(tls: SSLContext, implicit: Boolean) : FTPSClient(implicit, tls), Connection {
        override val client get() = this
        @Volatile override var data: Socket? = null

        init {
            isEndpointCheckingEnabled = true
        }

        override fun _openDataConnection_(command: String, arg: String?): Socket? {
            val socket = super._openDataConnection_(command, arg) ?: return null
            data = socket
            // Commons Net does not compare the host name here, so another server could take over the files.
            val expected = (_socket_ as SSLSocket).session.peerCertificates.first()
            if ((socket as? SSLSocket)?.session?.peerCertificates?.first() != expected) {
                socket.close()
                throw SSLPeerUnverifiedException("Another certificate on the data connection")
            }
            return socket
        }
    }
}
