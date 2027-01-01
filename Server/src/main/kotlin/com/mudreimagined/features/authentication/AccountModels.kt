package com.mudreimagined.features.authentication

import java.time.Instant
import java.util.UUID

/**
 * Core player account entity backing email login, 2FA, and up to 20 characters.
 */
data class Account(
    val id: UUID,
    val email: String,
    val passwordHash: String,
    val displayName: String = "",
    val phoneNumber: String? = null,
    val phoneVerified: Boolean = false,
    val phone2faEnabled: Boolean = false,
    val status: String = ACTIVE_STATUS,
    val isSysop: Boolean = false,
    val totpSecret: String? = null,
    val totpEnabled: Boolean = false,
    val lastKnownIp: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    val lastLoginAt: Instant? = null,
) {
    companion object {
        const val ACTIVE_STATUS = "active"
    }
}

/**
 * Enrollment payload returned when an account initiates TOTP 2FA setup.
 */
data class TwoFactorSetup(
    val secret: String,
    val provisioningUri: String,
)

/**
 * Active or historical authentication session for an account, optionally bound to
 * at most one character currently logged into the game realm.
 */
data class AccountSession(
    val id: Int,
    val accountId: UUID,
    val playerId: UUID?,
    val sessionToken: String,
    val ipAddress: String?,
    val connectedAt: Instant,
    val lastActivityAt: Instant,
    val disconnectedAt: Instant?,
)

/**
 * Lightweight character summary displayed on the account character selection screen.
 */
data class AccountCharacterSummary(
    val playerId: UUID,
    val accountId: UUID,
    val firstName: String,
    val lastName: String,
    val raceId: Int,
    val classId: Int,
    val level: Int,
    val mapId: Int,
    val roomId: Int,
    val realmId: Int = DEFAULT_REALM_ID,
    val realmName: String = DEFAULT_REALM_NAME,
) {
    val fullName: String
        get() = if (lastName.isBlank()) firstName else "$firstName $lastName"

    companion object {
        const val DEFAULT_REALM_ID = 1
        const val DEFAULT_REALM_NAME = "Silvermere"
    }
}
