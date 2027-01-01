package com.mudreimagined.features.game

import com.mudreimagined.features.character.AlignmentTier
import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.combat.AttackKind
import com.mudreimagined.features.combat.AttackOutcomeType
import com.mudreimagined.features.combat.CombatFormulas
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class GameEngineTest {

    @Test
    fun `character creation computes authentic starting HP, Mana, and starter gear`() {
        val bus = InMemoryMessageBus()
        val charCat = InMemoryCharacterCatalogRepository()
        val itemCat = InMemoryItemCatalogRepository()
        val spellCat = InMemorySpellCatalogRepository()
        val service = DefaultCharacterService(charCat, itemCat, spellCat, bus)

        val paladin = service.getOrCreateCharacter("sess-1")
        assertEquals("Human", paladin.race.name)
        assertEquals("Paladin", paladin.charClass.name)
        assertTrue(paladin.maxHp >= 30, "Paladin should start with healthy MajorMUD HP, got ${paladin.maxHp}")
        assertTrue(paladin.maxMana > 0, "Paladin should start with Priest mana pool, got ${paladin.maxMana}")
        assertEquals("1/2140", paladin.roomId, "New characters should always start in Newhaven, Village Entrance (1/2140)")
        assertTrue(paladin.equipped.isEmpty(), "New characters should start completely naked with no equipped gear")
        assertTrue(paladin.inventory.isEmpty(), "New characters should start with an empty inventory")
        assertEquals(0L, paladin.totalCopper, "New characters should start with 0 copper")
        assertTrue(paladin.knownSpellIds.isNotEmpty(), "Paladin should know starter Priest spells")
    }

    @Test
    fun `xp curve and alignment tiers match MajorMUD progression`() {
        val charCat = InMemoryCharacterCatalogRepository()
        val human = charCat.getRace(1)!!
        val warrior = charCat.getClass(1)!!

        val lvl2 = CharacterFormulas.getTotalExpForLevel(2, human, warrior)
        val lvl3 = CharacterFormulas.getTotalExpForLevel(3, human, warrior)
        val lvl10 = CharacterFormulas.getTotalExpForLevel(10, human, warrior)

        assertEquals(1000L, lvl2)
        assertTrue(lvl3 > lvl2)
        assertTrue(lvl10 > lvl3 * 5)

        assertEquals(AlignmentTier.SAINT, CharacterFormulas.getAlignmentTier(-250))
        assertEquals(AlignmentTier.GOOD, CharacterFormulas.getAlignmentTier(-51))
        assertEquals(AlignmentTier.NEUTRAL, CharacterFormulas.getAlignmentTier(0))
        assertEquals(AlignmentTier.OUTLAW, CharacterFormulas.getAlignmentTier(50))
        assertEquals(AlignmentTier.VILLAIN, CharacterFormulas.getAlignmentTier(100))
        assertEquals(AlignmentTier.CRIMINAL, CharacterFormulas.getAlignmentTier(180))
        assertEquals(AlignmentTier.EVIL, CharacterFormulas.getAlignmentTier(250))
    }

    @Test
    fun `combat formulas resolve hits, crits, and DR mitigation cleanly`() {
        val rng = Random(42)
        var hits = 0
        var misses = 0
        repeat(100) {
            val res = CombatFormulas.resolveAttack(
                attackerAv = 60,
                defenderAc = 15,
                defenderDodge = 5,
                defenderDrTenths = 10,
                minDamage = 5,
                maxDamage = 12,
                critChance = 15,
                attackKind = AttackKind.NORMAL,
                rng = rng,
            )
            when (res.outcome) {
                AttackOutcomeType.HIT, AttackOutcomeType.CRITICAL -> {
                    assertTrue(res.damage >= 1)
                    hits++
                }
                else -> misses++
            }
        }
        assertTrue(hits > 50, "High AV vs low AC should land majority of attacks (hits=$hits, misses=$misses)")
    }

    @Test
    fun `currency helper converts copper across all six 100-to-1 denominations`() {
        val total = 10_203_040_506L
        val coins = CurrencyHelper.breakdown(total)
        assertEquals(1L, coins.iridium)
        assertEquals(2L, coins.runic)
        assertEquals(3L, coins.platinum)
        assertEquals(4L, coins.gold)
        assertEquals(5L, coins.silver)
        assertEquals(6L, coins.copper)
        assertEquals(total, coins.totalCopper)
    }

    @Test
    fun `encumbrance and crit diminishing returns work as expected`() {
        val maxEnc = CharacterFormulas.calculateMaxEncumbrance(60)
        assertEquals(2880, maxEnc)
        assertEquals("None", CharacterFormulas.encumbranceTier(10))
        assertEquals("Light", CharacterFormulas.encumbranceTier(25))
        assertEquals("Medium", CharacterFormulas.encumbranceTier(50))
        assertEquals("Heavy", CharacterFormulas.encumbranceTier(75))

        val highStats = PrimaryStats(100, 120, 100, 120, 100, 120)
        val crit = CharacterFormulas.calculateCritChance(50, highStats, rawEu = 150, meetsStrReq = true, encumPercent = 10)
        assertEquals(37, crit, "Level 50 with max stats + Quick & Deadly should yield 37% crit")

        val epicCrit = CharacterFormulas.calculateCritChance(150, highStats, rawEu = 150, meetsStrReq = true, encumPercent = 10)
        assertTrue(epicCrit in 41..55, "Crit above 40% should apply MajorMUD diminishing returns, got $epicCrit")
    }
}
