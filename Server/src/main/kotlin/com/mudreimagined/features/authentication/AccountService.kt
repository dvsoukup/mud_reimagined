package com.mudreimagined.features.authentication

import java.util.UUID

/**
 * Domain service for account registration, salted password login, TOTP 2FA,
 * character roster caps (up to 20 per account), and single-character realm entry.
 */
interface AccountService {
    /**
     * Registers a new account after validating email format, password length,
     * profanity rules (including the email local-part), and uniqueness.
     *
     * @param email User's email address.
     * @param password Plaintext password to be hashed with a per-user salt.
     * @param displayName Optional display name; defaults to the email local-part when omitted.
     * @return [Result.success] with the created [Account], or [Result.failure] on validation error.
     */
    fun registerAccount(
        email: String,
        password: String,
        displayName: String? = null,
        phoneNumber: String? = null,
    ): Result<Account>

    /**
     * Authenticates an account with email, password, and optional TOTP or phone 2FA code,
     * creating a new [AccountSession] on success.
     */
    fun login(
        email: String,
        password: String,
        totpCode: String? = null,
        ipAddress: String? = null,
        phoneCode: String? = null,
    ): Result<AccountSession>

    /**
     * Creates an additional concurrent [AccountSession] for the same account as an active [parentSessionToken],
     * enabling multi-character play across tabs without re-entering credentials.
     */
    fun createChildSession(parentSessionToken: String, ipAddress: String? = null): Result<AccountSession>

    /**
     * Local development-only login that creates a session for an existing active account by [email]
     * without password or 2FA verification. Must only be invoked when the server explicitly enables
     * `DEV_AUTO_LOGIN_EMAIL` / `server.devAutoLoginEmail`.
     */
    fun devLogin(email: String, ipAddress: String? = null): Result<AccountSession>

    /**
     * Initiates TOTP 2FA enrollment for [accountId], storing a pending secret and returning
     * the Base32 secret plus `otpauth://` provisioning URI.
     *
     * @param accountId Account identifier.
     * @return [Result.success] with [TwoFactorSetup], or [Result.failure] if account not found.
     */
    fun enableTwoFactor(accountId: UUID): Result<TwoFactorSetup>

    /**
     * Verifies a 6-digit TOTP [code] against the pending secret and activates 2FA on [accountId].
     *
     * @param accountId Account identifier.
     * @param code 6-digit TOTP verification code from the user's authenticator app.
     * @return [Result.success] if activated, or [Result.failure] if setup is missing or code invalid.
     */
    fun verifyAndActivateTwoFactor(accountId: UUID, code: String): Result<Unit>

    /**
     * Lists all characters belonging to [accountId].
     */
    fun listCharacters(accountId: UUID): List<AccountCharacterSummary>

    /**
     * Returns `true` if [accountId] has fewer than [MAX_CHARACTERS_PER_ACCOUNT] characters.
     */
    fun canCreateCharacter(accountId: UUID): Boolean

    /**
     * Binds [sessionToken] to [playerId] so the character enters the live realm,
     * strictly enforcing at most one active realm character per account.
     */
    fun enterRealm(sessionToken: String, accountId: UUID, playerId: UUID): Result<AccountSession>

    /**
     * Releases the active realm character bound to [sessionToken] while keeping the session open.
     */
    fun leaveRealm(sessionToken: String)

    /**
     * Disconnects [sessionToken] and clears any active realm character binding.
     */
    fun logout(sessionToken: String)

    /**
     * Looks up a session by [sessionToken].
     */
    fun findSession(sessionToken: String): AccountSession?

    companion object {
        const val MAX_CHARACTERS_PER_ACCOUNT = 20
        const val MIN_PASSWORD_LENGTH = 8
    }
}

/**
 * Default implementation of [AccountService] with constructor-injected security and persistence collaborators.
 */
class DefaultAccountService(
    private val accountRepository: AccountRepository,
    private val passwordHasher: PasswordHasher,
    private val totpAuthenticator: TotpAuthenticator,
    private val profanityFilter: ProfanityFilter,
    private val phoneTwoFactorService: PhoneTwoFactorService? = null,
) : AccountService {

    override fun registerAccount(
        email: String,
        password: String,
        displayName: String?,
        phoneNumber: String?,
    ): Result<Account> {
        val normalizedEmail = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(normalizedEmail)) {
            return Result.failure(IllegalArgumentException("A valid email address is required."))
        }
        if (password.length < AccountService.MIN_PASSWORD_LENGTH) {
            return Result.failure(
                IllegalArgumentException(
                    "Password must be at least ${AccountService.MIN_PASSWORD_LENGTH} characters long.",
                ),
            )
        }

        // Reject offensive email local-parts even when no separate display name is provided.
        val emailCheck = profanityFilter.validateEmailLocalPart(normalizedEmail)
        if (emailCheck.isFailure) {
            return Result.failure(emailCheck.exceptionOrNull()!!)
        }

        val effectiveDisplayName = displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: normalizedEmail.substringBefore('@')
        val nameCheck = profanityFilter.validateName(effectiveDisplayName, DISPLAY_NAME_LABEL)
        if (nameCheck.isFailure) {
            return Result.failure(nameCheck.exceptionOrNull()!!)
        }

        val normalizedPhone = if (!phoneNumber.isNullOrBlank()) {
            val phoneCheck = PhoneNumberNormalizer.normalize(phoneNumber)
            if (phoneCheck.isFailure) {
                return Result.failure(phoneCheck.exceptionOrNull()!!)
            }
            phoneCheck.getOrThrow()
        } else {
            null
        }

        if (accountRepository.findByEmail(normalizedEmail) != null) {
            return Result.failure(
                IllegalStateException("An account with email '$normalizedEmail' already exists."),
            )
        }

        val hashedPassword = passwordHasher.hash(password)
        val created = accountRepository.createAccount(
            email = normalizedEmail,
            passwordHash = hashedPassword,
            displayName = nameCheck.getOrThrow(),
            phoneNumber = normalizedPhone,
            phone2faEnabled = normalizedPhone != null,
        )
        return Result.success(created)
    }

    override fun login(
        email: String,
        password: String,
        totpCode: String?,
        ipAddress: String?,
        phoneCode: String?,
    ): Result<AccountSession> {
        val emailCheck = profanityFilter.validateEmailLocalPart(email)
        if (emailCheck.isFailure) {
            return Result.failure(emailCheck.exceptionOrNull()!!)
        }
        val account = accountRepository.findByEmail(email)
            ?: return Result.failure(IllegalArgumentException("Invalid email or password."))
        if (account.status != Account.ACTIVE_STATUS) {
            return Result.failure(IllegalStateException("Account is currently ${account.status}."))
        }
        if (!passwordHasher.verify(password, account.passwordHash)) {
            return Result.failure(IllegalArgumentException("Invalid email or password."))
        }
        if (account.phone2faEnabled && !account.phoneNumber.isNullOrBlank() && phoneTwoFactorService != null) {
            if (phoneCode.isNullOrBlank()) {
                val receipt = phoneTwoFactorService.issueCode(account.id, account.phoneNumber)
                return Result.failure(
                    PhoneTwoFactorRequiredException(
                        maskedPhone = receipt.maskedPhone,
                        devCodeHint = receipt.devCodeHint,
                    ),
                )
            }
            val verifyResult = phoneTwoFactorService.verifyCode(account.id, phoneCode)
            if (verifyResult.isFailure) {
                return Result.failure(verifyResult.exceptionOrNull()!!)
            }
            if (!account.phoneVerified) {
                accountRepository.markPhoneVerified(account.id)
            }
        }
        if (account.totpEnabled) {
            val secret = account.totpSecret
            if (secret.isNullOrBlank() || totpCode.isNullOrBlank()) {
                return Result.failure(IllegalStateException(TOTP_REQUIRED_MESSAGE))
            }
            if (!totpAuthenticator.verifyCode(secret, totpCode)) {
                return Result.failure(IllegalArgumentException("Invalid two-factor authentication code."))
            }
        }

        accountRepository.updateLastLogin(account.id, ipAddress)
        val token = UUID.randomUUID().toString()
        val session = accountRepository.createSession(account.id, token, ipAddress)
        return Result.success(session)
    }

    override fun devLogin(email: String, ipAddress: String?): Result<AccountSession> {
        val normalizedEmail = email.trim().lowercase()
        val account = accountRepository.findByEmail(normalizedEmail)
            ?: return Result.failure(IllegalArgumentException("Dev auto-login account '$normalizedEmail' not found."))
        if (account.status != Account.ACTIVE_STATUS) {
            return Result.failure(IllegalStateException("Account is currently ${account.status}."))
        }
        accountRepository.updateLastLogin(account.id, ipAddress)
        val token = UUID.randomUUID().toString()
        val session = accountRepository.createSession(account.id, token, ipAddress)
        return Result.success(session)
    }

    override fun createChildSession(parentSessionToken: String, ipAddress: String?): Result<AccountSession> {
        val cleanToken = parentSessionToken.trim()
        if (cleanToken.isEmpty()) {
            return Result.failure(IllegalArgumentException("Session token is required."))
        }
        val parent = accountRepository.findSessionByToken(cleanToken)
            ?: return Result.failure(IllegalStateException("Parent session not found or expired."))
        if (parent.disconnectedAt != null) {
            return Result.failure(IllegalStateException("Parent session has been disconnected."))
        }
        val token = UUID.randomUUID().toString()
        val child = accountRepository.createSession(parent.accountId, token, ipAddress)
        return Result.success(child)
    }

    override fun enableTwoFactor(accountId: UUID): Result<TwoFactorSetup> {
        val account = accountRepository.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("Account $accountId not found."))
        val secret = totpAuthenticator.generateSecret()
        val uri = totpAuthenticator.buildProvisioningUri(account.email, secret)
        accountRepository.updateTwoFactorSecret(accountId, secret, enabled = false)
        return Result.success(TwoFactorSetup(secret = secret, provisioningUri = uri))
    }

    override fun verifyAndActivateTwoFactor(accountId: UUID, code: String): Result<Unit> {
        val account = accountRepository.findById(accountId)
            ?: return Result.failure(IllegalArgumentException("Account $accountId not found."))
        val secret = account.totpSecret
            ?: return Result.failure(IllegalStateException("Two-factor setup has not been initiated."))
        if (!totpAuthenticator.verifyCode(secret, code)) {
            return Result.failure(IllegalArgumentException("Invalid two-factor verification code."))
        }
        accountRepository.updateTwoFactorSecret(accountId, secret, enabled = true)
        return Result.success(Unit)
    }

    override fun listCharacters(accountId: UUID): List<AccountCharacterSummary> =
        accountRepository.listCharacters(accountId)

    override fun canCreateCharacter(accountId: UUID): Boolean =
        accountRepository.countCharacters(accountId) < AccountService.MAX_CHARACTERS_PER_ACCOUNT

    override fun enterRealm(sessionToken: String, accountId: UUID, playerId: UUID): Result<AccountSession> {
        val existingForPlayer = accountRepository.findActiveSessionByPlayerId(playerId)
        if (existingForPlayer != null &&
            existingForPlayer.accountId == accountId &&
            existingForPlayer.sessionToken != sessionToken
        ) {
            // Seamlessly log back into the same character by disconnecting its stale/previous session
            accountRepository.disconnectSession(existingForPlayer.sessionToken)
        }
        return accountRepository.enterRealm(sessionToken, accountId, playerId)
    }

    override fun leaveRealm(sessionToken: String) {
        accountRepository.leaveRealm(sessionToken)
    }

    override fun logout(sessionToken: String) {
        accountRepository.disconnectSession(sessionToken)
    }

    override fun findSession(sessionToken: String): AccountSession? =
        accountRepository.findSessionByToken(sessionToken)

    companion object {
        private val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
        private const val DISPLAY_NAME_LABEL = "Account name"
        const val TOTP_REQUIRED_MESSAGE = "Two-factor authentication code required."
    }
}
