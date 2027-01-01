package com.mudreimagined.features.authentication

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PhoneTwoFactorServiceTest {

    private class CapturingSmsSender(override val isDevMode: Boolean = true) : SmsSender {
        val sent = mutableListOf<Pair<String, String>>()
        override fun sendSms(phoneNumber: String, message: String) {
            sent.add(phoneNumber to message)
        }
    }

    @Test
    fun `phone number normalizer validates E164 and US formats and masks suffix`() {
        assertEquals("+15551234567", PhoneNumberNormalizer.normalize("(555) 123-4567").getOrThrow())
        assertEquals("+447700900077", PhoneNumberNormalizer.normalize("+44 7700 900077").getOrThrow())
        assertTrue(PhoneNumberNormalizer.normalize("12345").isFailure)
        assertTrue(PhoneNumberNormalizer.normalize("555-CALL-NOW").isFailure)
        assertEquals("***-***-4567", PhoneNumberNormalizer.mask("+15551234567"))
    }

    @Test
    fun `account registration with phone enables 2FA and requires 6-digit code on login`() {
        val repo = InMemoryAccountRepository()
        val hasher = Pbkdf2PasswordHasher()
        val totp = Rfc6238TotpAuthenticator()
        val profanity = ConfigurableProfanityFilter()
        val sms = CapturingSmsSender(isDevMode = true)
        val phone2fa = DefaultPhoneTwoFactorService(sms)
        val accountService = DefaultAccountService(repo, hasher, totp, profanity, phone2fa)

        val account = accountService.registerAccount(
            email = "hero@example.com",
            password = "StrongPassword123",
            displayName = "Aldric",
            phoneNumber = "(555) 123-4567",
        ).getOrThrow()

        assertEquals("+15551234567", account.phoneNumber)
        assertTrue(account.phone2faEnabled)

        // Step 1: Login with email+password triggers phone 2FA challenge
        val step1 = accountService.login("hero@example.com", "StrongPassword123")
        assertTrue(step1.isFailure)
        val challenge = assertIs<PhoneTwoFactorRequiredException>(step1.exceptionOrNull())
        assertEquals("***-***-4567", challenge.maskedPhone)
        assertNotNull(challenge.devCodeHint)
        assertEquals(1, sms.sent.size)

        // Wrong code fails
        val wrong = accountService.login("hero@example.com", "StrongPassword123", phoneCode = "000000")
        assertTrue(wrong.isFailure)

        // Step 2: Correct 6-digit code completes login and marks phone verified
        val step2 = accountService.login("hero@example.com", "StrongPassword123", phoneCode = challenge.devCodeHint)
        assertTrue(step2.isSuccess)
        assertTrue(repo.findById(account.id)!!.phoneVerified)
    }

    @Test
    fun `expired phone 2FA code is rejected`() {
        var now = Instant.parse("2026-12-26T12:00:00Z")
        val mutableClock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = now
        }
        val sms = CapturingSmsSender(isDevMode = true)
        val service = DefaultPhoneTwoFactorService(sms, mutableClock)

        val accountId = UUID.randomUUID()
        val receipt = service.issueCode(accountId, "+15551234567")
        now = now.plusSeconds(PhoneTwoFactorService.CODE_TTL_SECONDS + 1)

        val result = service.verifyCode(accountId, receipt.devCodeHint!!)
        assertTrue(result.isFailure)
    }
}
