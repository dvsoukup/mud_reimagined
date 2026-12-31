package com.mudreimagined.features.character

import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter
import kotlin.math.ceil

/**
 * Result of requesting a realm exit via `x` / `exit` / `quit` / `logout` or the UI Logout button.
 */
sealed class LogoutRequestResult {
    /** Player is actively in combat and must disengage + cool down before exiting. */
    data object BlockedInCombat : LogoutRequestResult()

    /** Player recently participated in combat and must wait [remainingSeconds] more seconds. */
    data class BlockedCombatCooldown(val remainingSeconds: Int) : LogoutRequestResult()

    /** Player is already kneeling in an active 10-second logout countdown. */
    data class AlreadyLoggingOut(val remainingSeconds: Int) : LogoutRequestResult()

    /** Player knelt down and began the 10-second logout countdown completing at [readyAtEpochMs]. */
    data class Started(val readyAtEpochMs: Long) : LogoutRequestResult()
}

/**
 * Coordinates the MajorMUD-style 10-second kneel-to-exit logout channel and the 30-second
 * post-combat cooldown gate before a character may safely leave the realm.
 */
class RealmLogoutService(
    private val characterService: CharacterService,
    private val terminal: TerminalEmitter,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Callback invoked once a player's 10-second logout countdown finishes without interruption.
     * Wired by [com.mudreimagined.Application] to release the realm lock, clean up session services,
     * and notify the client to return to character select.
     */
    @Volatile
    var onLogoutCompleted: (suspend (PlayerCharacter) -> Unit)? = null

    /**
     * Attempts to begin the 10-second kneel-to-exit sequence for [player].
     * Enforces both active combat rejection and the 30-second post-combat cooldown period.
     */
    suspend fun requestLogout(player: PlayerCharacter): LogoutRequestResult {
        val nowMs = clock()
        if (player.inCombat) {
            terminal.sendLineToSession(
                player.sessionId,
                "You cannot exit the realm while in combat! Disengage and wait ${COMBAT_COOLDOWN_SECONDS} seconds to cool down.",
                MudColorRole.COMBAT_HIT,
                "system",
            )
            return LogoutRequestResult.BlockedInCombat
        }

        val cooldownRemainingMs = player.combatCooldownRemainingMs(nowMs)
        if (cooldownRemainingMs > 0L) {
            val remainingSec = ceil(cooldownRemainingMs / MILLIS_PER_SECOND).toInt().coerceAtLeast(1)
            val unit = if (remainingSec == 1) "second" else "seconds"
            terminal.sendLineToSession(
                player.sessionId,
                "You are still cooling down from combat. Wait $remainingSec more $unit before you can leave the realm.",
                MudColorRole.COMBAT_HIT,
                "system",
            )
            return LogoutRequestResult.BlockedCombatCooldown(remainingSec)
        }

        if (player.isLoggingOut) {
            val remainingMs = (player.logoutReadyAtMs - nowMs).coerceAtLeast(0L)
            val remainingSec = ceil(remainingMs / MILLIS_PER_SECOND).toInt().coerceAtLeast(1)
            terminal.sendLineToSession(
                player.sessionId,
                "You are already kneeling to exit the realm (${remainingSec}s remaining).",
                MudColorRole.MOVEMENT_TEXT,
                "system",
            )
            return LogoutRequestResult.AlreadyLoggingOut(remainingSec)
        }

        player.isResting = false
        player.isMeditating = false
        player.isSneaking = false
        player.isLoggingOut = true
        player.isKneeling = true
        player.logoutStartedAtMs = nowMs
        player.logoutReadyAtMs = nowMs + PlayerCharacter.LOGOUT_CHANNEL_DURATION_MS

        terminal.sendLineToSession(
            player.sessionId,
            "You kneel down to exit the realm... (${LOGOUT_DURATION_SECONDS} seconds)",
            MudColorRole.MOVEMENT_TEXT,
            "system",
        )
        for (other in characterService.charactersInRoom(player.roomId, player.realmId)) {
            if (other.sessionId != player.sessionId) {
                terminal.sendLineToSession(
                    other.sessionId,
                    "${player.name} kneels down to exit the realm.",
                    MudColorRole.MOVEMENT_TEXT,
                    "room",
                )
            }
        }
        characterService.publishState(player)
        return LogoutRequestResult.Started(player.logoutReadyAtMs)
    }

    /**
     * Cancels an active logout countdown for [player] and notifies them with [reason].
     */
    suspend fun cancelLogout(player: PlayerCharacter, reason: String = DEFAULT_CANCEL_REASON): Boolean {
        if (!player.cancelLogout()) return false
        terminal.sendLineToSession(player.sessionId, reason, MudColorRole.COMBAT_HIT, "system")
        characterService.publishState(player)
        return true
    }

    /**
     * Evaluates all currently kneeling players on every 1-second fast world tick, cancelling
     * any countdown interrupted by combat and completing any countdown that has reached 10 seconds.
     */
    suspend fun tickLogouts(nowMs: Long = clock()) {
        val kneeling = characterService.allCharacters().filter { it.isLoggingOut }
        for (player in kneeling) {
            if (player.inCombat || player.lastCombatEpochMs > player.logoutStartedAtMs) {
                cancelLogout(player, "Combat interrupted your exit from the realm!")
                continue
            }
            if (nowMs >= player.logoutReadyAtMs) {
                player.cancelLogout()
                terminal.sendLineToSession(
                    player.sessionId,
                    "You fade from the realm...",
                    MudColorRole.MOVEMENT_TEXT,
                    "system",
                )
                for (other in characterService.charactersInRealm(player.realmId)) {
                    if (other.sessionId != player.sessionId) {
                        terminal.sendLineToSession(
                            other.sessionId,
                            "${player.name} has left the realm!",
                            MudColorRole.DEFAULT,
                            "system",
                        )
                    }
                }
                onLogoutCompleted?.invoke(player)
            }
        }
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000.0
        private const val COMBAT_COOLDOWN_SECONDS = (PlayerCharacter.COMBAT_LOGOUT_COOLDOWN_MS / 1_000L).toInt()
        private const val LOGOUT_DURATION_SECONDS = (PlayerCharacter.LOGOUT_CHANNEL_DURATION_MS / 1_000L).toInt()
        private const val DEFAULT_CANCEL_REASON = "You stand up, cancelling your exit from the realm."
    }
}
