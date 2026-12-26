package com.mudreimagined.features.authentication

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultAccountService] using an in-memory fake [AccountRepository]
 * so account registration, login, character cap, and realm session rules are verified
 * without a live PostgreSQL database.
 */
class AccountServiceTest {

    companion object {
        private const val VALID_EMAIL = "Hero@Example.com"
        private const val NORMALIZED_EMAIL = "hero@example.com"
        private const val INVALID_EMAIL = "not-an-email"
        private const val PASSWORD_HASH = "hashed-secret-value"
        private const val CLIENT_IP = "127.0.0.1"
        private const val FIRST_PLAYER_ID = 101
        private const val SECOND_PLAYER_ID = 102
        private const val SUSPENDED_STATUS = "suspended"
        private const val BELOW_CAP_CHARACTER_COUNT = AccountService.MAX_CHARACTERS_PER_ACCOUNT - 1
    }

    /**
     * In-memory fake implementation of [AccountRepository] for deterministic unit testing.
     */
    private class FakeAccountRepository : AccountRepository {
        private var nextAccountId = 1
        private var nextSessionId = 1
        val accounts = mutableListOf<Account>()
        val sessions = mutableListOf<AccountSession>()
        val characterCounts = mutableMapOf<Int, Int>()
        val characterSummaries = mutableMapOf<Int, List<AccountCharacterSummary>>()
        var lastLoginUpdateCount = 0

        override fun createAccount(email: String, passwordHash: String, isSysop: Boolean): Account {
            val account = Account(
                id = nextAccountId++,
                email = email,
                passwordHash = passwordHash,
                isSysop = isSysop,
            )
            accounts.add(account)
            return account
        }

        override fun findById(accountId: Int): Account? = accounts.firstOrNull { it.id == accountId }

        override fun findByEmail(email: String): Account? =
            accounts.firstOrNull { it.email.equals(email.trim(), ignoreCase = true) }

        override fun updateLastLogin(accountId: Int, ipAddress: String?) {
            lastLoginUpdateCount += 1
        }

        override fun countCharacters(accountId: Int): Int = characterCounts[accountId] ?: 0

        override fun listCharacters(accountId: Int): List<AccountCharacterSummary> =
            characterSummaries[accountId] ?: emptyList()

        override fun createSession(accountId: Int, sessionToken: String, ipAddress: String?): AccountSession {
            val now = Instant.now()
            val session = AccountSession(
                id = nextSessionId++,
                accountId = accountId,
                playerId = null,
                sessionToken = sessionToken,
                ipAddress = ipAddress,
                connectedAt = now,
                lastActivityAt = now,
                disconnectedAt = null,
            )
            sessions.add(session)
            return session
        }

        override fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession> {
            val index = sessions.indexOfFirst {
                it.sessionToken == sessionToken && it.accountId == accountId && it.disconnectedAt == null
            }
            if (index < 0) {
                return Result.failure(IllegalStateException("Active session not found for account."))
            }
            val updated = sessions[index].copy(playerId = playerId, lastActivityAt = Instant.now())
            sessions[index] = updated
            return Result.success(updated)
        }

        override fun leaveRealm(sessionToken: String) {
            val index = sessions.indexOfFirst { it.sessionToken == sessionToken && it.disconnectedAt == null }
            if (index >= 0) {
                sessions[index] = sessions[index].copy(playerId = null)
            }
        }

        override fun disconnectSession(sessionToken: String) {
            val index = sessions.indexOfFirst { it.sessionToken == sessionToken && it.disconnectedAt == null }
            if (index >= 0) {
                sessions[index] = sessions[index].copy(playerId = null, disconnectedAt = Instant.now())
            }
        }

        override fun findActiveRealmSession(accountId: Int): AccountSession? =
            sessions.firstOrNull {
                it.accountId == accountId && it.disconnectedAt == null && it.playerId != null
            }

        override fun findSessionByToken(sessionToken: String): AccountSession? =
            sessions.firstOrNull { it.sessionToken == sessionToken }
    }

    /**
     * Verifies that [DefaultAccountService.registerAccount] normalizes valid emails
     * and rejects blank, malformed, or duplicate emails.
     */
    @Test
    fun `registerAccount normalizes email and rejects invalid or duplicate registrations`() {
        val repository = FakeAccountRepository()
        val service = DefaultAccountService(repository)

        val invalidResult = service.registerAccount(INVALID_EMAIL, PASSWORD_HASH)
        assertTrue(invalidResult.isFailure)

        val blankResult = service.registerAccount("   ", PASSWORD_HASH)
        assertTrue(blankResult.isFailure)

        val createdResult = service.registerAccount("  $VALID_EMAIL  ", PASSWORD_HASH)
        assertTrue(createdResult.isSuccess)
        assertEquals(NORMALIZED_EMAIL, createdResult.getOrThrow().email)

        val duplicateResult = service.registerAccount(NORMALIZED_EMAIL, PASSWORD_HASH)
        assertTrue(duplicateResult.isFailure)
    }

    /**
     * Verifies that [DefaultAccountService.login] succeeds for active accounts,
     * updates last-login metadata, and rejects missing or non-active accounts.
     */
    @Test
    fun `login creates session for active account and rejects unknown or suspended accounts`() {
        val repository = FakeAccountRepository()
        val service = DefaultAccountService(repository)

        val missingResult = service.login(NORMALIZED_EMAIL, CLIENT_IP)
        assertTrue(missingResult.isFailure)

        val activeAccount = service.registerAccount(NORMALIZED_EMAIL, PASSWORD_HASH).getOrThrow()
        val loginResult = service.login(VALID_EMAIL, CLIENT_IP)
        assertTrue(loginResult.isSuccess)
        assertEquals(activeAccount.id, loginResult.getOrThrow().accountId)
        assertEquals(1, repository.lastLoginUpdateCount)

        val suspendedIndex = repository.accounts.indexOfFirst { it.id == activeAccount.id }
        repository.accounts[suspendedIndex] = activeAccount.copy(status = SUSPENDED_STATUS)
        val suspendedResult = service.login(NORMALIZED_EMAIL, CLIENT_IP)
        assertTrue(suspendedResult.isFailure)
    }

    /**
     * Verifies that [DefaultAccountService.canCreateCharacter] enforces the maximum
     * character cap per account.
     */
    @Test
    fun `canCreateCharacter enforces maximum characters per account`() {
        val repository = FakeAccountRepository()
        val service = DefaultAccountService(repository)
        val account = service.registerAccount(NORMALIZED_EMAIL, PASSWORD_HASH).getOrThrow()

        repository.characterCounts[account.id] = BELOW_CAP_CHARACTER_COUNT
        assertTrue(service.canCreateCharacter(account.id))

        repository.characterCounts[account.id] = AccountService.MAX_CHARACTERS_PER_ACCOUNT
        assertFalse(service.canCreateCharacter(account.id))
    }

    /**
     * Verifies that [DefaultAccountService.enterRealm], [DefaultAccountService.leaveRealm],
     * and [DefaultAccountService.logout] enforce the single active realm character constraint.
     */
    @Test
    fun `enterRealm allows one active realm character per account and clears on leave or logout`() {
        val repository = FakeAccountRepository()
        val service = DefaultAccountService(repository)
        val account = service.registerAccount(NORMALIZED_EMAIL, PASSWORD_HASH).getOrThrow()

        val firstSession = service.login(NORMALIZED_EMAIL, CLIENT_IP).getOrThrow()
        val secondSession = service.login(NORMALIZED_EMAIL, CLIENT_IP).getOrThrow()

        val firstEnter = service.enterRealm(firstSession.sessionToken, account.id, FIRST_PLAYER_ID)
        assertTrue(firstEnter.isSuccess)
        assertEquals(FIRST_PLAYER_ID, firstEnter.getOrThrow().playerId)

        val blockedSecondEnter = service.enterRealm(secondSession.sessionToken, account.id, SECOND_PLAYER_ID)
        assertTrue(blockedSecondEnter.isFailure)

        service.leaveRealm(firstSession.sessionToken)
        assertNull(repository.findActiveRealmSession(account.id))

        val allowedSecondEnter = service.enterRealm(secondSession.sessionToken, account.id, SECOND_PLAYER_ID)
        assertTrue(allowedSecondEnter.isSuccess)

        service.logout(secondSession.sessionToken)
        val disconnectedSession = repository.findSessionByToken(secondSession.sessionToken)
        assertNotNull(disconnectedSession?.disconnectedAt)
        assertNull(disconnectedSession?.playerId)
    }
}
