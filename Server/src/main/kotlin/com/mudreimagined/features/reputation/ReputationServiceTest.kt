package com.mudreimagined.features.reputation

import com.mudreimagined.features.character.AlignmentTier
import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PrimaryStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [ReputationTier] and [DefaultReputationService] covering all 7 tiers,
 * score transitions, combat/PvP/quest/decay mutations, guard & monster hostility,
 * shop price multipliers, and quest reputation gating.
 */
class ReputationServiceTest {

    private val service: ReputationService = DefaultReputationService()
    private val catalog = InMemoryCharacterCatalogRepository()

    private fun createPlayer(
        sessionId: String = "rep-sess-1",
        name: String = "Aldric",
        evilPoints: Int = 0,
        isLawful: Boolean = false,
    ): PlayerCharacter {
        val race = catalog.getRace(1)!!
        val charClass = catalog.getClass(1)!!
        return PlayerCharacter(
            sessionId = sessionId,
            name = name,
            race = race,
            charClass = charClass,
            baseStats = PrimaryStats(50, 50, 50, 50, 50, 50),
            currentHp = 50,
            maxHp = 50,
            currentMana = 20,
            maxMana = 20,
            evilPoints = evilPoints,
            isLawful = isLawful,
        )
    }

    @Test
    fun `maps all seven reputation tiers accurately across score and evilPoints boundaries`() {
        assertEquals(7, ReputationTier.entries.size)
        assertEquals(ReputationTier.EVIL, service.tierForScore(-210))
        assertEquals(ReputationTier.CRIMINAL, service.tierForScore(-209))
        assertEquals(ReputationTier.CRIMINAL, service.tierForScore(-150))
        assertEquals(ReputationTier.VILLAIN, service.tierForScore(-149))
        assertEquals(ReputationTier.VILLAIN, service.tierForScore(-80))
        assertEquals(ReputationTier.OUTLAW, service.tierForScore(-79))
        assertEquals(ReputationTier.OUTLAW, service.tierForScore(-40))
        assertEquals(ReputationTier.NEUTRAL, service.tierForScore(-39))
        assertEquals(ReputationTier.NEUTRAL, service.tierForScore(0))
        assertEquals(ReputationTier.NEUTRAL, service.tierForScore(50))
        assertEquals(ReputationTier.GOOD, service.tierForScore(51))
        assertEquals(ReputationTier.GOOD, service.tierForScore(200))
        assertEquals(ReputationTier.SAINT, service.tierForScore(201))

        // Verify parity between ReputationTier, evilPoints, and CharacterFormulas.getAlignmentTier
        val sampleEvilPoints = listOf(250, 180, 100, 50, 0, -60, -250)
        for (ep in sampleEvilPoints) {
            val repTier = service.tierForEvilPoints(ep)
            val alignTier = CharacterFormulas.getAlignmentTier(ep)
            assertEquals(service.toAlignmentTier(repTier), alignTier)
        }
        assertEquals(AlignmentTier.entries.size, ReputationTier.entries.size)
    }

    @Test
    fun `adjustReputation transitions tiers and clamps to valid bounds`() {
        val player = createPlayer(evilPoints = 0)
        assertEquals(ReputationTier.NEUTRAL, service.getTier(player))

        val toGood = service.adjustReputation(player, 60, "Heroic deed")
        assertEquals(ReputationTier.NEUTRAL, toGood.previousTier)
        assertEquals(ReputationTier.GOOD, toGood.newTier)
        assertTrue(toGood.tierChanged)
        assertEquals(-60, player.evilPoints)

        val clampedHigh = service.adjustReputation(player, 5000, "Overflow good")
        assertEquals(DefaultReputationService.MAX_REPUTATION_SCORE, clampedHigh.newScore)
        assertEquals(ReputationTier.SAINT, clampedHigh.newTier)

        val clampedLow = service.adjustReputation(player, -5000, "Overflow evil")
        assertEquals(DefaultReputationService.MIN_REPUTATION_SCORE, clampedLow.newScore)
        assertEquals(ReputationTier.EVIL, clampedLow.newTier)
    }

    @Test
    fun `monster kills mutate reputation according to monster alignment`() {
        val player = createPlayer(evilPoints = 0)

        val evilKill = service.onMonsterKilled(player, DefaultReputationService.MONSTER_ALIGNMENT_HOSTILE_EVIL)
        assertEquals(DefaultReputationService.EVIL_MONSTER_KILL_DELTA, evilKill.appliedDelta)

        val chaoticKill = service.onMonsterKilled(player, DefaultReputationService.MONSTER_ALIGNMENT_CHAOTIC_EVIL)
        assertEquals(DefaultReputationService.CHAOTIC_EVIL_KILL_DELTA, chaoticKill.appliedDelta)

        val passiveKill = service.onMonsterKilled(player, DefaultReputationService.MONSTER_ALIGNMENT_PASSIVE)
        assertEquals(0, passiveKill.appliedDelta)

        val peacefulKill = service.onMonsterKilled(player, DefaultReputationService.MONSTER_ALIGNMENT_PEACEFUL)
        assertEquals(DefaultReputationService.PEACEFUL_NPC_KILL_PENALTY, peacefulKill.appliedDelta)

        val guardKill = service.onMonsterKilled(player, DefaultReputationService.MONSTER_ALIGNMENT_GUARD_LAWFUL)
        assertEquals(DefaultReputationService.GUARD_KILL_PENALTY, guardKill.appliedDelta)
        assertEquals(ReputationTier.OUTLAW, guardKill.newTier)
    }

    @Test
    fun `pvp kills penalize murdering lawful players and reward defeating wanted outlaws`() {
        val killer = createPlayer(sessionId = "k1", name = "Kael", evilPoints = 0)
        val lawfulVictim = createPlayer(sessionId = "v1", name = "Seraph", evilPoints = -60, isLawful = true)
        val outlawVictim = createPlayer(sessionId = "v2", name = "Vex", evilPoints = 90, isLawful = false)

        val murderResult = service.onPlayerKilledByPlayer(killer, lawfulVictim)
        assertEquals(DefaultReputationService.LAWFUL_PVP_KILL_PENALTY, murderResult.appliedDelta)
        assertEquals(ReputationTier.OUTLAW, murderResult.newTier)

        val bountyResult = service.onPlayerKilledByPlayer(killer, outlawVictim)
        assertEquals(DefaultReputationService.WANTED_PVP_BOUNTY_DELTA, bountyResult.appliedDelta)
        assertEquals(ReputationTier.NEUTRAL, bountyResult.newTier)
    }

    @Test
    fun `natural decay moves both positive and negative scores toward neutral without overshooting`() {
        val goodPlayer = createPlayer(evilPoints = -5)
        val decay1 = service.applyNaturalDecay(goodPlayer, steps = 3)
        assertEquals(2, decay1.newScore)
        val decay2 = service.applyNaturalDecay(goodPlayer, steps = 10)
        assertEquals(0, decay2.newScore)

        val evilPlayer = createPlayer(evilPoints = 6)
        val decay3 = service.applyNaturalDecay(evilPlayer, steps = 4)
        assertEquals(-2, decay3.newScore)
        val decay4 = service.applyNaturalDecay(evilPlayer, steps = 10)
        assertEquals(0, decay4.newScore)
    }

    @Test
    fun `evaluates guard hostility, guard assistance, shop multipliers, and quest gating`() {
        // Town guards (alignment 4) attack Outlaw and worse, assist Good/Saint
        for (tier in listOf(ReputationTier.OUTLAW, ReputationTier.VILLAIN, ReputationTier.CRIMINAL, ReputationTier.EVIL)) {
            assertTrue(
                service.isHostileDueToReputation(tier, DefaultReputationService.MONSTER_ALIGNMENT_GUARD_LAWFUL),
                "Guards should be hostile to $tier",
            )
            assertFalse(service.willGuardAssist(tier), "Guards should not assist $tier")
        }
        for (tier in listOf(ReputationTier.NEUTRAL, ReputationTier.GOOD, ReputationTier.SAINT)) {
            assertFalse(
                service.isHostileDueToReputation(tier, DefaultReputationService.MONSTER_ALIGNMENT_GUARD_LAWFUL),
                "Guards should not attack $tier",
            )
        }
        assertTrue(service.willGuardAssist(ReputationTier.GOOD))
        assertTrue(service.willGuardAssist(ReputationTier.SAINT))
        assertFalse(service.willGuardAssist(ReputationTier.NEUTRAL))

        // Chaotic evil monsters do not use reputation-based hostility
        for (tier in ReputationTier.entries) {
            assertFalse(service.isHostileDueToReputation(tier, DefaultReputationService.MONSTER_ALIGNMENT_CHAOTIC_EVIL))
        }

        // Shop multipliers strictly decrease as reputation improves, and Criminal/Evil are refused
        assertTrue(service.shopPriceMultiplier(ReputationTier.SAINT) < service.shopPriceMultiplier(ReputationTier.GOOD))
        assertTrue(service.shopPriceMultiplier(ReputationTier.GOOD) < service.shopPriceMultiplier(ReputationTier.NEUTRAL))
        assertEquals(1.0, service.shopPriceMultiplier(ReputationTier.NEUTRAL))
        assertTrue(service.shopPriceMultiplier(ReputationTier.OUTLAW) > 1.0)
        assertTrue(service.shopPriceMultiplier(ReputationTier.VILLAIN) > service.shopPriceMultiplier(ReputationTier.OUTLAW))
        assertTrue(service.isLawfulShopRefused(ReputationTier.CRIMINAL))
        assertTrue(service.isLawfulShopRefused(ReputationTier.EVIL))
        assertFalse(service.isLawfulShopRefused(ReputationTier.VILLAIN))
        assertFalse(service.isLawfulShopRefused(ReputationTier.OUTLAW))

        // Quest reputation gating
        assertTrue(service.meetsQuestReputation(ReputationTier.SAINT, ReputationTier.GOOD))
        assertTrue(service.meetsQuestReputation(ReputationTier.GOOD, ReputationTier.GOOD))
        assertFalse(service.meetsQuestReputation(ReputationTier.NEUTRAL, ReputationTier.GOOD))
        assertFalse(service.meetsQuestReputation(ReputationTier.CRIMINAL, ReputationTier.OUTLAW))
        assertTrue(service.meetsQuestReputation(ReputationTier.EVIL, ReputationTier.EVIL))
    }
}
