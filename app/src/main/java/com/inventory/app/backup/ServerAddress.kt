package com.inventory.app.backup

import com.inventory.app.sync.isPrivate
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

private val SCHEMES = setOf("https", "http", "ftps", "ftp", "smb")

/** A folder on a server. [http] holds the same address with a scheme that OkHttp can read. */
class ServerAddress(val scheme: String, val http: HttpUrl) {
    val host get() = http.host

    /** Null means the usual port of the scheme. */
    // ponytail: an FTP server on port 80 is taken for the usual port, because OkHttp drops the port 80 of http.
    val port get() = http.port.takeIf { it != HttpUrl.defaultPort(http.scheme) }
    val path get() = http.pathSegments.filterIndexed { i, s -> s.isNotEmpty() || i < http.pathSize - 1 }.joinToString("/")

    fun sameServer(other: ServerAddress) = scheme == other.scheme && host == other.host && port == other.port

    override fun toString() = scheme + http.toString().removePrefix(http.scheme).removeSuffix("/")
}

/** Turns what the user typed into the address of a folder on a server. */
fun parseServerAddress(text: String): ServerAddress {
    val scheme = text.trim().substringBefore("://", "").lowercase()
    val http = if (scheme == "https") scheme else "http"
    val url = if (scheme in SCHEMES) "$http://${text.trim().substringAfter("://").trimEnd('/')}".toHttpUrlOrNull() else null
    require(url != null) { "Enter a full address, such as https://cloud.example.com/backups" }
    require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
        "Enter the address without a user name, ? or #"
    }
    require(url.pathSegments.none { it.any(Char::isISOControl) }) { "The address contains characters that are not allowed" }
    return ServerAddress(scheme, url).also { require(scheme != "smb" || it.path.isNotEmpty()) { "Add the name of the share, such as smb://nas/backups" } }
}

/** Android can only allow unencrypted connections everywhere or nowhere, so the limit to private networks is enforced here. */
internal fun requirePrivate(host: String, message: String) {
    if (!InetAddress.getAllByName(host).all(::isPrivate)) throw BackupServerException(message)
}

/** Library messages can contain addresses, so they are replaced. */
internal fun serverFailure(e: IOException): IOException = when (e) {
    is BackupServerException -> e
    is SocketTimeoutException -> BackupServerException("The server did not answer in time", temporary = true, cause = e)
    is InterruptedIOException -> throw InterruptedException()
    is UnknownHostException -> BackupServerException("The server was not found. Check the address and the network.", temporary = true, cause = e)
    is SSLHandshakeException, is SSLPeerUnverifiedException ->
        BackupServerException("The certificate of the server is not trusted", cause = e)
    else -> BackupServerException("The connection to the server failed", temporary = true, cause = e)
}
