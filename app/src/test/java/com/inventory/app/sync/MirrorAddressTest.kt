package com.inventory.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class MirrorAddressTest {
    private fun address(text: String) = InetAddress.getByName(text)
    private fun reason(url: String, vararg resolved: String) = runCatching {
        requireAllowed(parseMirrorUrl(url)) { resolved.map(::address) }
    }.exceptionOrNull()?.let { (it as SyncException).reason }

    @Test fun `addresses are cleaned up`() {
        assertEquals("https://mirror.example.com", parseMirrorUrl("  https://mirror.example.com/ ").toString())
        assertEquals("https://example.com:8443/inventory", parseMirrorUrl("HTTPS://example.com:8443/inventory//").toString())
        assertEquals("http://192.168.1.5:8080", parseMirrorUrl("http://192.168.1.5:8080").toString())
        assertEquals("http://[fd00::1]:8080", parseMirrorUrl("http://[fd00::1]:8080/").toString())
    }

    @Test fun `unusable addresses are refused with an explanation`() {
        for (text in listOf("", "mirror.example.com", "ftp://x", "https://", "https://user:pw@example.com", "https://x/?a=1", "https://x/#a", "http://a b", "file:///etc", "https://x:99999")) {
            val e = assertThrows(text, IllegalArgumentException::class.java) { parseMirrorUrl(text) }
            assertTrue(e.message!!.startsWith("Enter"))
        }
    }

    @Test fun `plain HTTP works only for private addresses`() {
        for (ip in listOf("10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.1.5", "127.0.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.254",
            "::1", "fe80::1", "fd7a:115c:a1e0::1", "fc00::1", "::ffff:192.168.1.5")) assertEquals(ip, null, reason("http://box", ip))
        for (ip in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "100.63.0.1", "100.128.0.1", "192.169.0.1", "0.0.0.0", "2001:4860::1", "::ffff:8.8.8.8"))
            assertEquals(ip, SyncException.Reason.BAD_ADDRESS, reason("http://box", ip))
    }

    @Test fun `one public address is enough to refuse a name`() {
        assertEquals(SyncException.Reason.BAD_ADDRESS, reason("http://box", "192.168.1.5", "8.8.8.8"))
        assertEquals(SyncException.Reason.BAD_ADDRESS, reason("http://box"))
    }

    @Test fun `HTTPS works everywhere and an unknown name is only offline`() {
        assertEquals(null, reason("https://example.com", "8.8.8.8"))
        val e = assertThrows(SyncException::class.java) { requireAllowed(parseMirrorUrl("http://box")) { throw UnknownHostException("box") } }
        assertEquals(SyncException.Reason.OFFLINE, e.reason)
    }
}
