package com.mudreimagined.features.commands

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [HelpTopicCatalog], guaranteeing that every registered command and alias
 * has a properly formatted `? <topic>` card with the expected semantic color roles.
 */
class HelpTopicCatalogTest {

    private val registry = CommandRegistry.createDefault()

    @Test
    fun `every registered command in CommandRegistry has a topic card`() {
        val allCommands = registry.allCommands()
        assertTrue(allCommands.isNotEmpty())

        val missing = allCommands
            .map { it.canonicalName }
            .filter { HelpTopicCatalog.getCard(it) == null }

        assertEquals(emptyList(), missing, "Every registered command must have a HelpTopicCard")
    }

    @Test
    fun `every registered alias resolves to its canonical command topic card`() {
        for (cmd in registry.allCommands()) {
            for (alias in cmd.aliases) {
                val res = HelpTopicCatalog.resolve(alias, registry)
                val found = assertIs<HelpTopicResolution.Found>(
                    res,
                    "Alias '$alias' for '${cmd.canonicalName}' should resolve to a topic card",
                )
                assertEquals(
                    cmd.canonicalName,
                    found.card.key,
                    "Alias '$alias' should resolve to '${cmd.canonicalName}'",
                )
            }
        }
    }

    @Test
    fun `directional movement, chat prefixes, and categories resolve cleanly`() {
        for (dir in listOf("n", "s", "e", "w", "ne", "nw", "se", "sw", "u", "d", "north", "down")) {
            val res = assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve(dir, registry))
            assertEquals("move", res.card.key)
        }

        assertEquals("say", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve(".", registry)).card.key)
        assertEquals("yell", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("\"", registry)).card.key)
        assertEquals("telepath", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("/", registry)).card.key)
        assertEquals("telepath", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve(">", registry)).card.key)
        assertEquals("broadcast", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("'", registry)).card.key)
        assertEquals("queue", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("clearqueue", registry)).card.key)
        assertEquals("queue", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("cq", registry)).card.key)

        for (cat in listOf("world", "combat", "magic", "items", "character", "social", "utilities")) {
            val res = assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve(cat, registry))
            assertEquals(cat, res.card.key)
        }

        // Bare `?` resolves to the Help index card
        assertEquals("help", assertIs<HelpTopicResolution.Found>(HelpTopicCatalog.resolve("", registry)).card.key)
    }

    @Test
    fun `renderCard uses yellow topic header, light purple Topic badge, green labels, bold white commands, and white descriptions`() {
        val lookCard = assertNotNull(HelpTopicCatalog.getCard("look"))
        val lines = HelpTopicCatalog.renderCard(lookCard)

        // Header line: yellow title on left, light purple "Topic" flush right at CARD_WIDTH
        val header = lines[0]
        assertEquals("Look" to MudColorRole.HELP_TOPIC, header.first())
        assertEquals("Topic" to MudColorRole.HELP_BADGE, header.last())
        assertEquals(HelpTopicCatalog.CARD_WIDTH, header.sumOf { it.first.length })

        // Divider line in dark green
        val divider = lines[1]
        assertEquals(1, divider.size)
        assertEquals(MudColorRole.HELP_DIVIDER, divider[0].second)
        assertEquals(HelpTopicCatalog.CARD_WIDTH, divider[0].first.length)

        // Aliases line: green label + white value
        val aliasesLine = lines.first { segs -> segs.any { it.first == "Aliases: " } }
        assertEquals(MudColorRole.HELP_LABEL, aliasesLine[0].second)
        assertEquals(MudColorRole.HELP_TEXT, aliasesLine[1].second)
        assertTrue(aliasesLine[1].first.contains("l"))

        // Commands header in green
        assertTrue(lines.any { it == listOf("Commands:" to MudColorRole.HELP_LABEL) })

        // Command rows: bold white syntax + white description
        val lookDirRow = lines.first { segs -> segs.any { it.first.contains("look <direction>") } }
        assertEquals(MudColorRole.HELP_COMMAND, lookDirRow[0].second)
        assertEquals(MudColorRole.HELP_TEXT, lookDirRow[1].second)

        // Targetable section in green with white bullet
        assertTrue(lines.any { it == listOf("Targetable:" to MudColorRole.HELP_LABEL) })
        assertTrue(lines.any { segs -> segs.any { it.first.contains("Players, monsters") && it.second == MudColorRole.HELP_TEXT } })
    }

    @Test
    fun `ambiguous prefix and unknown topics return appropriate resolutions`() {
        assertIs<HelpTopicResolution.Ambiguous>(HelpTopicCatalog.resolve("al", registry))
        assertIs<HelpTopicResolution.NotFound>(HelpTopicCatalog.resolve("nonexistent_cmd_xyz", registry))
    }
}
