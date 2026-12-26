package com.mudreimagined.features.authentication

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Contract for RFC 6238 Time-Based One-Time Password (TOTP) 2FA operations.
 */
interface TotpAuthenticator {
    /**
     * Generates a new cryptographically random Base32-encoded shared secret.
     *
     * @return Base32-encoded secret suitable for authenticator apps.
     */
    fun generateSecret(): String

    /**
     * Builds an `otpauth://totp/...` provisioning URI for QR code enrollment in authenticator apps.
     *
     * @param email Account email address used as the account label.
     * @param secret Base32-encoded TOTP secret.
     * @param issuer Display issuer name shown in the authenticator app.
     * @return RFC-compatible `otpauth://` URI string.
     */
    fun buildProvisioningUri(
        email: String,
        secret: String,
        issuer: String = DEFAULT_ISSUER,
    ): String

    /**
     * Generates the 6-digit TOTP code for [secret] at [timestampEpochSeconds].
     *
     * @param secret Base32-encoded TOTP secret.
     * @param timestampEpochSeconds Unix epoch timestamp in seconds.
     * @return Zero-padded 6-digit TOTP code.
     */
    fun generateCode(
        secret: String,
        timestampEpochSeconds: Long = Instant.now().epochSecond,
    ): String

    /**
     * Verifies a user-supplied 6-digit TOTP [code] against [secret] allowing a ±1 time-step drift window.
     *
     * @param secret Base32-encoded TOTP secret.
     * @param code 6-digit TOTP code submitted by the user.
     * @param timestampEpochSeconds Current Unix epoch timestamp in seconds.
     * @return `true` if the code is valid within the allowed drift window, `false` otherwise.
     */
    fun verifyCode(
        secret: String,
        code: String,
        timestampEpochSeconds: Long = Instant.now().epochSecond,
    ): Boolean

    companion object {
        const val DEFAULT_ISSUER = "MUD: Reimagined"
    }
}

/**
 * RFC 6238 compliant TOTP authenticator using HMAC-SHA1, 30-second time steps,
 * 6-digit codes, and a ±1 time-step drift window.
 */
class Rfc6238TotpAuthenticator(
    private val secureRandom: SecureRandom = SecureRandom(),
    private val timeStepSeconds: Long = DEFAULT_TIME_STEP_SECONDS,
    private val allowedDriftSteps: Long = DEFAULT_ALLOWED_DRIFT_STEPS,
) : TotpAuthenticator {

    override fun generateSecret(): String {
        val rawBytes = ByteArray(SECRET_LENGTH_BYTES)
        secureRandom.nextBytes(rawBytes)
        return encodeBase32(rawBytes)
    }

    override fun buildProvisioningUri(email: String, secret: String, issuer: String): String {
        val encodedIssuer = encodeUriComponent(issuer)
        val encodedEmail = encodeUriComponent(email.trim().lowercase())
        val normalizedSecret = secret.trim().uppercase()
        return "otpauth://totp/$encodedIssuer:$encodedEmail" +
            "?secret=$normalizedSecret" +
            "&issuer=$encodedIssuer" +
            "&algorithm=$URI_ALGORITHM" +
            "&digits=$CODE_DIGITS" +
            "&period=$timeStepSeconds"
    }

    override fun generateCode(secret: String, timestampEpochSeconds: Long): String {
        val counter = Math.floorDiv(timestampEpochSeconds, timeStepSeconds)
        return generateCodeForCounter(decodeBase32(secret), counter)
    }

    override fun verifyCode(secret: String, code: String, timestampEpochSeconds: Long): Boolean {
        val cleaned = code.trim()
        if (cleaned.length != CODE_DIGITS || !cleaned.all { it.isDigit() }) {
            return false
        }
        val keyBytes = runCatching { decodeBase32(secret) }.getOrNull() ?: return false
        if (keyBytes.isEmpty()) return false

        val baseCounter = Math.floorDiv(timestampEpochSeconds, timeStepSeconds)
        val candidateBytes = cleaned.toByteArray(StandardCharsets.US_ASCII)

        var matched = false
        for (offset in -allowedDriftSteps..allowedDriftSteps) {
            val expectedBytes = generateCodeForCounter(keyBytes, baseCounter + offset)
                .toByteArray(StandardCharsets.US_ASCII)
            if (MessageDigest.isEqual(expectedBytes, candidateBytes)) {
                matched = true
            }
        }
        return matched
    }

    /**
     * Computes the RFC 4226 HOTP value for a given [keyBytes] and 64-bit [counter].
     */
    private fun generateCodeForCounter(keyBytes: ByteArray, counter: Long): String {
        val counterBytes = ByteBuffer.allocate(COUNTER_BYTE_LENGTH).putLong(counter).array()
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(keyBytes, HMAC_ALGORITHM))
        val hmac = mac.doFinal(counterBytes)

        val offset = hmac[hmac.lastIndex].toInt() and DYNAMIC_OFFSET_MASK
        val binary = ((hmac[offset].toInt() and SIGN_BIT_MASK) shl BYTE_SHIFT_24) or
            ((hmac[offset + 1].toInt() and UNSIGNED_BYTE_MASK) shl BYTE_SHIFT_16) or
            ((hmac[offset + 2].toInt() and UNSIGNED_BYTE_MASK) shl BYTE_SHIFT_8) or
            (hmac[offset + 3].toInt() and UNSIGNED_BYTE_MASK)

        val otp = binary % CODE_MODULUS
        return otp.toString().padStart(CODE_DIGITS, '0')
    }

    /**
     * Encodes raw bytes into unpadded RFC 4648 Base32 uppercase text.
     */
    private fun encodeBase32(bytes: ByteArray): String {
        val output = StringBuilder((bytes.size * BITS_PER_BYTE + BASE32_BITS_PER_CHAR - 1) / BASE32_BITS_PER_CHAR)
        var buffer = 0
        var bitsLeft = 0

        for (byte in bytes) {
            buffer = (buffer shl BITS_PER_BYTE) or (byte.toInt() and UNSIGNED_BYTE_MASK)
            bitsLeft += BITS_PER_BYTE
            while (bitsLeft >= BASE32_BITS_PER_CHAR) {
                val index = (buffer shr (bitsLeft - BASE32_BITS_PER_CHAR)) and BASE32_MASK
                output.append(BASE32_ALPHABET[index])
                bitsLeft -= BASE32_BITS_PER_CHAR
            }
        }
        if (bitsLeft > 0) {
            val index = (buffer shl (BASE32_BITS_PER_CHAR - bitsLeft)) and BASE32_MASK
            output.append(BASE32_ALPHABET[index])
        }
        return output.toString()
    }

    /**
     * Decodes an RFC 4648 Base32 string (ignoring spaces, hyphens, and '=' padding) into raw bytes.
     */
    private fun decodeBase32(encoded: String): ByteArray {
        val normalized = encoded.uppercase().replace(" ", "").replace("-", "").trimEnd('=')
        require(normalized.isNotEmpty()) { "TOTP secret must not be blank." }

        val output = ByteArray((normalized.length * BASE32_BITS_PER_CHAR) / BITS_PER_BYTE)
        var buffer = 0
        var bitsLeft = 0
        var outIndex = 0

        for (ch in normalized) {
            val value = BASE32_ALPHABET.indexOf(ch)
            require(value >= 0) { "Invalid Base32 character '$ch' in TOTP secret." }
            buffer = (buffer shl BASE32_BITS_PER_CHAR) or value
            bitsLeft += BASE32_BITS_PER_CHAR
            if (bitsLeft >= BITS_PER_BYTE) {
                output[outIndex++] = ((buffer shr (bitsLeft - BITS_PER_BYTE)) and UNSIGNED_BYTE_MASK).toByte()
                bitsLeft -= BITS_PER_BYTE
            }
        }
        return output.copyOf(outIndex)
    }

    /**
     * URL-encodes a URI component using RFC 3986 `%20` for spaces.
     */
    private fun encodeUriComponent(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA1"
        private const val URI_ALGORITHM = "SHA1"
        private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        private const val SECRET_LENGTH_BYTES = 20
        private const val COUNTER_BYTE_LENGTH = 8
        private const val CODE_DIGITS = 6
        private const val CODE_MODULUS = 1_000_000
        private const val DYNAMIC_OFFSET_MASK = 0x0F
        private const val SIGN_BIT_MASK = 0x7F
        private const val UNSIGNED_BYTE_MASK = 0xFF
        private const val BYTE_SHIFT_24 = 24
        private const val BYTE_SHIFT_16 = 16
        private const val BYTE_SHIFT_8 = 8
        private const val BITS_PER_BYTE = 8
        private const val BASE32_BITS_PER_CHAR = 5
        private const val BASE32_MASK = 0x1F

        const val DEFAULT_TIME_STEP_SECONDS = 30L
        const val DEFAULT_ALLOWED_DRIFT_STEPS = 1L
    }
}
