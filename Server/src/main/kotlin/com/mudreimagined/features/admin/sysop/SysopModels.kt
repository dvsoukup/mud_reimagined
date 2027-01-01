package com.mudreimagined.features.admin.sysop

import java.util.UUID

/**
 * Hierarchical administrative privilege levels for F-022 Sysop & World Tools.
 *
 * @property rank Monotonic privilege rank (`0` for standard players up to `4` for super admins).
 * @property displayName Human-readable role title.
 */
enum class SysopRole(val rank: Int, val displayName: String) {
    NONE(0, "Player"),
    MODERATOR(1, "Moderator"),
    GAME_MASTER(2, "Game Master"),
    SYSOP(3, "Sysop"),
    SUPER_ADMIN(4, "Super Admin"),
}

/**
 * Fine-grained capabilities enforced by [SysopAuthorizationService] before executing
 * any sysop command or administrative HTTP endpoint.
 */
enum class SysopPermission {
    // World & Navigation
    TELEPORT,
    SUMMON,
    WHERE,
    ROOM_INFO,

    // Spawning & World Control
    SPAWN_MOB,
    DESPAWN_MOB,
    CREATE_ITEM,
    RESET_ROOM,
    RELOAD_CONTENT,

    // Inspection & Character Modification
    INSPECT_PLAYER,
    SET_STAT,
    HEAL_PLAYER,
    GRANT_SPELL,

    // Account & Player Moderation
    KICK_PLAYER,
    MUTE_PLAYER,
    BAN_PLAYER,
    BROADCAST,
    VIEW_AUDIT_LOG,
    MANAGE_ACCESS,
    BOARD_RESET,
}

/**
 * Outcome recorded for every audited sysop invocation.
 */
enum class SysopAuditOutcome {
    ALLOWED,
    DENIED,
    FAILED,
}

/**
 * Immutable structured audit record capturing a sysop command or admin HTTP request.
 *
 * @property id Monotonic sequence number assigned by [SysopAuditRepository].
 * @property timestampEpochMs Epoch millisecond timestamp when the event was recorded.
 * @property actorSessionId Session ID of the invoking actor (or `"http-admin"` for REST endpoints).
 * @property actorName Character or operator name of the actor.
 * @property actorAccountId Optional database account ID of the actor.
 * @property actorRole Resolved [SysopRole] of the actor at invocation time.
 * @property command Canonical sysop subcommand or HTTP route name.
 * @property arguments Raw arguments supplied to the command.
 * @property permission Required [SysopPermission], if applicable.
 * @property outcome Whether the attempt was [SysopAuditOutcome.ALLOWED], [SysopAuditOutcome.DENIED], or [SysopAuditOutcome.FAILED].
 * @property detail Human-readable result summary or denial reason.
 */
data class SysopAuditEntry(
    val id: Long = 0L,
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val actorSessionId: String,
    val actorName: String,
    val actorAccountId: UUID? = null,
    val actorRole: SysopRole,
    val command: String,
    val arguments: String,
    val permission: SysopPermission?,
    val outcome: SysopAuditOutcome,
    val detail: String,
)

/**
 * Structured return value produced by [SysopCommandService] for every sysop command execution.
 *
 * @property success Whether the command completed without error.
 * @property authorized Whether the actor held sufficient permissions to run the command.
 * @property message Primary summary message emitted to the actor.
 * @property lines Full list of output lines emitted to the actor's terminal.
 * @property auditEntry Recorded [SysopAuditEntry] associated with this invocation, if any.
 */
data class SysopCommandResult(
    val success: Boolean,
    val authorized: Boolean = true,
    val message: String,
    val lines: List<String> = listOf(message),
    val auditEntry: SysopAuditEntry? = null,
)

/**
 * Live moderation state tracked for a player or account (mute / ban status).
 *
 * @property targetKey Normalized player name or account key.
 * @property isMuted Whether the target is currently muted from public chat.
 * @property muteReason Reason supplied when muted.
 * @property mutedBy Actor name who applied the mute.
 * @property mutedAtEpochMs Epoch timestamp when the mute was applied.
 * @property isBanned Whether the target is currently banned from the realm.
 * @property banReason Reason supplied when banned.
 * @property bannedBy Actor name who applied the ban.
 * @property bannedAtEpochMs Epoch timestamp when the ban was applied.
 */
data class PlayerModerationState(
    val targetKey: String,
    val isMuted: Boolean = false,
    val muteReason: String = "",
    val mutedBy: String = "",
    val mutedAtEpochMs: Long = 0L,
    val isBanned: Boolean = false,
    val banReason: String = "",
    val bannedBy: String = "",
    val bannedAtEpochMs: Long = 0L,
)
