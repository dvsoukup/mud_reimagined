package com.mudreimagined.features.authentication

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [Rfc6238TotpAuthenticator].
 */
class TotpAuthenticatorTest {

    companion object {
        // RFC 6238 ASCII test secret "12345678901234567890" encoded in Base32.
        private const val RFC_TEST_SECRET_BASE32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        private const val RFC_TIMESTAMP_59 = 59L
        private const val RFC_EXPECTED_CODE_59 = "287082"
        private const val RFC_TIMESTAMP_1111111109 = 1_111_111_109L
        private const val RFC_EXPECTED_CODE_1111111109 = "081804"
        private const val BASE_TIMESTAMP = 1_700_000_010L
        private const val STEP_SECONDS = Rfc6238TotpAuthenticator.DEFAULT_TIME_STEP_SECONDS
    }

    /**
     * Verifies RFC 6238 SHA-1 test vectors match the specification exactly.
     */
    @Test
    fun `generateCode matches RFC 6238 SHA1 test vectors`() {
        val totp = Rfc6238TotpAuthenticator()

        assertEquals(RFC_EXPECTED_CODE_59, totp.generateCode(RFC_TEST_SECRET_BASE32, RFC_TIMESTAMP_59))
        assertEquals(
            RFC_EXPECTED_CODE_1111111109,
            totp.generateCode(RFC_TEST_SECRET_BASE32, RFC_TIMESTAMP_1111111109),
        )
    }

    /**
     * Verifies secret generation, otpauth provisioning URI format, and ±1 time-step drift window.
     */
    @Test
    fun `generateSecret, buildProvisioningUri, and verifyCode enforce drift window`() {
        val totp = Rfc6238TotpAuthenticator()
        val secretA = totp.generateSecret()
        val secretB = totp.generateSecret()

        assertNotEquals(secretA, secretB)
        assertTrue(secretA.length >= 32)

        val uri = totp.buildProvisioningUri("Hero@Example.com", secretA)
        assertTrue(uri.startsWith("otpauth://totp/"))
        assertTrue(uri.contains("secret=$secretA"))
        assertTrue(uri.contains("hero%40example.com"))
        assertTrue(uri.contains("digits=6"))
        assertTrue(uri.contains("period=30"))

        val currentCode = totp.generateCode(secretA, BASE_TIMESTAMP)
        val prevStepCode = totp.generateCode(secretA, BASE_TIMESTAMP - STEP_SECONDS)
        val nextStepCode = totp.generateCode(secretA, BASE_TIMESTAMP + STEP_SECONDS)
        val staleCode = totp.generateCode(secretA, BASE_TIMESTAMP - (STEP_SECONDS * 2))

        assertTrue(totp.verifyCode(secretA, currentCode, BASE_TIMESTAMP))
        assertTrue(totp.verifyCode(secretA, prevStepCode, BASE_TIMESTAMP))
        assertTrue(totp.verifyCode(secretA, nextStepCode, BASE_TIMESTAMP))
        assertFalse(totp.verifyCode(secretA, staleCode, BASE_TIMESTAMP))
        assertFalse(totp.verifyCode(secretA, "12345", BASE_TIMESTAMP))
        assertFalse(totp.verifyCode(secretA, "abcdef", BASE_TIMESTAMP))
    }
}
