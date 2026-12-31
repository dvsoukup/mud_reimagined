package com.mudreimagined.features.social.who

import com.mudreimagined.features.character.AlignmentTier
import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.commands.MudColorRole
import com.mudreimagined.features.commands.TerminalEmitter

/**
 * Formats the MajorMUD-style `who` adventurer directory table with right-aligned colored
 * reputation labels, left-aligned adventurer names, 30-character class title column, and
 * left-aligned Guild column under the `Guild` heading.
 */
object WhoFormatter {

    const val REPUTATION_COL_WIDTH = 8
    const val NAME_COL_WIDTH = 26
    const val SEPARATOR_WIDTH = 4 // " -  " or " x  "
    const val TITLE_COL_WIDTH = 30
    const val GUILD_COL_START = REPUTATION_COL_WIDTH + 1 + NAME_COL_WIDTH + SEPARATOR_WIDTH + TITLE_COL_WIDTH

    private const val HEADER_INDENT = REPUTATION_COL_WIDTH + 1
    private const val HEADER_LEFT_WIDTH = GUILD_COL_START - HEADER_INDENT

    /**
     * Resolves the display label and semantic color role for a player's reputation/alignment.
     *
     * Color mapping:
     * - Good / Lawful / Saint: Bold White (`who_rep_good`)
     * - Outlaw: Red (`who_rep_outlaw`)
     * - Criminal: Yellow (`who_rep_criminal`)
     * - Fiend (Evil): Bold Red (`who_rep_fiend`)
     * - Seedy (Villain): Gray (`who_rep_seedy`)
     * - Neutral (not lawful): Blank
     */
    fun resolveReputationBadge(evilPoints: Int, isLawful: Boolean): Pair<String, String> =
        when (CharacterFormulas.getAlignmentTier(evilPoints)) {
            AlignmentTier.SAINT -> "Saint" to MudColorRole.WHO_REP_GOOD
            AlignmentTier.GOOD -> "Good" to MudColorRole.WHO_REP_GOOD
            AlignmentTier.NEUTRAL -> if (isLawful) {
                "Lawful" to MudColorRole.WHO_REP_GOOD
            } else {
                "" to MudColorRole.DEFAULT
            }
            AlignmentTier.OUTLAW -> "Outlaw" to MudColorRole.WHO_REP_OUTLAW
            AlignmentTier.VILLAIN -> "Seedy" to MudColorRole.WHO_REP_SEEDY
            AlignmentTier.CRIMINAL -> "Criminal" to MudColorRole.WHO_REP_CRIMINAL
            AlignmentTier.EVIL -> "Fiend" to MudColorRole.WHO_REP_FIEND
        }

    /**
     * Builds the styled lines (each line is a list of `(text, colorRole)` segments) for [entries],
     * sorted alphabetically by adventurer name.
     */
    fun formatWhoLines(entries: List<WhoEntry>): List<List<Pair<String, String>>> {
        val lines = mutableListOf<List<Pair<String, String>>>()

        val headerLeft = " ".repeat(HEADER_INDENT) + "Current Adventurers".padEnd(HEADER_LEFT_WIDTH) + "Guild"
        val underlineLeft = " ".repeat(HEADER_INDENT) + "===================".padEnd(HEADER_LEFT_WIDTH) + "======"
        lines += listOf(headerLeft to MudColorRole.ROOM_NAME)
        lines += listOf(underlineLeft to MudColorRole.ROOM_NAME)
        lines += listOf("" to MudColorRole.DEFAULT)

        val sorted = entries.sortedBy { it.name.lowercase() }
        for (entry in sorted) {
            val (repLabel, repRole) = resolveReputationBadge(entry.evilPoints, entry.isLawful)
            val repField = repLabel.padStart(REPUTATION_COL_WIDTH)
            val nameField = if (entry.name.length > NAME_COL_WIDTH) {
                entry.name.take(NAME_COL_WIDTH)
            } else {
                entry.name.padEnd(NAME_COL_WIDTH)
            }
            val statusMarker = if (entry.inCombat || entry.isLinkdead) " x  " else " -  "
            val guildText = entry.gangName?.takeIf { it.isNotBlank() }?.let { "of $it" } ?: ""
            val titleField = if (guildText.isNotEmpty()) {
                if (entry.title.length >= TITLE_COL_WIDTH) {
                    entry.title.take(TITLE_COL_WIDTH - 1) + " "
                } else {
                    entry.title.padEnd(TITLE_COL_WIDTH)
                }
            } else {
                entry.title
            }

            val segments = mutableListOf<Pair<String, String>>()
            if (repLabel.isNotEmpty()) {
                val leadingSpaces = REPUTATION_COL_WIDTH - repLabel.length
                if (leadingSpaces > 0) {
                    segments += " ".repeat(leadingSpaces) to MudColorRole.DEFAULT
                }
                segments += repLabel to repRole
            } else {
                segments += repField to MudColorRole.DEFAULT
            }
            segments += " $nameField$statusMarker$titleField" to MudColorRole.DEFAULT
            if (guildText.isNotEmpty()) {
                segments += guildText to MudColorRole.DEFAULT
            }
            lines += segments
        }

        return lines
    }

    /**
     * Converts a list of live [PlayerCharacter]s into [WhoEntry] snapshots for fallback formatting.
     */
    fun entriesFromCharacters(players: List<PlayerCharacter>): List<WhoEntry> =
        players.map { p ->
            WhoEntry(
                sessionId = p.sessionId,
                name = p.name,
                level = p.level,
                raceName = p.race.name,
                className = p.charClass.name,
                title = p.title(),
                gangName = null,
                roomId = p.roomId,
                mapNumber = 1,
                roomName = p.roomId,
                biome = "unknown",
                evilPoints = p.evilPoints,
                isLawful = p.isLawful,
                inCombat = p.inCombat,
                isLinkdead = p.isLinkdead,
            )
        }

    /**
     * Emits the formatted `who` table to [sessionId].
     */
    suspend fun emitWhoList(
        terminal: TerminalEmitter,
        sessionId: String,
        entries: List<WhoEntry>,
        category: String = "system",
    ) {
        for (lineSegments in formatWhoLines(entries)) {
            terminal.sendToSession(sessionId, lineSegments, category = category, newline = true)
        }
    }
}
