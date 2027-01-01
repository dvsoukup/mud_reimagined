package com.mudreimagined.features.admin.sysop

import com.mudreimagined.features.authentication.AccountRepository
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.shared.config.ServerConfig
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Outcome of a server-side [SysopAuthorizationService.requirePermission] check.
 */
sealed class SysopAuthorizationResult {
    /**
     * Actor holds the required permission under [role].
     */
    data class Allowed(val role: SysopRole) : SysopAuthorizationResult()

    /**
     * Actor lacks the required permission; a [SysopAuditOutcome.DENIED] entry has been recorded.
     */
    data class Denied(
        val role: SysopRole,
        val reason: String,
        val auditEntry: SysopAuditEntry,
    ) : SysopAuthorizationResult()
}

/**
 * Outcome of an administrative HTTP token check for `/api/admin/realm` endpoints.
 */
enum class AdminHttpAuthOutcome {
    /** Request is permitted (either valid token supplied or no token configured). */
    ALLOWED,

    /** Admin token is configured, but the caller omitted credentials. */
    MISSING_TOKEN,

    /** Admin token is configured, but the caller supplied a mismatched token. */
    INVALID_TOKEN,
}

/**
 * Server-side role-based access control (RBAC) service for F-022 Sysop Commands and Admin HTTP routes.
 *
 * Enforces strict permission checks mapped by [SysopRole], never trusting client claims,
 * and records every denied attempt into [SysopAuditRepository].
 *
 * @property auditRepository Audit log repository receiving denied authorization attempts.
 * @property accountRepository Optional account repository used to inspect persisted `isSysop` flags.
 * @property serverConfig Optional server configuration providing `adminToken` for HTTP admin endpoints.
 */
class SysopAuthorizationService(
    private val auditRepository: SysopAuditRepository,
    private val accountRepository: AccountRepository? = null,
    private val serverConfig: ServerConfig? = null,
) {
    private val rolesBySessionId = ConcurrentHashMap<String, SysopRole>()
    private val rolesByAccountId = ConcurrentHashMap<UUID, SysopRole>()
    private val rolesByPlayerName = ConcurrentHashMap<String, SysopRole>()

    /**
     * Assigns [role] directly to a live [sessionId].
     */
    fun assignRoleToSession(sessionId: String, role: SysopRole) {
        if (role == SysopRole.NONE) {
            rolesBySessionId.remove(sessionId)
        } else {
            rolesBySessionId[sessionId] = role
        }
    }

    /**
     * Assigns [role] to a persisted [accountId].
     */
    fun assignRoleToAccount(accountId: UUID, role: SysopRole) {
        if (role == SysopRole.NONE) {
            rolesByAccountId.remove(accountId)
        } else {
            rolesByAccountId[accountId] = role
        }
    }

    /**
     * Assigns [role] to a character name (case-insensitive).
     */
    fun assignRoleToPlayerName(playerName: String, role: SysopRole) {
        val key = playerName.trim().lowercase()
        if (key.isEmpty()) return
        if (role == SysopRole.NONE) {
            rolesByPlayerName.remove(key)
        } else {
            rolesByPlayerName[key] = role
        }
    }

    /**
     * Resolves the highest effective [SysopRole] held by [actor] across session, account, name,
     * and persisted account `isSysop` flag.
     *
     * @param actor Invoking player character.
     * @return Effective [SysopRole] (defaults to [SysopRole.NONE]).
     */
    fun resolveRole(actor: PlayerCharacter): SysopRole {
        val candidates = mutableListOf(SysopRole.NONE)
        rolesBySessionId[actor.sessionId]?.let { candidates.add(it) }
        rolesByPlayerName[actor.name.trim().lowercase()]?.let { candidates.add(it) }
        val accountId = actor.accountId
        if (accountId != null) {
            rolesByAccountId[accountId]?.let { candidates.add(it) }
            val account = runCatching { accountRepository?.findById(accountId) }.getOrNull()
            if (account?.isSysop == true) {
                candidates.add(SysopRole.SYSOP)
            }
            val devEmail = serverConfig?.devAutoLoginEmail?.trim()
            if (!devEmail.isNullOrEmpty() && account != null && account.email.equals(devEmail, ignoreCase = true)) {
                candidates.add(SysopRole.SUPER_ADMIN)
            }
        }
        return candidates.maxBy { it.rank }
    }

    /**
     * Returns `true` if [role] grants [permission].
     */
    fun hasPermission(role: SysopRole, permission: SysopPermission): Boolean =
        ROLE_PERMISSIONS[role]?.contains(permission) == true

    /**
     * Returns `true` if [actor]'s effective role grants [permission].
     */
    fun hasPermission(actor: PlayerCharacter, permission: SysopPermission): Boolean =
        hasPermission(resolveRole(actor), permission)

    /**
     * Returns the immutable set of [SysopPermission]s granted to [role].
     */
    fun permissionsForRole(role: SysopRole): Set<SysopPermission> =
        ROLE_PERMISSIONS[role].orEmpty()

    /**
     * Verifies that [actor] holds [permission] before executing [command].
     *
     * When unauthorized, immediately records a [SysopAuditOutcome.DENIED] entry in [auditRepository]
     * and returns [SysopAuthorizationResult.Denied].
     *
     * @param actor Invoking player character.
     * @param permission Required capability.
     * @param command Canonical sysop command being attempted.
     * @param arguments Raw command arguments for audit logging.
     * @return [SysopAuthorizationResult.Allowed] or [SysopAuthorizationResult.Denied].
     */
    fun requirePermission(
        actor: PlayerCharacter,
        permission: SysopPermission,
        command: String,
        arguments: String = "",
    ): SysopAuthorizationResult {
        val role = resolveRole(actor)
        if (hasPermission(role, permission)) {
            return SysopAuthorizationResult.Allowed(role)
        }

        val reason = if (role == SysopRole.NONE) {
            "Permission denied: you do not have sysop privileges to execute '$command'."
        } else {
            "Permission denied: role '${role.displayName}' lacks '${permission.name}' permission for '$command'."
        }
        val auditEntry = auditRepository.record(
            SysopAuditEntry(
                actorSessionId = actor.sessionId,
                actorName = actor.name,
                actorAccountId = actor.accountId,
                actorRole = role,
                command = command,
                arguments = arguments,
                permission = permission,
                outcome = SysopAuditOutcome.DENIED,
                detail = reason,
            ),
        )
        return SysopAuthorizationResult.Denied(role = role, reason = reason, auditEntry = auditEntry)
    }

    /**
     * Validates an HTTP admin token against [ServerConfig.adminToken] for `/api/admin/realm` routes.
     *
     * When [ServerConfig.adminToken] is unset or blank, requests are allowed for local dev and
     * backward-compatible test execution. When configured, constant-time comparison is enforced
     * and denied attempts are recorded in [auditRepository].
     *
     * @param providedToken Token extracted from `X-Sysop-Token` or `Authorization: Bearer <token>`.
     * @param endpoint Target HTTP route path for audit logging.
     * @return [AdminHttpAuthOutcome] describing whether access is permitted.
     */
    fun authorizeAdminHttpRequest(providedToken: String?, endpoint: String): AdminHttpAuthOutcome {
        val expected = serverConfig?.adminToken?.trim()
        if (expected.isNullOrEmpty()) {
            return AdminHttpAuthOutcome.ALLOWED
        }

        val candidate = providedToken?.trim()
        if (candidate.isNullOrEmpty()) {
            auditRepository.record(
                SysopAuditEntry(
                    actorSessionId = HTTP_ADMIN_SESSION_ID,
                    actorName = HTTP_ADMIN_ACTOR_NAME,
                    actorRole = SysopRole.NONE,
                    command = endpoint,
                    arguments = "",
                    permission = SysopPermission.RELOAD_CONTENT,
                    outcome = SysopAuditOutcome.DENIED,
                    detail = "Missing X-Sysop-Token or Authorization Bearer token for $endpoint.",
                ),
            )
            return AdminHttpAuthOutcome.MISSING_TOKEN
        }

        val matches = MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            candidate.toByteArray(StandardCharsets.UTF_8),
        )
        if (!matches) {
            auditRepository.record(
                SysopAuditEntry(
                    actorSessionId = HTTP_ADMIN_SESSION_ID,
                    actorName = HTTP_ADMIN_ACTOR_NAME,
                    actorRole = SysopRole.NONE,
                    command = endpoint,
                    arguments = "",
                    permission = SysopPermission.RELOAD_CONTENT,
                    outcome = SysopAuditOutcome.DENIED,
                    detail = "Invalid admin token supplied for $endpoint.",
                ),
            )
            return AdminHttpAuthOutcome.INVALID_TOKEN
        }

        auditRepository.record(
            SysopAuditEntry(
                actorSessionId = HTTP_ADMIN_SESSION_ID,
                actorName = HTTP_ADMIN_ACTOR_NAME,
                actorRole = SysopRole.SYSOP,
                command = endpoint,
                arguments = "",
                permission = SysopPermission.RELOAD_CONTENT,
                outcome = SysopAuditOutcome.ALLOWED,
                detail = "Authorized HTTP admin request to $endpoint.",
            ),
        )
        return AdminHttpAuthOutcome.ALLOWED
    }

    companion object {
        private const val HTTP_ADMIN_SESSION_ID = "http-admin"
        private const val HTTP_ADMIN_ACTOR_NAME = "http-admin"

        private val MODERATOR_PERMISSIONS: Set<SysopPermission> = setOf(
            SysopPermission.WHERE,
            SysopPermission.ROOM_INFO,
            SysopPermission.INSPECT_PLAYER,
            SysopPermission.KICK_PLAYER,
            SysopPermission.MUTE_PLAYER,
            SysopPermission.BROADCAST,
            SysopPermission.VIEW_AUDIT_LOG,
        )

        private val GAME_MASTER_PERMISSIONS: Set<SysopPermission> = MODERATOR_PERMISSIONS + setOf(
            SysopPermission.TELEPORT,
            SysopPermission.SUMMON,
            SysopPermission.SPAWN_MOB,
            SysopPermission.DESPAWN_MOB,
            SysopPermission.CREATE_ITEM,
            SysopPermission.RESET_ROOM,
            SysopPermission.HEAL_PLAYER,
            SysopPermission.GRANT_SPELL,
            SysopPermission.BAN_PLAYER,
        )

        private val SYSOP_PERMISSIONS: Set<SysopPermission> = GAME_MASTER_PERMISSIONS + setOf(
            SysopPermission.SET_STAT,
            SysopPermission.RELOAD_CONTENT,
            SysopPermission.MANAGE_ACCESS,
            SysopPermission.BOARD_RESET,
        )

        private val ROLE_PERMISSIONS: Map<SysopRole, Set<SysopPermission>> = mapOf(
            SysopRole.NONE to emptySet(),
            SysopRole.MODERATOR to MODERATOR_PERMISSIONS,
            SysopRole.GAME_MASTER to GAME_MASTER_PERMISSIONS,
            SysopRole.SYSOP to SYSOP_PERMISSIONS,
            SysopRole.SUPER_ADMIN to SysopPermission.entries.toSet(),
        )
    }
}
