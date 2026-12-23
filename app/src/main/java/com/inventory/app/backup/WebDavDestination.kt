package com.inventory.app.backup

import android.util.Xml
import com.inventory.app.sync.isPrivate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Turns what the user typed into the address of a folder on a server. */
fun parseServerUrl(text: String): HttpUrl {
    val url = text.trim().trimEnd('/').toHttpUrlOrNull()
    require(url != null) { "Enter a full address, such as https://cloud.example.com/backups" }
    require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
        "Enter the address without a user name, ? or #"
    }
    return url
}

/** A folder on a WebDAV server. The ID of a file is its name, so an answer of the server cannot lead to another address. */
class WebDavDestination(private val folder: HttpUrl, user: String, password: String, private val tempDir: File) : BackupDestination {
    private val authorization = if (user.isEmpty()) null else Credentials.basic(user, password, Charsets.UTF_8)

    private fun url(name: String) = folder.newBuilder().addPathSegment(name).build()

    override fun list(): List<BackupFile> {
        val request = Request.Builder().url(url("")).header("Depth", "1").method("PROPFIND", PROPFIND.toRequestBody(XML))
        return execute(call(request)).use { response ->
            try {
                fileNames(response.body!!.byteStream()).map { BackupFile(it, it) }
            } catch (e: XmlPullParserException) {
                throw BackupServerException("This address does not answer like a WebDAV folder", cause = e)
            } catch (e: IOException) {
                throw translated(e)
            }
        }
    }

    private fun fileNames(xml: InputStream): List<String> {
        val parser = Xml.newPullParser().apply { setInput(xml, null) } // This parser reads namespaces.
        val names = mutableListOf<String>()
        var href = ""
        var isFolder = false
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return names
                XmlPullParser.START_TAG -> if (parser.namespace == "DAV:") {
                    when (parser.name) {
                        "response" -> { href = ""; isFolder = false }
                        "href" -> if (href.isEmpty()) href = parser.nextText().trim()
                        "collection" -> isFolder = true
                    }
                }
                XmlPullParser.END_TAG -> if (parser.namespace == "DAV:" && parser.name == "response" && !isFolder) {
                    folder.resolve(href)?.pathSegments?.last()?.takeIf { it.isNotEmpty() }?.let { names += it }
                }
            }
        }
    }

    /** The first [write] creates the file. */
    override fun create(name: String) = BackupFile(name, name)

    /** Some servers mishandle uploads of unknown size, so the content goes to a temporary file first. */
    override suspend fun write(file: BackupFile, block: suspend (OutputStream) -> Unit) {
        val temp = File(tempDir, "upload-${file.name.hashCode()}")
        try {
            try {
                temp.outputStream().use { block(it) }
            } catch (e: IOException) {
                if (tempDir.usableSpace > 1024 * 1024) throw e
                throw BackupServerException("The phone needs free space for one backup before it can be sent", cause = e)
            }
            val call = call(Request.Builder().url(url(file.name)).put(temp.asRequestBody(BINARY)))
            coroutineScope {
                // A blocked upload ignores cancellation, so closing the connection is what stops it.
                val closer = launch { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    execute(call).close()
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    closer.cancel()
                }
            }
        } finally {
            temp.delete()
        }
    }

    override fun input(file: BackupFile): InputStream {
        val body = execute(call(Request.Builder().url(url(file.name)))).body!!
        return object : FilterInputStream(body.byteStream()) {
            override fun read(): Int = guard { super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len) }
        }
    }

    /** Servers refuse this in many ways, for example behind a proxy. The caller then copies the file. */
    override fun rename(file: BackupFile, name: String): BackupFile? {
        val request = Request.Builder().url(url(file.name)).method("MOVE", null)
            .header("Destination", url(name).toString()).header("Overwrite", "F")
        return guard { call(request).execute() }.use { if (it.isSuccessful) BackupFile(name, name) else null }
    }

    override fun delete(file: BackupFile) {
        guard { call(Request.Builder().url(url(file.name)).delete()).execute() }.use {
            if (!it.isSuccessful && it.code != 404) throw failure(it.code)
        }
    }

    private fun call(request: Request.Builder): Call {
        authorization?.let { request.header("Authorization", it) }
        return (if (folder.isHttps) CLIENT else PLAIN_CLIENT).newCall(request.build())
    }

    private fun execute(call: Call): Response {
        val response = guard { call.execute() }
        if (response.isSuccessful) return response
        response.close()
        throw failure(response.code)
    }

    /** Android can only allow plain HTTP everywhere or nowhere, so the limit to private networks is enforced here. */
    private inline fun <T> guard(request: () -> T): T = try {
        if (!folder.isHttps && !InetAddress.getAllByName(folder.host).all(::isPrivate)) {
            throw BackupServerException("Plain HTTP works only on a private network. Use an https:// address.")
        }
        request()
    } catch (e: IOException) {
        throw translated(e)
    }

    private companion object {
        val XML = "application/xml; charset=utf-8".toMediaType()
        val BINARY = "application/octet-stream".toMediaType()
        const val PROPFIND = "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/></prop></propfind>"

        val CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                // A redirect could carry the password to another server.
                .followRedirects(false).followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
                // Servers may check or move a large upload before they answer.
                .readTimeout(120, TimeUnit.SECONDS)
                .build()
        }

        /** Through a proxy, an unencrypted password would leave the private network. */
        val PLAIN_CLIENT: OkHttpClient by lazy { CLIENT.newBuilder().proxy(Proxy.NO_PROXY).build() }

        fun failure(status: Int) = when (status) {
            in 300..399 -> BackupServerException("This address forwards to another one. Enter the final address.")
            401 -> BackupServerException("The server refused the user name or password")
            403 -> BackupServerException("The server does not allow this in that folder")
            404, 409 -> BackupServerException("The folder does not exist on the server")
            405 -> BackupServerException("This address does not answer like a WebDAV folder")
            413 -> BackupServerException("The server refused the size of the backup. Raise its limit, or the limit of its proxy.")
            507 -> BackupServerException("The server has no free space")
            else -> BackupServerException("The server failed (error $status)", temporary = status >= 500 || status == 429)
        }

        fun translated(e: IOException): IOException = when (e) {
            is BackupServerException -> e
            is SocketTimeoutException -> BackupServerException("The server did not answer in time", temporary = true, cause = e)
            is InterruptedIOException -> throw InterruptedException()
            is UnknownHostException -> BackupServerException("The server was not found. Check the address and the network.", temporary = true, cause = e)
            is SSLHandshakeException, is SSLPeerUnverifiedException ->
                BackupServerException("The certificate of the server is not trusted", cause = e)
            else -> BackupServerException("The connection to the server failed", temporary = true, cause = e)
        }
    }
}
