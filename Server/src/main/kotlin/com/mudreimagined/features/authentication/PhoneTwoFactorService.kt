package com.mudreimagined.features.authentication

import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Exception returned inside [Result.failure] when password authentication succeeded
 * and the user must now enter the 6-digit phone 2FA verification code (F-004).
 *
 * @property maskedPhone Partially masked phone number displayed to the user (e.g. `***-***-4567`).
 * @property devCodeHint Optional 6-digit code surfaced only when running with [ConsoleDevSmsSender].
 */
class PhoneTwoFactorRequiredException(
    val maskedPhone: String,
    val devCodeHint: String? = null,
) : IllegalStateException(
    "Enter the 6-digit verification code sent to $maskedPhone.",
)

/**
 * Outbound SMS delivery abstraction so production deployments can plug in Twilio/SNS
 * while local development and tests use a deterministic/logging sender.
 */
interface SmsSender {
    /** Whether this sender is a local dev/console mock (controls dev hint visibility). */
    val isDevMode: Boolean

    /** Sends [message] to the normalized E.164 [phoneNumber]. */
    fun sendSms(phoneNumber: String, message: String)
}

/**
 * Local development [SmsSender] that writes 2FA codes to the server log instead of a paid SMS gateway.
 */
class ConsoleDevSmsSender : SmsSender {
    private val logger = LoggerFactory.getLogger(ConsoleDevSmsSender::class.java)

    override val isDevMode: Boolean = true

    override fun sendSms(phoneNumber: String, message: String) {
        logger.info("[SMS 2FA DEV] To {}: {}", phoneNumber, message)
    }
}

/**
 * Result of issuing a phone 2FA verification challenge.
 *
 * @property maskedPhone Masked display version of the destination phone number.
 * @property expiresAt Instant when the 6-digit code expires.
 * @property devCodeHint Populated only when [SmsSender.isDevMode] is `true`.
 */
data class PhoneChallengeReceipt(
    val maskedPhone: String,
    val expiresAt: Instant,
    val devCodeHint: String? = null,
)

/**
 * Utility for validating, normalizing (E.164), and masking user phone numbers.
 */
object PhoneNumberNormalizer {
    private const val MIN_DIGITS = 10
    private const val MAX_DIGITS = 15
    private const val US_LOCAL_DIGITS = 10
    private const val VISIBLE_SUFFIX_DIGITS = 4

    /**
     * Validates and normalizes [raw] into an E.164 phone string (e.g. `+15551234567`).
     *
     * @param raw User-entered phone number (supports spaces, dashes, parentheses, leading `+`).
     * @return [Result.success] with normalized E.164 string, or [Result.failure] with explanation.
     */
    fun normalize(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("A valid phone number is required."))
        }
        val hasLeadingPlus = trimmed.startsWith('+')
        val digitsOnly = trimmed.filter { it.isDigit() }
        val nonAllowed = trimmed.any { ch ->
            !ch.isDigit() && ch != '+' && ch != '-' && ch != ' ' && ch != '(' && ch != ')' && ch != '.'
        }
        if (nonAllowed) {
            return Result.failure(IllegalArgumentException("Phone number contains invalid characters."))
        }
        if (digitsOnly.length < MIN_DIGITS || digitsOnly.length > MAX_DIGITS) {
            return Result.failure(
                IllegalArgumentException("Phone number must contain between $MIN_DIGITS and $MAX_DIGITS digits."),
            )
        }
        val normalized = when {
            hasLeadingPlus -> "+$digitsOnly"
            digitsOnly.length == US_LOCAL_DIGITS -> "+1$digitsOnly"
            else -> "+$digitsOnly"
        }
        return Result.success(normalized)
    }

    /**
     * Returns a masked phone representation exposing only the last 4 digits (e.g. `***-***-4567`).
     */
    fun mask(normalizedPhone: String): String {
        val digits = normalizedPhone.filter { it.isDigit() }
        if (digits.length <= VISIBLE_SUFFIX_DIGITS) return "****"
        val last4 = digits.takeLast(VISIBLE_SUFFIX_DIGITS)
        return "***-***-$last4"
    }
}

/**
 * Contract for generating, sending, and verifying single-use 6-digit phone 2FA codes (F-004).
 */
interface PhoneTwoFactorService {
    /**
     * Generates a fresh 6-digit code for [accountId], sends it to [normalizedPhone] via [SmsSender],
     * and returns a [PhoneChallengeReceipt].
     */
    fun issueCode(accountId: UUID, normalizedPhone: String): PhoneChallengeReceipt

    /**
     * Verifies [submittedCode] against the active pending challenge for [accountId],
     * consuming the code on success and enforcing expiry and attempt caps.
     */
    fun verifyCode(accountId: UUID, submittedCode: String): Result<Unit>

    companion object {
        const val CODE_LENGTH = 6
        const val CODE_TTL_SECONDS = 300L
        const val MAX_VERIFY_ATTEMPTS = 5
    }
}

/**
 * Default in-memory implementation of [PhoneTwoFactorService] using [SecureRandom] and injectable [SmsSender]/[Clock].
 */
class DefaultPhoneTwoFactorService(
    private val smsSender: SmsSender,
    private val clock: Clock = Clock.systemUTC(),
) : PhoneTwoFactorService {

    private data class PendingPhoneCode(
        val code: String,
        val expiresAt: Instant,
        val attempts: Int = 0,
    )

    private val random = SecureRandom()
    private val activeChallenges = ConcurrentHashMap<UUID, PendingPhoneCode>()

    override fun issueCode(accountId: UUID, normalizedPhone: String): PhoneChallengeReceipt {
        val codeInt = random.nextInt(CODE_MODULUS)
        val code = codeInt.toString().padStart(PhoneTwoFactorService.CODE_LENGTH, '0')
        val expiresAt = clock.instant().plusSeconds(PhoneTwoFactorService.CODE_TTL_SECONDS)

        activeChallenges[accountId] = PendingPhoneCode(code = code, expiresAt = expiresAt)
        smsSender.sendSms(
            phoneNumber = normalizedPhone,
            message = "Your MUD: Reimagined verification code is $code. It expires in 5 minutes.",
        )

        return PhoneChallengeReceipt(
            maskedPhone = PhoneNumberNormalizer.mask(normalizedPhone),
            expiresAt = expiresAt,
            devCodeHint = if (smsSender.isDevMode) code else null,
        )
    }

    override fun verifyCode(accountId: UUID, submittedCode: String): Result<Unit> {
        val trimmed = submittedCode.trim()
        if (trimmed.length != PhoneTwoFactorService.CODE_LENGTH || !trimmed.all { it.isDigit() }) {
            return Result.failure(
                IllegalArgumentException("Verification code must be exactly ${PhoneTwoFactorService.CODE_LENGTH} digits."),
            )
        }

        val challenge = activeChallenges[accountId]
            ?: return Result.failure(
                IllegalStateException("No active verification code found. Please request a new code."),
            )

        if (clock.instant().isAfter(challenge.expiresAt)) {
            activeChallenges.remove(accountId)
            return Result.failure(
                IllegalStateException("Verification code has expired. Please request a new code."),
            )
        }

        if (challenge.attempts >= PhoneTwoFactorService.MAX_VERIFY_ATTEMPTS) {
            activeChallenges.remove(accountId)
            return Result.failure(
                IllegalStateException("Too many failed verification attempts. Please request a new code."),
            )
        }

        if (challenge.code != trimmed) {
            activeChallenges[accountId] = challenge.copy(attempts = challenge.attempts + 1)
            return Result.failure(IllegalArgumentException("Invalid phone verification code."))
        }

        activeChallenges.remove(accountId)
        return Result.success(Unit)
    }

    companion object {
        private const val CODE_MODULUS = 1_000_000
    }
}
