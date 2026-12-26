package com.mudreimagined.features.authentication

import java.util.UUID

interface AccountService {
    fun registerAccount(email: String, passwordHash: String): Result<Account>
    fun login(email: String, ipAddress: String? = null): Result<AccountSession>
    fun listCharacters(accountId: Int): List<AccountCharacterSummary>
    fun canCreateCharacter(accountId: Int): Boolean
    fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession>
    fun leaveRealm(sessionToken: String)
    fun logout(sessionToken: String)

    companion object {
        const val MAX_CHARACTERS_PER_ACCOUNT = 20
    }
}

class DefaultAccountService(
    private val accountRepository: AccountRepository,
) : AccountService {

    override fun registerAccount(email: String, passwordHash: String): Result<Account> {
        val normalized = email.trim().lowercase()
        if (normalized.isEmpty() || !normalized.contains('@')) {
            return Result.failure(IllegalArgumentException("A valid email address is required."))
        }
        if (accountRepository.findByEmail(normalized) != null) {
            return Result.failure(IllegalStateException("An account with email '$normalized' already exists."))
        }
        return Result.success(accountRepository.createAccount(normalized, passwordHash))
    }

    override fun login(email: String, ipAddress: String?): Result<AccountSession> {
        val account = accountRepository.findByEmail(email)
            ?: return Result.failure(IllegalArgumentException("Account not found for email '${email.trim()}'."))
        if (account.status != "active") {
            return Result.failure(IllegalStateException("Account is currently ${account.status}."))
        }
        accountRepository.updateLastLogin(account.id, ipAddress)
        val token = UUID.randomUUID().toString()
        val session = accountRepository.createSession(account.id, token, ipAddress)
        return Result.success(session)
    }

    override fun listCharacters(accountId: Int): List<AccountCharacterSummary> =
        accountRepository.listCharacters(accountId)

    override fun canCreateCharacter(accountId: Int): Boolean =
        accountRepository.countCharacters(accountId) < AccountService.MAX_CHARACTERS_PER_ACCOUNT

    override fun enterRealm(sessionToken: String, accountId: Int, playerId: Int): Result<AccountSession> {
        val activeRealmSession = accountRepository.findActiveRealmSession(accountId)
        if (activeRealmSession != null && activeRealmSession.sessionToken != sessionToken) {
            return Result.failure(
                IllegalStateException(
                    "Account already has character ${activeRealmSession.playerId} logged into the realm."
                )
            )
        }
        return accountRepository.enterRealm(sessionToken, accountId, playerId)
    }

    override fun leaveRealm(sessionToken: String) {
        accountRepository.leaveRealm(sessionToken)
    }

    override fun logout(sessionToken: String) {
        accountRepository.disconnectSession(sessionToken)
    }
}
