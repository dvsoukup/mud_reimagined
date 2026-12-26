package com.mudreimagined.features.reputation

import com.mudreimagined.features.character.AlignmentTier
import com.mudreimagined.features.character.PlayerCharacter
import kotlin.math.abs

/**
 * Result of mutating a player's reputation score.
 *
 * @property previousScore Numeric reputation score before the change.
 * @property newScore Numeric reputation score after clamping and applying the delta.
 * @property previousTier Reputation tier before the change.
 * @property newTier Reputation tier after the change.
 * @property appliedDelta Actual net change applied to the reputation score.
 * @property reason Human-readable reason for the mutation.
 */
data class ReputationChangeResult(
    val previousScore: Int,
    val newScore: Int,
    val previousTier: ReputationTier,
    val newTier: ReputationTier,
    val appliedDelta: Int,
    val reason: String,
) {
    /** Returns `true` when this mutation caused the player to cross into a different tier. */
    val tierChanged: Boolean get() = previousTier != newTier
}

/**
 * Domain service governing the 7-tier Reputation & Alignment system (F-034).
 *
 * Owns reputation score mapping, combat/quest/PvP reputation mutations, natural decay
 * toward Neutral, and world reactions (NPC/guard hostility, guard assistance, shop pricing,
 * and quest reputation gating).
 */
interface ReputationService {
    /**
     * Returns the player's current numeric reputation score (`-player.evilPoints`).
     */
    fun getReputationScore(player: PlayerCharacter): Int

    /**
     * Returns the player's current [ReputationTier].
     */
    fun getTier(player: PlayerCharacter): ReputationTier

    /**
     * Maps a numeric reputation score to its [ReputationTier].
     */
    fun tierForScore(reputationScore: Int): ReputationTier

    /**
     * Maps legacy `evilPoints` to its [ReputationTier].
     */
    fun tierForEvilPoints(evilPoints: Int): ReputationTier

    /**
     * Converts a [ReputationTier] to its matching [AlignmentTier].
     */
    fun toAlignmentTier(tier: ReputationTier): AlignmentTier

    /**
     * Applies a signed [delta] to the player's reputation score, updating `player.evilPoints`
     * within valid clamped bounds.
     *
     * @param player Target player character.
     * @param delta Positive values improve reputation; negative values worsen it.
     * @param reason Optional description of why the change occurred.
     * @return Detailed [ReputationChangeResult].
     */
    fun adjustReputation(player: PlayerCharacter, delta: Int, reason: String = ""): ReputationChangeResult

    /**
     * Applies reputation changes when a player kills a monster or NPC.
     *
     * Killing evil/chaotic monsters improves reputation, while killing lawful guards
     * or peaceful NPCs incurs a reputation penalty.
     *
     * @param player The player who scored the kill.
     * @param monsterAlignment MajorMUD monster alignment code (0=Passive, 1/2/5/6=Hostile/Evil, 3=Peaceful, 4=Guard/Lawful).
     * @param monsterLevel Optional monster level for context.
     * @return Detailed [ReputationChangeResult].
     */
    fun onMonsterKilled(player: PlayerCharacter, monsterAlignment: Int, monsterLevel: Int = 1): ReputationChangeResult

    /**
     * Applies a quest's reputation reward or penalty to the player.
     *
     * @param player Player completing the quest.
     * @param reputationDelta Signed reputation adjustment from the quest reward.
     * @param questTitle Title of the completed quest.
     * @return Detailed [ReputationChangeResult].
     */
    fun onQuestReputationReward(
        player: PlayerCharacter,
        reputationDelta: Int,
        questTitle: String,
    ): ReputationChangeResult

    /**
     * Applies reputation mutations for a PvP kill.
     *
     * Killing a lawful or non-wanted player incurs a severe reputation penalty, whereas
     * defeating a wanted player ([ReputationTier.OUTLAW] or worse) awards bounty reputation.
     *
     * @param killer The player who killed the victim.
     * @param victim The slain player.
     * @return Detailed [ReputationChangeResult].
     */
    fun onPlayerKilledByPlayer(killer: PlayerCharacter, victim: PlayerCharacter): ReputationChangeResult

    /**
     * Gradually decays the player's reputation toward [ReputationTier.NEUTRAL] (score `0`).
     *
     * @param player Target player character.
     * @param steps Number of decay ticks to apply (non-positive values perform no decay).
     * @return Detailed [ReputationChangeResult].
     */
    fun applyNaturalDecay(player: PlayerCharacter, steps: Int = 1): ReputationChangeResult

    /**
     * Determines whether an NPC or non-chaotic-evil monster becomes hostile specifically
     * due to the player's low reputation.
     *
     * - Town guards / lawful NPCs (`alignment == 4`) attack [ReputationTier.OUTLAW] and worse.
     * - Peaceful / non-chaotic-evil NPCs (`alignment == 3`) react with hostility to [ReputationTier.CRIMINAL] and [ReputationTier.EVIL].
     * - Chaotic evil / demonic monsters (`alignment == 5` or `6`) are inherently hostile regardless of reputation and return `false` here.
     *
     * @param playerTier The player's current reputation tier.
     * @param monsterAlignment MajorMUD monster alignment code.
     * @return `true` if the entity turns hostile because of the player's reputation.
     */
    fun isHostileDueToReputation(playerTier: ReputationTier, monsterAlignment: Int): Boolean

    /**
     * Returns `true` when good/neutral town guards will come to the aid of a player with [playerTier].
     *
     * @param playerTier The player's current reputation tier.
     * @return `true` for [ReputationTier.GOOD] and [ReputationTier.SAINT].
     */
    fun willGuardAssist(playerTier: ReputationTier): Boolean

    /**
     * Returns `true` when lawful town shops refuse to trade with a player of [playerTier].
     *
     * @param playerTier The player's current reputation tier.
     * @return `true` for [ReputationTier.CRIMINAL] and [ReputationTier.EVIL].
     */
    fun isLawfulShopRefused(playerTier: ReputationTier): Boolean

    /**
     * Computes the shop price multiplier for a player of [playerTier].
     *
     * Good and Saint players receive discounts, Neutral pays base price, Outlaw and Villain
     * pay surcharges, and Criminal/Evil face steep surcharges (and refusal in lawful town shops).
     *
     * @param playerTier The player's current reputation tier.
     * @return Multiplicative price factor applied to item prices.
     */
    fun shopPriceMultiplier(playerTier: ReputationTier): Double

    /**
     * Checks whether a player's [playerTier] satisfies a quest's [minRequiredTier].
     *
     * @param playerTier The player's current reputation tier.
     * @param minRequiredTier Minimum tier required to accept the quest.
     * @return `true` if the player meets or exceeds [minRequiredTier].
     */
    fun meetsQuestReputation(playerTier: ReputationTier, minRequiredTier: ReputationTier): Boolean
}

/**
 * Default stateless implementation of [ReputationService].
 */
class DefaultReputationService : ReputationService {

    companion object {
        const val MIN_REPUTATION_SCORE = -1000
        const val MAX_REPUTATION_SCORE = 1000
        const val NEUTRAL_TARGET_SCORE = 0

        const val MONSTER_ALIGNMENT_PASSIVE = 0
        const val MONSTER_ALIGNMENT_HOSTILE_LOW = 1
        const val MONSTER_ALIGNMENT_HOSTILE_EVIL = 2
        const val MONSTER_ALIGNMENT_PEACEFUL = 3
        const val MONSTER_ALIGNMENT_GUARD_LAWFUL = 4
        const val MONSTER_ALIGNMENT_CHAOTIC_EVIL = 5
        const val MONSTER_ALIGNMENT_DEMONIC_EVIL = 6

        const val EVIL_MONSTER_KILL_DELTA = 5
        const val CHAOTIC_EVIL_KILL_DELTA = 8
        const val PEACEFUL_NPC_KILL_PENALTY = -25
        const val GUARD_KILL_PENALTY = -50
        const val LAWFUL_PVP_KILL_PENALTY = -40
        const val WANTED_PVP_BOUNTY_DELTA = 10
        const val NATURAL_DECAY_STEP = 1

        const val SAINT_SHOP_MULTIPLIER = 0.85
        const val GOOD_SHOP_MULTIPLIER = 0.92
        const val NEUTRAL_SHOP_MULTIPLIER = 1.00
        const val OUTLAW_SHOP_MULTIPLIER = 1.20
        const val VILLAIN_SHOP_MULTIPLIER = 1.40
        const val CRIMINAL_SHOP_MULTIPLIER = 1.75
        const val EVIL_SHOP_MULTIPLIER = 2.00
    }

    override fun getReputationScore(player: PlayerCharacter): Int = -player.evilPoints

    override fun getTier(player: PlayerCharacter): ReputationTier =
        ReputationTier.fromEvilPoints(player.evilPoints)

    override fun tierForScore(reputationScore: Int): ReputationTier =
        ReputationTier.fromReputationScore(reputationScore)

    override fun tierForEvilPoints(evilPoints: Int): ReputationTier =
        ReputationTier.fromEvilPoints(evilPoints)

    override fun toAlignmentTier(tier: ReputationTier): AlignmentTier = when (tier) {
        ReputationTier.EVIL -> AlignmentTier.EVIL
        ReputationTier.CRIMINAL -> AlignmentTier.CRIMINAL
        ReputationTier.VILLAIN -> AlignmentTier.VILLAIN
        ReputationTier.OUTLAW -> AlignmentTier.OUTLAW
        ReputationTier.NEUTRAL -> AlignmentTier.NEUTRAL
        ReputationTier.GOOD -> AlignmentTier.GOOD
        ReputationTier.SAINT -> AlignmentTier.SAINT
    }

    override fun adjustReputation(
        player: PlayerCharacter,
        delta: Int,
        reason: String,
    ): ReputationChangeResult {
        val prevScore = getReputationScore(player)
        val prevTier = tierForScore(prevScore)
        val newScore = (prevScore + delta).coerceIn(MIN_REPUTATION_SCORE, MAX_REPUTATION_SCORE)
        player.evilPoints = -newScore
        val newTier = tierForScore(newScore)

        return ReputationChangeResult(
            previousScore = prevScore,
            newScore = newScore,
            previousTier = prevTier,
            newTier = newTier,
            appliedDelta = newScore - prevScore,
            reason = reason,
        )
    }

    override fun onMonsterKilled(
        player: PlayerCharacter,
        monsterAlignment: Int,
        monsterLevel: Int,
    ): ReputationChangeResult {
        val (delta, reason) = when (monsterAlignment) {
            MONSTER_ALIGNMENT_CHAOTIC_EVIL,
            MONSTER_ALIGNMENT_DEMONIC_EVIL,
            -> CHAOTIC_EVIL_KILL_DELTA to "Slaying chaotic evil creature"

            MONSTER_ALIGNMENT_HOSTILE_LOW,
            MONSTER_ALIGNMENT_HOSTILE_EVIL,
            -> EVIL_MONSTER_KILL_DELTA to "Slaying hostile monster"

            MONSTER_ALIGNMENT_GUARD_LAWFUL -> GUARD_KILL_PENALTY to "Murdering a town guard"
            MONSTER_ALIGNMENT_PEACEFUL -> PEACEFUL_NPC_KILL_PENALTY to "Slaying a peaceful NPC"
            else -> 0 to "Slaying passive creature"
        }
        return adjustReputation(player, delta, reason)
    }

    override fun onQuestReputationReward(
        player: PlayerCharacter,
        reputationDelta: Int,
        questTitle: String,
    ): ReputationChangeResult =
        adjustReputation(player, reputationDelta, "Completed quest: $questTitle")

    override fun onPlayerKilledByPlayer(
        killer: PlayerCharacter,
        victim: PlayerCharacter,
    ): ReputationChangeResult {
        val victimTier = getTier(victim)
        val victimIsProtected = victim.isLawful || !victimTier.isWanted()
        return if (victimIsProtected) {
            adjustReputation(killer, LAWFUL_PVP_KILL_PENALTY, "Slaying lawful adventurer ${victim.name}")
        } else {
            adjustReputation(killer, WANTED_PVP_BOUNTY_DELTA, "Defeating wanted outlaw ${victim.name}")
        }
    }

    override fun applyNaturalDecay(player: PlayerCharacter, steps: Int): ReputationChangeResult {
        val currentScore = getReputationScore(player)
        if (steps <= 0 || currentScore == NEUTRAL_TARGET_SCORE) {
            val tier = tierForScore(currentScore)
            return ReputationChangeResult(
                previousScore = currentScore,
                newScore = currentScore,
                previousTier = tier,
                newTier = tier,
                appliedDelta = 0,
                reason = "Natural reputation decay",
            )
        }

        val magnitude = minOf(abs(currentScore), steps * NATURAL_DECAY_STEP)
        val delta = if (currentScore > NEUTRAL_TARGET_SCORE) -magnitude else magnitude
        return adjustReputation(player, delta, "Natural reputation decay toward Neutral")
    }

    override fun isHostileDueToReputation(playerTier: ReputationTier, monsterAlignment: Int): Boolean =
        when (monsterAlignment) {
            MONSTER_ALIGNMENT_GUARD_LAWFUL -> playerTier.isWanted()
            MONSTER_ALIGNMENT_PEACEFUL -> playerTier.isLawfulShopRefused()
            MONSTER_ALIGNMENT_PASSIVE -> playerTier == ReputationTier.EVIL
            MONSTER_ALIGNMENT_CHAOTIC_EVIL,
            MONSTER_ALIGNMENT_DEMONIC_EVIL,
            -> false
            else -> false
        }

    override fun willGuardAssist(playerTier: ReputationTier): Boolean =
        playerTier.isAtLeast(ReputationTier.GOOD)

    override fun isLawfulShopRefused(playerTier: ReputationTier): Boolean =
        playerTier.isLawfulShopRefused()

    override fun shopPriceMultiplier(playerTier: ReputationTier): Double = when (playerTier) {
        ReputationTier.SAINT -> SAINT_SHOP_MULTIPLIER
        ReputationTier.GOOD -> GOOD_SHOP_MULTIPLIER
        ReputationTier.NEUTRAL -> NEUTRAL_SHOP_MULTIPLIER
        ReputationTier.OUTLAW -> OUTLAW_SHOP_MULTIPLIER
        ReputationTier.VILLAIN -> VILLAIN_SHOP_MULTIPLIER
        ReputationTier.CRIMINAL -> CRIMINAL_SHOP_MULTIPLIER
        ReputationTier.EVIL -> EVIL_SHOP_MULTIPLIER
    }

    override fun meetsQuestReputation(
        playerTier: ReputationTier,
        minRequiredTier: ReputationTier,
    ): Boolean = playerTier.isAtLeast(minRequiredTier)
}
