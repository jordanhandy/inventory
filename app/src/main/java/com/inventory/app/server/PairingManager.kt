package com.inventory.app.server

import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.ServerSession
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

data class PairingPin(
    val pin: String,
    val expiresAt: Long,
)

sealed interface PairResult {
    data class Success(val token: String, val session: ServerSession) : PairResult
    data class InvalidPin(val attemptsRemaining: Int) : PairResult
    data object ExpiredPin : PairResult
    data class RateLimited(val retryAfterSeconds: Long) : PairResult
}

class PairingManager(
    private val repository: InventoryRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pinTtlMs: Long = DEFAULT_PIN_TTL_MS,
    private val rateWindowMs: Long = DEFAULT_RATE_WINDOW_MS,
    private val lockoutDurationMs: Long = DEFAULT_LOCKOUT_MS,
    private val maxIpFailures: Int = DEFAULT_MAX_IP_FAILURES,
    private val maxGlobalFailures: Int = DEFAULT_MAX_GLOBAL_FAILURES,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()
    private val ipFailures = HashMap<String, MutableList<Long>>()
    private val ipLockoutUntil = HashMap<String, Long>()
    private val globalFailures = mutableListOf<Long>()
    private var globalLockoutUntil: Long = 0L
    private var activePin: PairingPin = generatePinLocked(clock())

    fun currentPin(): PairingPin = synchronized(lock) { activePin }

    fun regeneratePin(): PairingPin = synchronized(lock) {
        activePin = generatePinLocked(clock())
        activePin
    }

    suspend fun pair(
        pin: String,
        clientLabel: String,
        clientIp: String,
    ): PairResult {
        val normalizedIp = clientIp.trim().ifBlank { "unknown" }
        val normalizedPin = pin.trim()
        val normalizedLabel = clientLabel.trim().ifBlank { DEFAULT_CLIENT_LABEL }.take(MAX_LABEL_LENGTH)

        val failureResult: PairResult? = synchronized(lock) {
            val now = clock()
            pruneExpiredLocked(now)

            val globalRemaining = (globalLockoutUntil - now).coerceAtLeast(0L)
            val ipRemaining = ((ipLockoutUntil[normalizedIp] ?: 0L) - now).coerceAtLeast(0L)
            val lockoutRemaining = maxOf(globalRemaining, ipRemaining)
            if (lockoutRemaining > 0L) {
                return@synchronized PairResult.RateLimited(toRetryAfterSeconds(lockoutRemaining))
            }

            if (activePin.expiresAt <= now) {
                return@synchronized PairResult.ExpiredPin
            }

            val matches = MessageDigest.isEqual(
                normalizedPin.toByteArray(Charsets.UTF_8),
                activePin.pin.toByteArray(Charsets.UTF_8),
            )
            if (matches) {
                ipFailures.remove(normalizedIp)
                null
            } else {
                val ipList = ipFailures.getOrPut(normalizedIp) { mutableListOf() }
                ipList.add(now)
                globalFailures.add(now)

                if (globalFailures.size >= maxGlobalFailures) {
                    globalLockoutUntil = now + lockoutDurationMs
                    return@synchronized PairResult.RateLimited(toRetryAfterSeconds(lockoutDurationMs))
                }
                if (ipList.size >= maxIpFailures) {
                    ipLockoutUntil[normalizedIp] = now + lockoutDurationMs
                    return@synchronized PairResult.RateLimited(toRetryAfterSeconds(lockoutDurationMs))
                }
                PairResult.InvalidPin(attemptsRemaining = (maxIpFailures - ipList.size).coerceAtLeast(0))
            }
        }

        if (failureResult != null) return failureResult

        val rawToken = generateToken()
        val tokenHash = hashToken(rawToken)
        val session = repository.createSession(label = normalizedLabel, tokenHash = tokenHash)
        return PairResult.Success(token = rawToken, session = session)
    }

    suspend fun authenticate(rawToken: String): ServerSession? {
        if (rawToken.isBlank()) return null
        val hash = hashToken(rawToken)
        val session = repository.findActiveSessionByTokenHash(hash) ?: return null
        repository.touchSession(session.id)
        return session
    }

    private fun generatePinLocked(now: Long): PairingPin = PairingPin(
        pin = String.format(Locale.US, "%06d", random.nextInt(1_000_000)),
        expiresAt = now + pinTtlMs,
    )

    private fun pruneExpiredLocked(now: Long) {
        val cutoff = now - rateWindowMs
        globalFailures.removeAll { it < cutoff }
        if (globalLockoutUntil <= now) {
            globalLockoutUntil = 0L
        }
        val ipIter = ipFailures.entries.iterator()
        while (ipIter.hasNext()) {
            val entry = ipIter.next()
            entry.value.removeAll { it < cutoff }
            if (entry.value.isEmpty()) {
                ipIter.remove()
            }
        }
        val lockoutIter = ipLockoutUntil.entries.iterator()
        while (lockoutIter.hasNext()) {
            if (lockoutIter.next().value <= now) {
                lockoutIter.remove()
            }
        }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTE_LENGTH)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun toRetryAfterSeconds(remainingMs: Long): Long =
        ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)

    companion object {
        const val DEFAULT_PIN_TTL_MS: Long = 5L * 60 * 1000L
        const val DEFAULT_RATE_WINDOW_MS: Long = 5L * 60 * 1000L
        const val DEFAULT_LOCKOUT_MS: Long = 5L * 60 * 1000L
        const val DEFAULT_MAX_IP_FAILURES: Int = 5
        const val DEFAULT_MAX_GLOBAL_FAILURES: Int = 10
        private const val TOKEN_BYTE_LENGTH = 32
        private const val MAX_LABEL_LENGTH = 120
        private const val DEFAULT_CLIENT_LABEL = "LAN Client"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        fun hashToken(rawToken: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(rawToken.toByteArray(Charsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val value = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[value ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(chars)
        }
    }
}
