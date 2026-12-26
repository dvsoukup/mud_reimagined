package com.mudreimagined.features.authentication

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [Pbkdf2PasswordHasher].
 */
class PasswordHasherTest {

    companion object {
        private const val TEST_ITERATIONS = 10_000
        private const val SAMPLE_PASSWORD = "DragonSlayer#2026!"
        private const val WRONG_PASSWORD = "WrongPassword#2026!"
    }

    /**
     * Verifies that hashing produces unique per-user salted hashes and verifies matching passwords.
     */
    @Test
    fun `hash generates unique salted hashes and verifies matching passwords`() {
        val hasher = Pbkdf2PasswordHasher(iterations = TEST_ITERATIONS)

        val hashOne = hasher.hash(SAMPLE_PASSWORD)
        val hashTwo = hasher.hash(SAMPLE_PASSWORD)

        assertNotEquals(hashOne, hashTwo, "Random per-user salt must produce distinct hashes")
        assertTrue(hashOne.startsWith("pbkdf2_sha256$"))
        assertTrue(hasher.verify(SAMPLE_PASSWORD, hashOne))
        assertTrue(hasher.verify(SAMPLE_PASSWORD, hashTwo))
        assertFalse(hasher.verify(WRONG_PASSWORD, hashOne))
    }

    /**
     * Verifies that malformed, empty, or tampered hash strings are safely rejected.
     */
    @Test
    fun `verify rejects blank, malformed, and tampered hash strings`() {
        val hasher = Pbkdf2PasswordHasher(iterations = TEST_ITERATIONS)
        val validHash = hasher.hash(SAMPLE_PASSWORD)
        val tamperedHash = validHash.dropLast(2) + "AA"

        assertFalse(hasher.verify(SAMPLE_PASSWORD, ""))
        assertFalse(hasher.verify(SAMPLE_PASSWORD, "not-a-valid-hash"))
        assertFalse(hasher.verify(SAMPLE_PASSWORD, "md5\$1000\$abcd\$efgh"))
        assertFalse(hasher.verify(SAMPLE_PASSWORD, "pbkdf2_sha256\$-1\$abcd\$efgh"))
        assertFalse(hasher.verify(SAMPLE_PASSWORD, "pbkdf2_sha256\$1000\$!!!\$!!!"))
        assertFalse(hasher.verify(SAMPLE_PASSWORD, tamperedHash))
    }
}
