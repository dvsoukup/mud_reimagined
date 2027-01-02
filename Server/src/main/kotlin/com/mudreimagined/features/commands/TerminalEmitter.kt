package com.mudreimagined.features.commands

import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.styledSegmentProto
import com.mudreimagined.protocol.terminalOutputEvent
import com.mudreimagined.shared.bus.MessageBus

/**
 * Semantic MajorMUD color roles mapped by the client to exact ANSI/MajorMUD palette colors.
 */
object MudColorRole {
    const val ROOM_NAME = "room_name"
    const val DEFAULT = "default"
    const val ROOM_NOTICE = "room_notice"
    const val ALSO_HERE_LABEL = "also_here_label"
    const val ALSO_HERE_PLAYER = "also_here_player"
    const val MONSTER_HOSTILE = "monster_hostile"
    const val MONSTER_GUARD = "monster_guard"
    const val MONSTER_PEACEFUL = "monster_peaceful"
    const val EXITS = "exits"
    const val COMBAT_HIT = "combat_hit"
    const val COMBAT_MISS = "combat_miss"
    const val COMBAT_GOOD = "combat_good"
    const val COMBAT_TOGGLE = "combat_toggle"
    const val SPELL_HOSTILE = "spell_hostile"
    const val SPELL_BENEFICIAL = "spell_beneficial"
    const val SPELL_FAIL = "spell_fail"
    const val DEATH = "death"
    const val UNCONSCIOUS = "unconscious"
    const val MOVEMENT_NAME = "movement_name"
    const val MOVEMENT_MOB_NAME = "movement_mob_name"
    const val MOVEMENT_TEXT = "movement_text"
    const val WHO_REP_GOOD = "who_rep_good"
    const val WHO_REP_OUTLAW = "who_rep_outlaw"
    const val WHO_REP_CRIMINAL = "who_rep_criminal"
    const val WHO_REP_FIEND = "who_rep_fiend"
    const val WHO_REP_SEEDY = "who_rep_seedy"
    const val STAT_LABEL = "stat_label"
    const val STAT_VALUE = "stat_value"
    const val STAT_MODIFIED = "stat_modified"
    const val HP_HEALTHY = "hp_healthy"
    const val HP_WARNING = "hp_warning"
    const val HP_CRITICAL = "hp_critical"
    const val ENCUM_NONE = "encum_none"
    const val ENCUM_LIGHT = "encum_light"
    const val ENCUM_MEDIUM = "encum_medium"
    const val ENCUM_HEAVY = "encum_heavy"
    const val HELP_TOPIC = "help_topic"
    const val HELP_BADGE = "help_badge"
    const val HELP_LABEL = "help_label"
    const val HELP_DIVIDER = "help_divider"
    const val HELP_COMMAND = "help_command"
    const val HELP_TEXT = "help_text"
}

class TerminalEmitter(
    private val messageBus: MessageBus,
) {
    suspend fun sendToSession(
        sessionId: String,
        segments: List<Pair<String, String>>,
        category: String = "system",
        newline: Boolean = true,
    ) {
        val payload = terminalOutputEvent {
            this.category = category
            this.newline = newline
            this.segments.addAll(
                segments.map { (text, role) ->
                    styledSegmentProto {
                        this.text = text
                        this.role = role
                    }
                },
            )
        }
        messageBus.publish(
            eventEnvelope {
                type = "terminal.output"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "session:$sessionId"
            },
        )
    }

    suspend fun sendLineToSession(
        sessionId: String,
        text: String,
        role: String = MudColorRole.DEFAULT,
        category: String = "system",
    ) {
        sendToSession(sessionId, listOf(text to role), category, newline = true)
    }

    suspend fun sendToRoom(
        roomId: String,
        segments: List<Pair<String, String>>,
        category: String = "system",
        newline: Boolean = true,
    ) {
        val payload = terminalOutputEvent {
            this.category = category
            this.newline = newline
            this.segments.addAll(
                segments.map { (text, role) ->
                    styledSegmentProto {
                        this.text = text
                        this.role = role
                    }
                },
            )
        }
        messageBus.publish(
            eventEnvelope {
                type = "terminal.output"
                this.payload = payload.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                scope = "room:$roomId"
            },
        )
    }

    suspend fun sendPrompt(player: PlayerCharacter) {
        val hpPct = if (player.maxHp > 0) (player.currentHp * 100) / player.maxHp else 0
        val hpRole = when {
            hpPct > 50 -> MudColorRole.HP_HEALTHY
            hpPct > 25 -> MudColorRole.HP_WARNING
            else -> MudColorRole.HP_CRITICAL
        }
        val stateTag = when {
            player.isResting -> " (Resting)"
            player.isMeditating -> " (Meditating)"
            else -> ""
        }
        val resLabel = player.charClass.magerySchool.resourceLabel
        val segs = mutableListOf<Pair<String, String>>()
        if (player.maxMana > 0 && resLabel.isNotEmpty()) {
            segs += "[HP=" to MudColorRole.DEFAULT
            segs += "${player.currentHp}" to hpRole
            segs += "/$resLabel=" to MudColorRole.DEFAULT
            segs += "${player.currentMana}" to MudColorRole.HP_HEALTHY
            segs += "]:$stateTag" to MudColorRole.DEFAULT
        } else {
            segs += "[HP=" to MudColorRole.DEFAULT
            segs += "${player.currentHp}" to hpRole
            segs += "$stateTag]:" to MudColorRole.DEFAULT
        }
        sendToSession(player.sessionId, segs, category = "prompt", newline = true)
    }
}
