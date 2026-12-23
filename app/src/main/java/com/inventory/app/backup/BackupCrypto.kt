package com.inventory.app.backup

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason { PASSPHRASE_REQUIRED, WRONG_PASSPHRASE, DAMAGED, UNSUPPORTED_VERSION, NOT_A_BACKUP, BUSY, LOW_STORAGE, NOT_CONFIGURED }
}

internal const val CHUNK_BYTES = 1024 * 1024
internal const val TAG_BYTES = 16
internal const val SALT_BYTES = 16
private const val PREFIX_BYTES = 7
private const val MAX_ITERATIONS = 2_000_000
private val MAGIC = "INVBKUP1".toByteArray(Charsets.US_ASCII)
internal val HEADER_BYTES = MAGIC.size + SALT_BYTES + 4 + PREFIX_BYTES

private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
    val spec = PBEKeySpec(passphrase, salt, iterations, 256)
    try {
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    } finally {
        spec.clearPassword()
    }
}

/** Nonce = random prefix | chunk index | final flag, so reordering and truncation fail authentication. */
private fun chunkCipher(mode: Int, key: SecretKeySpec, header: ByteArray, index: Int, final: Boolean): Cipher {
    val nonce = ByteBuffer.allocate(12)
        .put(header, header.size - PREFIX_BYTES, PREFIX_BYTES)
        .putInt(index)
        .put(if (final) 1 else 0)
        .array()
    return Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        updateAAD(header)
    }
}

class EncryptingOutputStream(
    private val out: OutputStream,
    passphrase: CharArray,
    iterations: Int = 600_000,
) : OutputStream() {
    private val buffer = ByteArray(CHUNK_BYTES)
    private var used = 0
    private var index = 0
    private var closed = false
    private val header: ByteArray
    private val key: SecretKeySpec

    init {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val prefix = ByteArray(PREFIX_BYTES).also(random::nextBytes)
        header = ByteBuffer.allocate(HEADER_BYTES).put(MAGIC).put(salt).putInt(iterations).put(prefix).array()
        key = deriveKey(passphrase, salt, iterations)
        out.write(header)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var pos = off
        var left = len
        while (left > 0) {
            if (used == CHUNK_BYTES) emit(final = false)
            val n = minOf(left, CHUNK_BYTES - used)
            b.copyInto(buffer, used, pos, pos + n)
            used += n
            pos += n
            left -= n
        }
    }

    private fun emit(final: Boolean) {
        out.write(chunkCipher(Cipher.ENCRYPT_MODE, key, header, index, final).doFinal(buffer, 0, used))
        index = Math.addExact(index, 1)
        used = 0
    }

    override fun flush() = out.flush()

    /** Writes the final chunk. Skipping this leaves a file that readers reject as incomplete. */
    fun finish() {
        if (closed) return
        closed = true
        emit(final = true)
        out.flush()
    }

    override fun close() = out.use { finish() }
}

fun openBackupStream(input: InputStream, passphrase: CharArray?): InputStream {
    val source = BufferedInputStream(input, 64 * 1024)
    source.mark(MAGIC.size)
    val magic = source.readUpTo(MAGIC.size)
    source.reset()
    if (magic.contentEquals(MAGIC)) {
        if (passphrase == null || passphrase.isEmpty()) {
            throw BackupException(BackupException.Reason.PASSPHRASE_REQUIRED, "This backup is encrypted")
        }
        return DecryptingInputStream(source, passphrase)
    }
    if (magic.size >= 2 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) return source
    throw BackupException(BackupException.Reason.NOT_A_BACKUP, "This file is not an Inventory backup")
}

private class DecryptingInputStream(private val source: BufferedInputStream, passphrase: CharArray) : InputStream() {
    private val header = source.readUpTo(HEADER_BYTES)
    private val key: SecretKeySpec
    private var plain = ByteArray(0)
    private var pos = 0
    private var index = 0
    private var done = false

    init {
        if (header.size != HEADER_BYTES) throw damaged()
        val buf = ByteBuffer.wrap(header).position(MAGIC.size) as ByteBuffer
        val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
        val iterations = buf.getInt()
        if (iterations !in 1..MAX_ITERATIONS) throw damaged()
        key = deriveKey(passphrase, salt, iterations)
    }

    private fun damaged(cause: Throwable? = null) =
        BackupException(BackupException.Reason.DAMAGED, "Backup is damaged or incomplete", cause)

    private fun fill(): Boolean {
        while (pos == plain.size) {
            if (done) return false
            val chunk = source.readUpTo(CHUNK_BYTES + TAG_BYTES)
            if (chunk.size < TAG_BYTES) throw damaged()
            source.mark(1)
            val final = source.read() == -1
            if (!final) source.reset()
            plain = try {
                chunkCipher(Cipher.DECRYPT_MODE, key, header, index, final).doFinal(chunk)
            } catch (e: AEADBadTagException) {
                // A truncated single-chunk file is indistinguishable from a wrong passphrase.
                throw if (index == 0) {
                    BackupException(BackupException.Reason.WRONG_PASSPHRASE, "Wrong passphrase, or the backup is damaged", e)
                } else {
                    damaged(e)
                }
            }
            pos = 0
            index++
            done = final
        }
        return true
    }

    override fun read(): Int = if (fill()) plain[pos++].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, plain.size - pos)
        plain.copyInto(b, off, pos, pos + n)
        pos += n
        return n
    }

    override fun close() = source.close()
}

private fun InputStream.readUpTo(max: Int): ByteArray {
    val out = ByteArray(max)
    var n = 0
    while (n < max) {
        val r = read(out, n, max - n)
        if (r < 0) break
        n += r
    }
    return if (n == max) out else out.copyOf(n)
}
