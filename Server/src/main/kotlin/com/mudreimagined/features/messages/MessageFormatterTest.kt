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
        assertEquals(
            "The orc rogue critically slashes you for 22 damage!",
            MessageFormatter.formatMonsterHit(catalog, 6, "orc rogue", 22, isCrit = true, rng = Random(1)),
        )
    }

    @Test
    fun `monster critical hits place critically before the attack verb instead of prefixing CRITICAL`() {
        val catalog = InMemoryMessageCatalogRepository(
            combatMessages = listOf(
                CombatMessageEntry(1, 67, CombatMessageKind.WEAPON_HIT, "slashes", "slashes", "slashes"),
                CombatMessageEntry(2, 100, CombatMessageKind.MONSTER_HIT, "", "The %s bites you for %d damage!", ""),
                CombatMessageEntry(3, 101, CombatMessageKind.MONSTER_HIT, "", "The %s %s you for %d damage!", ""),
                CombatMessageEntry(4, 102, CombatMessageKind.MONSTER_HIT, "", "The %s bites you!", ""),
            ),
            monsterBindings = listOf(
                MonsterMessageBinding(1, null, null, attackHitMsgId = 2, null, null),
                MonsterMessageBinding(2, null, null, attackHitMsgId = 3, null, null, weaponHitMsgId = 1),
                MonsterMessageBinding(3, null, null, attackHitMsgId = 4, null, null),
            ),
        )

        assertEquals(
            "The giant rat critically bites you for 33 damage!",
            MessageFormatter.formatMonsterHit(catalog, 1, "giant rat", 33, isCrit = true, rng = Random(1)),
        )
        assertEquals(
            "The orc rogue critically slashes you for 25 damage!",
            MessageFormatter.formatMonsterHit(catalog, 2, "orc rogue", 25, isCrit = true, rng = Random(1)),
        )
        assertEquals(
            "The giant rat critically bites you! (33 damage!)",
            MessageFormatter.formatMonsterHit(catalog, 3, "giant rat", 33, isCrit = true, rng = Random(1)),
        )
        assertEquals(
            "giant rat critically hits you for 33 damage!",
            MessageFormatter.formatMonsterHit(catalog, 999, "giant rat", 33, isCrit = true, rng = Random(1)),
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

    @Test
    fun `monster movement formats full direction phrases and inverts arrival direction`() {
        val catalog = InMemoryMessageCatalogRepository(
            monsterMessages = listOf(
                MonsterMessageEntry(
                    id = 20,
                    sourceLegacyId = 300,
                    kind = MonsterMessageKind.MOVEMENT,
                    enterRoomText = "The %s walks into the room from %s.",
                    leaveRoomText = "The %s walks out of the room to %s.",
                    chaseText = "",
                    deathText = "",
                ),
                MonsterMessageEntry(
                    id = 21,
                    sourceLegacyId = 301,
                    kind = MonsterMessageKind.MOVEMENT,
                    enterRoomText = "The %s glides in from the %s.",
                    leaveRoomText = "The %s glides out to the %s.",
                    chaseText = "",
                    deathText = "",
                ),
            ),
            monsterBindings = listOf(
                MonsterMessageBinding(10, moveMsgId = 20, deathMsgId = null, attackHitMsgId = null, attackMissMsgId = null, attackDodgeMsgId = null),
                MonsterMessageBinding(11, moveMsgId = 21, deathMsgId = null, attackHitMsgId = null, attackMissMsgId = null, attackDodgeMsgId = null),
            ),
        )

        assertEquals(
            "The guardsman walks out of the room to the East.",
            MessageFormatter.formatMonsterMove(catalog, 10, "guardsman", "E", entering = false),
        )
        assertEquals(
            "The guardsman walks into the room from the West.",
            MessageFormatter.formatMonsterMove(catalog, 10, "guardsman", "E", entering = true),
        )
        assertEquals(
            "The guardsman walks out of the room to above.",
            MessageFormatter.formatMonsterMove(catalog, 10, "guardsman", "U", entering = false),
        )
        assertEquals(
            "The guardsman walks into the room from below.",
            MessageFormatter.formatMonsterMove(catalog, 10, "guardsman", "U", entering = true),
        )
        // Templates that already include "the %s" must not double the article ("the the East")
        assertEquals(
            "The wraith glides out to the East.",
            MessageFormatter.formatMonsterMove(catalog, 11, "wraith", "E", entering = false),
        )
    }
}
