package com.mudreimagined.features.messages

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MessageFormatterTest {

    @Test
    fun `pickPipeVariant selects from pipe-delimited verbs and handles blank input`() {
        val rng = Random(42)
        val picked = MessageFormatter.pickPipeVariant("slice|carve|dissect|cleave", rng)
        assertTrue(picked in setOf("slice", "carve", "dissect", "cleave"))
        assertEquals("", MessageFormatter.pickPipeVariant("   |  ", rng))
    }

    @Test
    fun `normalizeTemplate strips ANSI escapes and glued MajorMUD adverb prefix`() {
        assertEquals(
            "The orc flails at you!",
            MessageFormatter.formatTemplate("The %s %sflails at you!", "orc"),
        )
        assertEquals(
            "orc takes 25 damage from the explosion of power!",
            MessageFormatter.formatTemplate("\\x1B[1;31m%s takes %d damage from the explosion of power!\\x1B[0m", "orc", 25),
        )
    }

    @Test
    fun `weapon-wielding monster miss, dodge, glanced, and hit interpolate verb and weapon name`() {
        val catalog = InMemoryMessageCatalogRepository(
            combatMessages = listOf(
                CombatMessageEntry(1, 67, CombatMessageKind.WEAPON_HIT, "impale|skewer|slash", "slashes", "slashes"),
                CombatMessageEntry(2, 68, CombatMessageKind.WEAPON_MISS, "lunge at", "lunges at", "lunges at"),
                CombatMessageEntry(3, 100, CombatMessageKind.MONSTER_HIT, "", "The %s slashes you for %d damage!", ""),
                CombatMessageEntry(4, 101, CombatMessageKind.MONSTER_MISS, "", "The %s %s you with their %s!", ""),
                CombatMessageEntry(
                    5,
                    102,
                    CombatMessageKind.MONSTER_DODGE,
                    firstPersonText = "The %s %s you with their %s, but you dodge!",
                    targetText = "The %s %s you, but your armour deflects the blow!",
                    roomObserverText = "",
                ),
            ),
            monsterBindings = listOf(
                MonsterMessageBinding(
                    monsterId = 6,
                    moveMsgId = null,
                    deathMsgId = null,
                    attackHitMsgId = 3,
                    attackMissMsgId = 4,
                    attackDodgeMsgId = 5,
                    weaponName = "shortsword",
                    weaponHitMsgId = 1,
                    weaponMissMsgId = 2,
                ),
            ),
        )

        assertEquals(
            "The orc rogue lunges at you with their shortsword!",
            MessageFormatter.formatMonsterMiss(catalog, 6, "orc rogue", Random(1)),
        )
        assertEquals(
            "The orc rogue lunges at you with their shortsword, but you dodge!",
            MessageFormatter.formatMonsterDodge(catalog, 6, "orc rogue", Random(1)),
        )
        assertEquals(
            "The orc rogue slashes you, but your armour deflects the blow!",
            MessageFormatter.formatMonsterGlanced(catalog, 6, "orc rogue", Random(1)),
        )
        assertEquals(
            "The orc rogue slashes you for 11 damage!",
            MessageFormatter.formatMonsterHit(catalog, 6, "orc rogue", 11, isCrit = false, rng = Random(1)),
        )
    }

    @Test
    fun `spell formatting handles 3-placeholder templates and resolves by spell name to avoid ID collisions`() {
        val catalog = InMemoryMessageCatalogRepository(
            spellMessages = listOf(
                SpellMessageEntry(20, 300, SpellMessageKind.CAST_EFFECT, "You fire a %s at %s for %d damage!", "", ""),
                SpellMessageEntry(21, 301, SpellMessageKind.CAST_EFFECT, "You cast %s!", "", ""),
                SpellMessageEntry(22, 302, SpellMessageKind.CAST_EFFECT, "You cast %s on %s, healing %d damage!", "", ""),
            ),
            spellBindings = listOf(
                SpellMessageBinding(spellId = 1, spellName = "magic missile", castMsgAId = null, castMsgBId = 20),
                SpellMessageBinding(spellId = 2, spellName = "illuminate", castMsgAId = null, castMsgBId = 21),
                SpellMessageBinding(spellId = 8, spellName = "lightning bolt", castMsgAId = null, castMsgBId = 20),
                SpellMessageBinding(spellId = 13, spellName = "minor healing", castMsgAId = null, castMsgBId = 22),
            ),
        )

        assertEquals(
            "You fire a magic missile at orc rogue for 14 damage!",
            MessageFormatter.formatOffensiveSpellCast(catalog, 1, "Magic Missile", "bolts strike", "orc rogue", 14),
        )
        // Even if in-memory catalog passes id=2 for Lightning Bolt, name lookup matches DB lightning bolt (id=8), not illuminate!
        assertEquals(
            "You fire a lightning bolt at orc rogue for 22 damage!",
            MessageFormatter.formatOffensiveSpellCast(catalog, 2, "Lightning Bolt", "arcs into", "orc rogue", 22),
        )
        assertEquals(
            "You cast minor healing on yourself, healing 18 damage!",
            MessageFormatter.formatBeneficialSpellCast(catalog, 13, "Minor Healing", "fallback", "yourself", 18),
        )
    }

    @Test
    fun `death message guards against legacy hit messages containing %d and falls back cleanly`() {
        val catalog = InMemoryMessageCatalogRepository(
            monsterMessages = listOf(
                MonsterMessageEntry(10, 200, MonsterMessageKind.DEATH, "", "", "", "%s savagely rips you for %d damage!"),
                MonsterMessageEntry(11, 201, MonsterMessageKind.DEATH, "", "", "", "The twisted guard shrieks and falls dead!"),
            ),
            monsterBindings = listOf(
                MonsterMessageBinding(1, null, 10, null, null, null),
                MonsterMessageBinding(2, null, 11, null, null, null),
            ),
        )

        assertEquals("goblin falls dead!", MessageFormatter.formatMonsterDeath(catalog, 1, "goblin"))
        assertEquals("The twisted guard shrieks and falls dead!", MessageFormatter.formatMonsterDeath(catalog, 2, "twisted guard"))
        assertFalse(MessageFormatter.formatMonsterDeath(catalog, 1, "goblin").contains("%d"))
    }
}
