package com.inventory.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    @Test fun `addresses are normalized`() {
        assertEquals("https://nas.example/My%20Backups", parseServerAddress(" https://NAS.example/My Backups/ ").toString())
        assertEquals("ftps://nas.example:990/a", parseServerAddress("FTPS://nas.example:990/a").toString())
        assertEquals("ftp://nas.example", parseServerAddress("ftp://nas.example/").toString())
        assertEquals(parseServerAddress("ftp://h/a b/c").toString(), parseServerAddress(parseServerAddress("ftp://h/a b/c").toString()).toString())
    }

    @Test fun `host, port and path are read`() {
        val address = parseServerAddress("ftps://nas:2121/my%20files/b")
        assertEquals(listOf("nas", 2121, "my files/b"), listOf(address.host, address.port, address.path))
        assertEquals(listOf(null, ""), parseServerAddress("ftp://nas").let { listOf(it.port, it.path) })
        assertEquals("an absolute path keeps its slash", "/srv/b", parseServerAddress("ftp://nas//srv/b").path)
    }

    @Test fun `another scheme, host or port is another server`() {
        val nas = parseServerAddress("ftps://nas/a")
        assertTrue(nas.sameServer(parseServerAddress("ftps://nas/b")))
        for (other in listOf("ftp://nas/a", "ftps://nas2/a", "ftps://nas:22/a")) assertFalse(other, nas.sameServer(parseServerAddress(other)))
    }

    @Test fun `unusable addresses are refused`() {
        for (bad in listOf("", "nas.example", "gopher://nas", "https://user:pw@nas/", "https://nas/?a=1", "ftp://nas/#a", "ftp://nas/a%0d%0aDELE b", "smb://nas")) {
            assertThrows(bad, IllegalArgumentException::class.java) { parseServerAddress(bad) }
        }
    }
}
