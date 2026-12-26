package com.mudreimagined.features.authentication

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Contract for secure password hashing and constant-time verification.
 */
interface PasswordHasher {
    /**
     * Hashes [password] with a fresh cryptographically random salt.
     *
     * @param password Plaintext password provided by the user.
     * @return Encoded hash string containing algorithm identifier, iteration count, salt, and derived key.
     */
    fun hash(password: String): String

    /**
     * Verifies [password] against [storedHash] using constant-time comparison.
     *
     * @param password Plaintext password candidate to check.
     * @param storedHash Encoded password hash previously produced by [hash].
     * @return `true` if the password matches the stored hash, `false` otherwise.
     */
    fun verify(password: String, storedHash: String): Boolean
}

/**
 * PBKDF2WithHmacSHA256 implementation of [PasswordHasher] using a per-user random salt
 * and constant-time verification via [MessageDigest.isEqual].
 */
class Pbkdf2PasswordHasher(
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val saltLengthBytes: Int = DEFAULT_SALT_LENGTH_BYTES,
    private val keyLengthBits: Int = DEFAULT_KEY_LENGTH_BITS,
    private val secureRandom: SecureRandom = SecureRandom(),
) : PasswordHasher {

    override fun hash(password: String): String {
        val salt = ByteArray(saltLengthBytes)
        secureRandom.nextBytes(salt)
        val derivedKey = deriveKey(password, salt, iterations, keyLengthBits)
        val encodedSalt = Base64.getEncoder().encodeToString(salt)
        val encodedKey = Base64.getEncoder().encodeToString(derivedKey)
        return listOf(HASH_SCHEME_ID, iterations.toString(), encodedSalt, encodedKey)
            .joinToString(DELIMITER)
    }

    override fun verify(password: String, storedHash: String): Boolean {
        if (storedHash.isBlank()) return false
        val parts = storedHash.split(DELIMITER)
        if (parts.size != EXPECTED_PART_COUNT || parts[SCHEME_INDEX] != HASH_SCHEME_ID) {
            return false
        }

        val parsedIterations = parts[ITERATIONS_INDEX].toIntOrNull() ?: return false
        if (parsedIterations <= 0) return false

        val salt = runCatching { Base64.getDecoder().decode(parts[SALT_INDEX]) }.getOrNull()
            ?: return false
        val expectedKey = runCatching { Base64.getDecoder().decode(parts[DERIVED_KEY_INDEX]) }.getOrNull()
            ?: return false
        if (salt.isEmpty() || expectedKey.isEmpty()) return false

        val candidateKey = deriveKey(
            password = password,
            salt = salt,
            iterationCount = parsedIterations,
            derivedKeyLengthBits = expectedKey.size * BITS_PER_BYTE,
        )
        return MessageDigest.isEqual(expectedKey, candidateKey)
    }

    /**
     * Derives a PBKDF2WithHmacSHA256 key for the given [password], [salt], and parameters.
     */
    private fun deriveKey(
        password: String,
        salt: ByteArray,
        iterationCount: Int,
        derivedKeyLengthBits: Int,
    ): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterationCount, derivedKeyLengthBits)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val HASH_SCHEME_ID = "pbkdf2_sha256"
        private const val DELIMITER = "$"
        private const val EXPECTED_PART_COUNT = 4
        private const val SCHEME_INDEX = 0
        private const val ITERATIONS_INDEX = 1
        private const val SALT_INDEX = 2
        private const val DERIVED_KEY_INDEX = 3
        private const val BITS_PER_BYTE = 8

        const val DEFAULT_ITERATIONS = 120_000
        const val DEFAULT_SALT_LENGTH_BYTES = 16
        const val DEFAULT_KEY_LENGTH_BITS = 256
    }
}
