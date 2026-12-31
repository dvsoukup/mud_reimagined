package com.mudreimagined.features.authentication

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultAccountService] using [InMemoryAccountRepository]
 * so account registration, salted password verification, TOTP 2FA, profanity filtering,
 * 20-character cap, and single active realm character rules are verified without PostgreSQL.
 */
class AccountServiceTest {

    companion object {
        private const val VALID_EMAIL = "Hero@Example.com"
        private const val NORMALIZED_EMAIL = "hero@example.com"
        private const val INVALID_EMAIL = "not-an-email"
        private const val OFFENSIVE_EMAIL = "sh1thead@example.com"
        private const val VALID_PASSWORD = "DragonPassword#2026"
        private const val SHORT_PASSWORD = "short"
        private const val WRONG_PASSWORD = "WrongPassword#2026"
        private const val VALID_DISPLAY_NAME = "Aldric"
        private const val OFFENSIVE_DISPLAY_NAME = "f.u.c.k_hero"
        private const val CLIENT_IP = "127.0.0.1"
        private val FIRST_PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val SECOND_PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000102")
        private const val SUSPENDED_STATUS = "suspended"
        private const val TEST_PBKDF2_ITERATIONS = 5_000
    }

    private fun createFixture(): Triple<DefaultAccountService, InMemoryAccountRepository, Rfc6238TotpAuthenticator> {
        val repository = InMemoryAccountRepository()
        val hasher = Pbkdf2PasswordHasher(iterations = TEST_PBKDF2_ITERATIONS)
        val totp = Rfc6238TotpAuthenticator()
        val profanityFilter = ConfigurableProfanityFilter()
        val service = DefaultAccountService(
            accountRepository = repository,
            passwordHasher = hasher,
            totpAuthenticator = totp,
            profanityFilter = profanityFilter,
        )
        return Triple(service, repository, totp)
    }

    /**
     * Verifies registration normalizes emails, hashes passwords, enforces profanity checks
     * on both display name and email local-part, and rejects invalid/duplicate registrations.
     */
    @Test
    fun `registerAccount validates email, password, profanity, and uniqueness`() {
        val (service, _, _) = createFixture()

        assertTrue(service.registerAccount(INVALID_EMAIL, VALID_PASSWORD).isFailure)
        assertTrue(service.registerAccount("   ", VALID_PASSWORD).isFailure)
        assertTrue(service.registerAccount(VALID_EMAIL, SHORT_PASSWORD).isFailure)
        assertTrue(service.registerAccount(OFFENSIVE_EMAIL, VALID_PASSWORD).isFailure)
        assertTrue(service.registerAccount(VALID_EMAIL, VALID_PASSWORD, OFFENSIVE_DISPLAY_NAME).isFailure)

        val created = service.registerAccount("  $VALID_EMAIL  ", VALID_PASSWORD, VALID_DISPLAY_NAME).getOrThrow()
        assertEquals(NORMALIZED_EMAIL, created.email)
        assertEquals(VALID_DISPLAY_NAME, created.displayName)
        assertNotEquals(VALID_PASSWORD, created.passwordHash)
        assertTrue(created.passwordHash.startsWith("pbkdf2_sha256$"))

        assertTrue(service.registerAccount(NORMALIZED_EMAIL, VALID_PASSWORD).isFailure)
    }

    /**
     * Verifies login checks salted password hashes and rejects unknown, wrong-password, or suspended accounts.
     */
    @Test
    fun `login verifies password hash and rejects unknown, wrong password, or suspended accounts`() {
        val (service, repository, _) = createFixture()

        assertTrue(service.login(NORMALIZED_EMAIL, VALID_PASSWORD, ipAddress = CLIENT_IP).isFailure)

        val activeAccount = service.registerAccount(NORMALIZED_EMAIL, VALID_PASSWORD).getOrThrow()
        assertTrue(service.login(NORMALIZED_EMAIL, WRONG_PASSWORD, ipAddress = CLIENT_IP).isFailure)

        val loginResult = service.login(VALID_EMAIL, VALID_PASSWORD, ipAddress = CLIENT_IP)
        assertTrue(loginResult.isSuccess)
        assertEquals(activeAccount.id, loginResult.getOrThrow().accountId)

        repository.updateAccountStatus(activeAccount.id, SUSPENDED_STATUS)
        assertTrue(service.login(NORMALIZED_EMAIL, VALID_PASSWORD, ipAddress = CLIENT_IP).isFailure)
    }

    /**
     * Verifies TOTP 2FA setup, verification activation, and enforcement during login.
     */
    @Test
    fun `enableTwoFactor and verifyAndActivateTwoFactor enforce 6-digit TOTP on login`() {
        val (service, _, totp) = createFixture()
        val account = service.registerAccount(NORMALIZED_EMAIL, VALID_PASSWORD).getOrThrow()

        // Verifying before setup fails
        assertTrue(service.verifyAndActivateTwoFactor(account.id, "000000").isFailure)

        val setup = service.enableTwoFactor(account.id).getOrThrow()
        assertTrue(setup.provisioningUri.startsWith("otpauth://totp/"))
        assertTrue(setup.secret.isNotBlank())

        // Wrong code does not activate 2FA
        assertTrue(service.verifyAndActivateTwoFactor(account.id, "000000").isFailure)

        val validCode = totp.generateCode(setup.secret)
        assertTrue(service.verifyAndActivateTwoFactor(account.id, validCode).isSuccess)

        // Login without code or with invalid code must fail once 2FA is active
        val missingCodeLogin = service.login(NORMALIZED_EMAIL, VALID_PASSWORD, totpCode = null, ipAddress = CLIENT_IP)
        assertTrue(missingCodeLogin.isFailure)
        assertEquals(DefaultAccountService.TOTP_REQUIRED_MESSAGE, missingCodeLogin.exceptionOrNull()?.message)

        assertTrue(service.login(NORMALIZED_EMAIL, VALID_PASSWORD, totpCode = "000000", ipAddress = CLIENT_IP).isFailure)

        // Login with valid TOTP code succeeds
        val freshCode = totp.generateCode(setup.secret)
        val okLogin = service.login(NORMALIZED_EMAIL, VALID_PASSWORD, totpCode = freshCode, ipAddress = CLIENT_IP)
        assertTrue(okLogin.isSuccess)
    }

    /**
     * Verifies [DefaultAccountService.canCreateCharacter] enforces the 20-character cap per account.
     */
    @Test
    fun `canCreateCharacter enforces maximum 20 characters per account`() {
        val (service, repository, _) = createFixture()
        val account = service.registerAccount(NORMALIZED_EMAIL, VALID_PASSWORD).getOrThrow()

        for (index in 1 until AccountService.MAX_CHARACTERS_PER_ACCOUNT) {
            repository.addCharacter(
                AccountCharacterSummary(
                    playerId = UUID.randomUUID(),
                    accountId = account.id,
                    firstName = "Hero$index",
                    lastName = "",
                    raceId = 1,
                    classId = 1,
                    level = 1,
                    mapId = 1,
                    roomId = 1382,
                ),
            )
        }
        assertTrue(service.canCreateCharacter(account.id))
        assertEquals(AccountService.MAX_CHARACTERS_PER_ACCOUNT - 1, service.listCharacters(account.id).size)

        repository.addCharacter(
            AccountCharacterSummary(
                playerId = UUID.randomUUID(),
                accountId = account.id,
                firstName = "Hero20",
                lastName = "",
                raceId = 1,
                classId = 1,
                level = 1,
                mapId = 1,
                roomId = 1382,
            ),
        )
        assertFalse(service.canCreateCharacter(account.id))
        assertEquals(AccountService.MAX_CHARACTERS_PER_ACCOUNT, service.listCharacters(account.id).size)
    }

    /**
     * Verifies [DefaultAccountService.createChildSession], [DefaultAccountService.enterRealm],
     * [DefaultAccountService.leaveRealm], and [DefaultAccountService.logout] allow multiple concurrent
     * characters per account while transferring the lock on same-character reconnect.
     */
    @Test
    fun `enterRealm allows multiple concurrent characters per account and clears on leave or logout`() {
        val (service, repository, _) = createFixture()
        val account = service.registerAccount(NORMALIZED_EMAIL, VALID_PASSWORD).getOrThrow()

        val firstSession = service.login(NORMALIZED_EMAIL, VALID_PASSWORD, ipAddress = CLIENT_IP).getOrThrow()
        val secondSession = service.createChildSession(firstSession.sessionToken, ipAddress = CLIENT_IP).getOrThrow()
        assertEquals(account.id, secondSession.accountId)

        val firstEnter = service.enterRealm(firstSession.sessionToken, account.id, FIRST_PLAYER_ID)
        assertTrue(firstEnter.isSuccess)
        assertEquals(FIRST_PLAYER_ID, firstEnter.getOrThrow().playerId)

        // Second character on the same account can enter concurrently in a separate session
        val concurrentSecondEnter = service.enterRealm(secondSession.sessionToken, account.id, SECOND_PLAYER_ID)
        assertTrue(concurrentSecondEnter.isSuccess)
        assertEquals(SECOND_PLAYER_ID, concurrentSecondEnter.getOrThrow().playerId)

        // Leaving realm on the first session clears only the first session
        service.leaveRealm(firstSession.sessionToken)
        assertNull(repository.findSessionByToken(firstSession.sessionToken)?.playerId)
        assertEquals(SECOND_PLAYER_ID, repository.findSessionByToken(secondSession.sessionToken)?.playerId)

        // Logging out of the second session disconnects it and clears its character
        service.logout(secondSession.sessionToken)
        val disconnectedSession = repository.findSessionByToken(secondSession.sessionToken)
        assertNotNull(disconnectedSession?.disconnectedAt)
        assertNull(disconnectedSession?.playerId)
        assertNull(repository.findActiveRealmSession(account.id))
    }
}
