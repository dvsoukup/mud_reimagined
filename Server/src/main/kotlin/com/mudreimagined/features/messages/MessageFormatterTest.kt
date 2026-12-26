package com.mudreimagined.features.messages

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `formatTemplate substitutes placeholders safely even with extra placeholders`() {
        assertEquals(
            "The goblin claws you for 14 damage!",
            MessageFormatter.formatTemplate("The %s claws you for %d damage!", "goblin", 14),
        )
        assertEquals(
            "The orc lunges at you!",
            MessageFormatter.formatTemplate("The %s %slunges at you!", "orc", ""),
        )
    }

    @Test
    fun `combat, monster, spell, and item formatters use normalized message catalog entries`() {
        val catalog = InMemoryMessageCatalogRepository(
            combatMessages = listOf(
                CombatMessageEntry(1, 100, CombatMessageKind.WEAPON_HIT, "skewer|impale", "skewers|impales", "skewers|impales"),
                CombatMessageEntry(2, 101, CombatMessageKind.WEAPON_MISS, "swipe at", "swipes at", "swipes at"),
                CombatMessageEntry(3, 102, CombatMessageKind.MONSTER_HIT, "", "The %s whomps you for %d damage!", ""),
                CombatMessageEntry(4, 103, CombatMessageKind.MONSTER_MISS, "", "The %s swings at you, but misses!", ""),
                CombatMessageEntry(5, 104, CombatMessageKind.MONSTER_DODGE, "The %s claws at you, but you dodge!", "", ""),
            ),
            monsterMessages = listOf(
                MonsterMessageEntry(10, 200, MonsterMessageKind.DEATH, "", "", "", "The twisted guard shrieks and falls dead!"),
                MonsterMessageEntry(11, 201, MonsterMessageKind.MOVEMENT, "A %s flies in from %s.", "The %s flies out to %s.", "", ""),
            ),
            spellMessages = listOf(
                SpellMessageEntry(20, 300, SpellMessageKind.CAST_EFFECT, "Fire burns %s for %d damage!", "", ""),
            ),
            itemMessages = listOf(
                ItemMessageEntry(30, 400, ItemMessageKind.DESTRUCT, "Your lamp runs out of oil, and goes out.", "", ""),
            ),
            monsterBindings = listOf(
                MonsterMessageBinding(monsterId = 7, moveMsgId = 11, deathMsgId = 10, attackHitMsgId = 3, attackMissMsgId = 4, attackDodgeMsgId = 5),
            ),
            itemBindings = listOf(
                ItemMessageBinding(itemId = 4, hitMsgId = 1, missMsgId = 2, readMsgId = null, destructMsgId = 30),
            ),
            spellBindings = listOf(
                SpellMessageBinding(spellId = 1, castMsgAId = null, castMsgBId = 20),
            ),
        )

        val verb = MessageFormatter.resolveWeaponHitVerb(catalog, 4, "stab", Random(1))
        assertTrue(verb in setOf("skewer", "impale"))
        assertEquals("swipe at", MessageFormatter.resolveWeaponMissPhrase(catalog, 4, "stab", Random(1)))

        assertEquals(
            "The twisted guard whomps you for 18 damage!",
            MessageFormatter.formatMonsterHit(catalog, 7, "twisted guard", 18, isCrit = false),
        )
        assertEquals(
            "CRITICAL! The twisted guard whomps you for 36 damage!",
            MessageFormatter.formatMonsterHit(catalog, 7, "twisted guard", 36, isCrit = true),
        )
        assertEquals(
            "The twisted guard swings at you, but misses!",
            MessageFormatter.formatMonsterMiss(catalog, 7, "twisted guard"),
        )
        assertEquals(
            "The twisted guard claws at you, but you dodge!",
            MessageFormatter.formatMonsterDodge(catalog, 7, "twisted guard"),
        )
        assertEquals(
            "The twisted guard shrieks and falls dead!",
            MessageFormatter.formatMonsterDeath(catalog, 7, "twisted guard"),
        )
        assertEquals(
            "A killer bee flies in from the north.",
            MessageFormatter.formatMonsterMove(catalog, 7, "killer bee", "the north", entering = true),
        )
        assertEquals(
            "Fire burns orc for 22 damage!",
            MessageFormatter.formatOffensiveSpellCast(catalog, 1, "Fireball", "sears", "orc", 22),
        )
        assertEquals(
            "Your lamp runs out of oil, and goes out.",
            MessageFormatter.formatItemDestruct(catalog, 4, "brass lamp"),
        )
    }

    @Test
    fun `formatters fall back gracefully when message bindings are absent`() {
        val emptyCatalog = InMemoryMessageCatalogRepository()
        assertEquals("slash", MessageFormatter.resolveWeaponHitVerb(emptyCatalog, 999, "slash"))
        assertEquals("try to slash", MessageFormatter.resolveWeaponMissPhrase(emptyCatalog, 999, "slash"))
        assertEquals("goblin hits you for 5 damage!", MessageFormatter.formatMonsterHit(emptyCatalog, 999, "goblin", 5, false))
        assertEquals("goblin falls dead!", MessageFormatter.formatMonsterDeath(emptyCatalog, 999, "goblin"))
        assertEquals("Your torch crumbles to dust.", MessageFormatter.formatItemDestruct(emptyCatalog, 999, "torch"))
    }
}
