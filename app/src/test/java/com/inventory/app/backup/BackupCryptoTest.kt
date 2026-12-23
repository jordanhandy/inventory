package com.inventory.app.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random

class BackupCryptoTest {
    private val pass = "correct horse".toCharArray()

    private fun encrypt(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> EncryptingOutputStream(out, pass, 1_000).use { it.write(data) } }.toByteArray()

    private fun reasonOf(bytes: ByteArray, p: CharArray?): BackupException.Reason? =
        (runCatching { openBackupStream(ByteArrayInputStream(bytes), p).readBytes() }
            .exceptionOrNull() as? BackupException)?.reason

    @Test fun `round trips empty, exact-chunk and multi-chunk data`() {
        for (size in listOf(0, 1, CHUNK_BYTES, CHUNK_BYTES + 1, 2 * CHUNK_BYTES, 2 * CHUNK_BYTES + 77)) {
            val data = Random(size).nextBytes(size)
            assertArrayEquals("size $size", data, openBackupStream(ByteArrayInputStream(encrypt(data)), pass).readBytes())
        }
    }

    @Test fun `wrong and missing passphrases have distinct reasons`() {
        val bytes = encrypt(ByteArray(10))
        assertEquals(BackupException.Reason.WRONG_PASSPHRASE, reasonOf(bytes, "nope".toCharArray()))
        assertEquals(BackupException.Reason.PASSPHRASE_REQUIRED, reasonOf(bytes, null))
    }

    @Test fun `truncation at a chunk boundary is detected`() {
        val bytes = encrypt(ByteArray(2 * CHUNK_BYTES + 5))
        val cut = bytes.copyOf(HEADER_BYTES + 2 * (CHUNK_BYTES + TAG_BYTES))
        assertEquals(BackupException.Reason.DAMAGED, reasonOf(cut, pass))
    }

    @Test fun `reordered chunks are detected`() {
        val bytes = encrypt(ByteArray(3 * CHUNK_BYTES))
        val c = CHUNK_BYTES + TAG_BYTES
        val first = bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + c)
        val swapped = bytes.clone()
        bytes.copyInto(swapped, HEADER_BYTES, HEADER_BYTES + c, HEADER_BYTES + 2 * c)
        first.copyInto(swapped, HEADER_BYTES + c)
        assertNotNull(reasonOf(swapped, pass))
    }

    @Test fun `absurd iteration count is rejected`() {
        val bytes = encrypt(ByteArray(1))
        ByteBuffer.wrap(bytes).putInt(8 + SALT_BYTES, Int.MAX_VALUE)
        assertEquals(BackupException.Reason.DAMAGED, reasonOf(bytes, pass))
    }

    @Test fun `non-backup input is rejected`() {
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reasonOf("hello world".toByteArray(), null))
    }
}
