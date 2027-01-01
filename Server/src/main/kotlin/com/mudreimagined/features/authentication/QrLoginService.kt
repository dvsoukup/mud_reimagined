package com.mudreimagined.features.authentication

import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Lifecycle status of a short-lived mobile QR code sign-in challenge.
 */
enum class QrChallengeStatus {
    PENDING,
    APPROVED,
    CONSUMED,
    EXPIRED,
}

/**
 * Represents a short-lived QR code sign-in challenge created by a desktop client
 * and approved by an already authenticated mobile session.
 */
data class QrLoginChallenge(
    val token: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val status: QrChallengeStatus,
    val approvedAccountId: UUID? = null,
    val session: AccountSession? = null,
)

/**
 * Contract for managing short-lived mobile QR code sign-in challenges.
 */
interface QrLoginService {
    /**
     * Creates a new short-lived QR login challenge in [QrChallengeStatus.PENDING] state.
     *
     * @return The newly generated [QrLoginChallenge] containing the challenge token and expiry.
     */
    fun createQrChallenge(): QrLoginChallenge

    /**
     * Approves a pending QR challenge from an authenticated mobile session,
     * issuing a new [AccountSession] for the waiting desktop client.
     *
     * @param token Challenge token scanned from the QR code.
     * @param accountId Authenticated account ID approving the sign-in.
     * @param ipAddress Optional client IP address for audit metadata.
     * @return [Result.success] with the approved challenge, or [Result.failure] if invalid/expired.
     */
    fun approveQrChallenge(
        token: String,
        accountId: UUID,
        ipAddress: String? = null,
    ): Result<QrLoginChallenge>

    /**
     * Polls the current state of a QR challenge. Once an approved challenge is polled,
     * its session is returned once and the challenge transitions to [QrChallengeStatus.CONSUMED].
     *
     * @param token Challenge token originally issued by [createQrChallenge].
     * @return [Result.success] with the current challenge snapshot, or [Result.failure] if unknown.
     */
    fun pollQrChallenge(token: String): Result<QrLoginChallenge>

    companion object {
        const val DEFAULT_CHALLENGE_TTL_SECONDS = 120L
    }
}

/**
 * Default in-memory implementation of [QrLoginService] with single-use approval consumption
 * and deterministic clock injection for unit testing.
 */
class DefaultQrLoginService(
    private val accountRepository: AccountRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val ttlSeconds: Long = QrLoginService.DEFAULT_CHALLENGE_TTL_SECONDS,
    private val secureRandom: SecureRandom = SecureRandom(),
) : QrLoginService {

    private val challenges = ConcurrentHashMap<String, QrLoginChallenge>()

    override fun createQrChallenge(): QrLoginChallenge {
        purgeExpiredChallenges()
        val now = clock.instant()
        val token = generateChallengeToken()
        val challenge = QrLoginChallenge(
            token = token,
            createdAt = now,
            expiresAt = now.plusSeconds(ttlSeconds),
            status = QrChallengeStatus.PENDING,
        )
        challenges[token] = challenge
        return challenge
    }

    override fun approveQrChallenge(
        token: String,
        accountId: UUID,
        ipAddress: String?,
    ): Result<QrLoginChallenge> {
        val current = challenges[token]
            ?: return Result.failure(IllegalArgumentException("QR login challenge not found."))
        val now = clock.instant()

        if (!now.isBefore(current.expiresAt)) {
            challenges[token] = current.copy(status = QrChallengeStatus.EXPIRED, session = null)
            return Result.failure(IllegalStateException("QR login challenge has expired."))
        }
        if (current.status != QrChallengeStatus.PENDING) {
            return Result.failure(
                IllegalStateException("QR login challenge cannot be approved in state ${current.status}."),
            )
        }

        val account = accountRepository.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("Account $accountId not found."))
        if (account.status != ACTIVE_ACCOUNT_STATUS) {
            return Result.failure(IllegalStateException("Account is currently ${account.status}."))
        }

        accountRepository.updateLastLogin(account.id, ipAddress)
        val session = accountRepository.createSession(
            accountId = account.id,
            sessionToken = UUID.randomUUID().toString(),
            ipAddress = ipAddress,
        )

        val approved = current.copy(
            status = QrChallengeStatus.APPROVED,
            approvedAccountId = account.id,
            session = session,
        )
        challenges[token] = approved
        return Result.success(approved)
    }

    override fun pollQrChallenge(token: String): Result<QrLoginChallenge> {
        val current = challenges[token]
            ?: return Result.failure(IllegalArgumentException("QR login challenge not found."))
        val now = clock.instant()

        if (current.status == QrChallengeStatus.CONSUMED) {
            return Result.success(current)
        }
        if (!now.isBefore(current.expiresAt)) {
            val expired = current.copy(status = QrChallengeStatus.EXPIRED, session = null)
            challenges[token] = expired
            return Result.success(expired)
        }
        if (current.status == QrChallengeStatus.APPROVED) {
            // Transition to CONSUMED so the issued session is only delivered once.
            challenges[token] = current.copy(status = QrChallengeStatus.CONSUMED, session = null)
            return Result.success(current)
        }
        return Result.success(current)
    }

    /**
     * Generates a cryptographically random URL-safe Base64 token for QR challenge identification.
     */
    private fun generateChallengeToken(): String {
        val bytes = ByteArray(TOKEN_ENTROPY_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * Removes challenges that expired well past their retention window to bound memory usage.
     */
    private fun purgeExpiredChallenges() {
        val cutoff = clock.instant().minusSeconds(EXPIRED_RETENTION_SECONDS)
        challenges.entries.removeIf { (_, challenge) -> challenge.expiresAt.isBefore(cutoff) }
    }

    companion object {
        private const val TOKEN_ENTROPY_BYTES = 24
        private const val EXPIRED_RETENTION_SECONDS = 300L
        private const val ACTIVE_ACCOUNT_STATUS = "active"
    }
}
