package com.inventory.app.sync

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.UnknownHostException

/** Turns what the user typed into the base address of a mirror, without a slash at the end. */
fun parseMirrorUrl(text: String): URL {
    val uri = try {
        URI(text.trim().trimEnd('/'))
    } catch (_: URISyntaxException) {
        null
    }
    val scheme = uri?.scheme?.lowercase()
    require(uri != null && scheme in setOf("http", "https") && !uri.host.isNullOrEmpty() && uri.port in -1..65535) {
        "Enter a full address, such as https://mirror.example.com"
    }
    require(uri.userInfo == null && uri.query == null && uri.fragment == null) { "Enter the address without a user name, ? or #" }
    return URI(scheme, null, uri.host, uri.port, uri.path, null, null).toURL()
}

/**
 * Android can only allow plain HTTP everywhere or nowhere, so the limit to private networks is enforced here. A name must
 * resolve to private addresses only.
 */
internal fun requireAllowed(url: URL, resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }) {
    if (url.protocol == "https") return
    val addresses = try {
        resolve(url.host.removeSurrounding("[", "]"))
    } catch (e: UnknownHostException) {
        throw SyncException(SyncException.Reason.OFFLINE, "Could not find the mirror. Check the address and the network.", e)
    }
    if (addresses.isEmpty() || !addresses.all(::isPrivate)) {
        throw SyncException(SyncException.Reason.BAD_ADDRESS, "Plain HTTP works only on a private network. Use an https:// address.")
    }
}

internal fun isPrivate(address: InetAddress): Boolean {
    if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
    val first = address.address[0].toInt() and 0xff
    val second = address.address[1].toInt() and 0xff
    return if (address is Inet4Address) {
        address.isSiteLocalAddress || first == 100 && second in 64..127 // Tailscale and carrier networks.
    } else {
        first and 0xfe == 0xfc // Unique local addresses.
    }
}
