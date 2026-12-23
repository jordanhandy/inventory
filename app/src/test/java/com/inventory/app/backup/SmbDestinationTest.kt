package com.inventory.app.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * No small SMB server can run inside a unit test. The tests with [samba] need SMB_TEST_SERVER, such as smb://127.0.0.1:14445,
 * with the user "me", the password "pw-test" and the shares "share", "strict" (encryption required) and "locked" (read only),
 * each with a folder "backups".
 */
class SmbDestinationTest {
    private fun samba(path: String = "share/backups", password: String = "pw-test"): SmbDestination {
        val server = System.getenv("SMB_TEST_SERVER")
        assumeTrue("SMB_TEST_SERVER is not set", server != null)
        return SmbDestination(parseServerAddress("$server/$path"), "me", password)
    }

    private fun failure(folder: BackupDestination, block: suspend (BackupDestination) -> Unit = { it.list() }) =
        assertThrows(BackupServerException::class.java) { runBlocking { block(folder) } }

    @Test fun `only private networks are contacted`() {
        val e = failure(SmbDestination(parseServerAddress("smb://93.184.215.14/x"), "me", "pw"))
        assertEquals("SMB works only on a private network", e.message)
        assertFalse(shouldRetry(e, 0))
    }

    @Test fun `a server that is off is tried again`() {
        val e = failure(SmbDestination(parseServerAddress("smb://127.0.0.1:1/x"), "me", "pw"))
        assertEquals("The connection to the server failed", e.message)
        assertTrue(shouldRetry(e, 0))
    }

    @Test fun `files can be written, listed, read, renamed and deleted`() = runBlocking {
        for (path in listOf("share/backups", "strict/backups", "share")) {
            val folder = samba(path)
            val bytes = ByteArray(5_000_000) { (it * 7).toByte() }
            val file = folder.create("a b+ü.partial")
            folder.write(file) { it.write(bytes) }
            folder.write(file) { it.write(bytes, 0, 3_000_000) }
            assertEquals(listOf("a b+ü.partial"), folder.list().map { it.name })
            assertArrayEquals(bytes.copyOf(3_000_000), folder.input(folder.list().single()).use { it.readBytes() })
            val renamed = folder.rename(file, "a b.zip")
            assertEquals(listOf("a b.zip"), folder.list().map { it.name })
            folder.delete(renamed)
            folder.delete(renamed)
            folder.check()
            assertTrue(folder.list().isEmpty())
        }
    }

    @Test fun `each problem has its own message`() {
        assertEquals("The server refused the user name or password", failure(samba(password = "wrong")).message)
        assertEquals("The folder does not exist on the server", failure(samba("gone")).message)
        assertEquals("The folder does not exist on the server", failure(samba("share/gone")).message)
        assertEquals("The server does not allow this in that folder", failure(samba("locked/backups")) { it.check() }.message)
    }

    @Test fun `stopping a backup ends the upload at once`() = runBlocking {
        val folder = samba()
        val started = CompletableDeferred<Unit>()
        val upload = launch(Dispatchers.IO) { folder.write(BackupFile("b", "b")) { it.write(1); started.complete(Unit); awaitCancellation() } }
        started.await()
        withTimeout(3000) { upload.cancelAndJoin() }
        folder.delete(BackupFile("b", "b"))
    }
}
