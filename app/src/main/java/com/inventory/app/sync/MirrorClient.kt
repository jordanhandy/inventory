package com.inventory.app.sync

import com.inventory.app.model.InsufficientStorageException
import com.inventory.app.sync.SyncException.Reason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

interface Mirror {
    suspend fun health(): MirrorHealth

    /** Returns the hashes of the files that the mirror still needs. */
    suspend fun sendDelta(delta: MirrorDelta): List<String>
    suspend fun upload(sha256: String, file: File)
    suspend fun export(): MirrorExport

    /** Returns null if the mirror does not have the file. */
    suspend fun <T : Any> download(sha256: String, consume: suspend (InputStream) -> T): T?
}

internal fun mirrorProof(token: String, nonce: String): String =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(token.toByteArray(), "HmacSHA256")) }.doFinal(nonce.toByteArray()).toHexText()

private fun ByteArray.toHexText() = joinToString("") { "%02x".format(it) }

/** Nothing here is logged, and no message repeats what the server sent: both could hold private data. */
class MirrorClient(private val base: URL, private val token: String, private val timeoutMs: Int = 120_000) : Mirror {
    @Serializable
    private class Hello(val protocol: Int = 0, val proof: String = "")

    private val lock = Mutex()
    private var checked = false

    override suspend fun health() = call("GET", "/health") { it.read(MirrorHealth.serializer()) }

    override suspend fun sendDelta(delta: MirrorDelta): List<String> {
        val body = MIRROR_JSON.encodeToString(MirrorDelta.serializer(), delta).toByteArray()
        return call("POST", "/delta", { send(body.size.toLong()) { body.inputStream() } }) { it.read(DeltaResult.serializer()) }.missingBlobHashes
    }

    override suspend fun upload(sha256: String, file: File) =
        call("PUT", "/blobs/$sha256", { send(file.length()) { file.inputStream() } }) { }

    override suspend fun export() = call("GET", "/export") { it.read(MirrorExport.serializer()) }

    override suspend fun <T : Any> download(sha256: String, consume: suspend (InputStream) -> T): T? = try {
        call("GET", "/blobs/$sha256") { connection -> connection.inputStream.use { consume(it) } }
    } catch (_: MissingException) {
        null
    }

    private class MissingException : IOException()

    /** The token goes only to a server that has proved that it knows it. On another network, the address may be a stranger's. */
    private suspend fun <T> call(method: String, path: String, write: HttpURLConnection.() -> Unit = {}, read: suspend (HttpURLConnection) -> T): T {
        lock.withLock {
            if (!checked) sayHello()
            checked = true
        }
        return request(method, path, { setRequestProperty("Authorization", "Bearer $token"); write() }) { connection ->
            val status = connection.responseCode
            if (status == 404 && path.startsWith("/blobs/") && method == "GET") throw MissingException()
            if (status !in 200..299) throw failure(status)
            read(connection)
        }
    }

    private suspend fun sayHello() {
        val nonce = ByteArray(32).also(SecureRandom()::nextBytes).toHexText()
        request("GET", "/hello?nonce=$nonce") { connection ->
            val status = connection.responseCode
            if (status in 300..399 || status >= 500) throw failure(status)
            val hello = if (status == 200) runCatching { connection.read(Hello.serializer()) }.getOrNull() else null
            if (hello == null || !MessageDigest.isEqual(hello.proof.toByteArray(), mirrorProof(token, nonce).toByteArray())) {
                throw SyncException(Reason.WRONG_SERVER, "This server does not know the sync token. Check the address and the token.")
            }
            if (hello.protocol != MIRROR_PROTOCOL) throw SyncException(Reason.WRONG_SERVER, "The mirror and this app have different versions. Update both.")
        }
    }

    private suspend fun <T> request(method: String, path: String, write: HttpURLConnection.() -> Unit = {}, read: suspend (HttpURLConnection) -> T): T =
        withContext(Dispatchers.IO) {
            requireAllowed(base)
            val connection = URL("$base/sync/v1$path").openConnection() as HttpURLConnection
            coroutineScope {
                // A blocked read ignores cancellation, so closing the socket is what stops it.
                val closer = launch { try { awaitCancellation() } finally { connection.disconnect() } }
                try {
                    connection.requestMethod = method
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = minOf(timeoutMs, 15_000)
                    connection.readTimeout = timeoutMs
                    connection.useCaches = false
                    connection.write()
                    read(connection)
                } catch (e: MissingException) {
                    throw e
                } catch (e: InsufficientStorageException) { // From the reader, not from the network.
                    throw e
                } catch (e: SerializationException) {
                    throw SyncException(Reason.FAILED, "The mirror gave an answer that this app does not understand", e)
                } catch (e: IOException) {
                    ensureActive()
                    throw when (e) {
                        is SSLHandshakeException, is SSLPeerUnverifiedException ->
                            SyncException(Reason.BAD_ADDRESS, "The mirror's security certificate is not trusted", e)
                        else -> SyncException(Reason.OFFLINE, "Could not reach the mirror. It is tried again later.", e)
                    }
                } finally {
                    closer.cancel()
                }
            }
        }

    private fun HttpURLConnection.send(size: Long, open: () -> InputStream) {
        doOutput = true
        setFixedLengthStreamingMode(size)
        setRequestProperty("Content-Type", "application/octet-stream")
        try {
            open().use { input -> outputStream.use { input.copyTo(it) } }
        } catch (e: IOException) {
            // A server that refuses early closes the upload. Its status says more than the broken connection.
            val status = runCatching { responseCode }.getOrDefault(-1)
            throw if (status >= 300) failure(status) else e
        }
    }

    private fun <T> HttpURLConnection.read(type: DeserializationStrategy<T>): T =
        MIRROR_JSON.decodeFromString(type, inputStream.use { it.readBytes() }.decodeToString())

    private fun failure(status: Int) = when (status) {
        in 300..399 -> SyncException(Reason.BAD_ADDRESS, "This address forwards to another one. Enter the final address.")
        401 -> SyncException(Reason.BAD_TOKEN, "The mirror rejected the sync token")
        409 -> SyncException(Reason.CONFLICT, "The mirror holds another inventory")
        413 -> SyncException(Reason.TOO_LARGE, "The mirror refused the size of the update. Raise its limits, or the limit of its proxy.")
        507 -> SyncException(Reason.LOW_STORAGE, "The mirror has no free storage")
        else -> SyncException(Reason.FAILED, "The mirror failed (error $status)")
    }
}
