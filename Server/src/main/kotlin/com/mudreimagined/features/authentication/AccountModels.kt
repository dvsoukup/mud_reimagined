package com.mudreimagined.features.authentication

import java.time.Instant

data class Account(
    val id: Int,
    val email: String,
    val passwordHash: String,
    val status: String = "active",
    val isSysop: Boolean = false,
    val lastKnownIp: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    val lastLoginAt: Instant? = null,
)

data class AccountSession(
    val id: Int,
    val accountId: Int,
    val playerId: Int?,
    val sessionToken: String,
    val ipAddress: String?,
    val connectedAt: Instant,
    val lastActivityAt: Instant,
    val disconnectedAt: Instant?,
)

data class AccountCharacterSummary(
    val playerId: Int,
    val accountId: Int,
    val firstName: String,
    val lastName: String,
    val raceId: Int,
    val classId: Int,
    val level: Int,
    val mapId: Int,
    val roomId: Int,
) {
    val fullName: String
        get() = if (lastName.isBlank()) firstName else "$firstName $lastName"
}
