package com.mudreimagined.features.progression

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.economy.ShopDefinition
import com.mudreimagined.features.economy.ShopRepository
import com.mudreimagined.features.items.CurrencyHelper
import com.mudreimagined.features.magic.SpellCatalogRepository
import com.mudreimagined.features.world.navigation.WorldRepository
import kotlin.random.Random

/**
 * Definition of a training hall or class trainer NPC (F-016).
 *
 * @property id Unique trainer identifier.
 * @property name Display name of the trainer or training hall.
 * @property roomId Room coordinate where the trainer resides (e.g. `"1/289"`).
 * @property allowedClassIds Class IDs this trainer accepts (empty = trains all classes).
 * @property levelTrainingBaseCostCopper Base copper fee multiplied by target level when leveling up.
 * @property statUpgradeCostPerPointCopper Copper fee per stat point allocated at this trainer.
 */
data class TrainerDefinition(
    val id: Int,
    val name: String,
    val roomId: String,
    val allowedClassIds: Set<Int> = emptySet(),
    val minLevel: Int = 0,
    val maxLevel: Int = 0,
    val levelTrainingBaseCostCopper: Long = DEFAULT_LEVEL_TRAINING_BASE_COPPER,
    val statUpgradeCostPerPointCopper: Long = DEFAULT_STAT_UPGRADE_COPPER,
) {
    /** Returns `true` if this trainer accepts characters of [classId]. */
    fun acceptsClass(classId: Int): Boolean = allowedClassIds.isEmpty() || classId in allowedClassIds

    companion object {
        const val DEFAULT_LEVEL_TRAINING_BASE_COPPER = 100L // 1 Silver per target level
        const val DEFAULT_STAT_UPGRADE_COPPER = 50L
    }
}

/**
 * Structured outcome of leveling up a character through [TrainerService] (F-016).
 *
 * @property previousLevel Character level prior to training.
 * @property newLevel Character level after training.
 * @property hpGained Hit points added to `maxHp`.
 * @property newMaxHp Resulting `maxHp`.
 * @property manaGained Mana added to `maxMana`.
 * @property newMaxMana Resulting `maxMana`.
 * @property cpGained Character points granted on level-up.
 * @property trainingCostCopper Currency deducted for training (0 if free).
 * @property previousTitle Character title before level-up.
 * @property newTitle Character title after level-up.
 * @property titleChanged `true` when crossing a 5-level title milestone changed the player's title.
 * @property newlyLearnedSpells Display names of any school spells unlocked at [newLevel].
 */
data class LevelUpResult(
    val previousLevel: Int,
    val newLevel: Int,
    val hpGained: Int,
    val newMaxHp: Int,
    val manaGained: Int,
    val newMaxMana: Int,
    val cpGained: Int,
    val trainingCostCopper: Long,
    val previousTitle: String,
    val newTitle: String,
    val titleChanged: Boolean,
    val newlyLearnedSpells: List<String>,
)

/**
 * Structured outcome of upgrading a primary stat with Character Points (F-016).
 */
data class StatUpgradeResult(
    val statKey: String,
    val previousValue: Int,
    val newValue: Int,
    val pointsAdded: Int,
    val cpSpent: Int,
    val remainingCp: Int,
    val costCopper: Long,
)

/**
 * Repository contract providing trainer NPCs/rooms in the realm.
 */
interface TrainerRepository {
    fun findTrainersInRoom(roomId: String): List<TrainerDefinition>
    fun getById(trainerId: Int): TrainerDefinition?
    fun allTrainers(): List<TrainerDefinition>
}

/**
 * In-memory [TrainerRepository] seeded with Newhaven's Halls of Training and guild trainers.
 */
class InMemoryTrainerRepository(
    seedTrainers: List<TrainerDefinition> = defaultNewhavenTrainers(),
) : TrainerRepository {

    private val trainersById: Map<Int, TrainerDefinition> = seedTrainers.associateBy { it.id }

    override fun findTrainersInRoom(roomId: String): List<TrainerDefinition> =
        trainersById.values.filter { it.roomId == roomId }

    override fun getById(trainerId: Int): TrainerDefinition? = trainersById[trainerId]

    override fun allTrainers(): List<TrainerDefinition> = trainersById.values.toList()

    companion object {
        const val HALLS_OF_TRAINING_ROOM_ID = "1/289"
        const val THIEF_TRAINING_ROOM_ID = "1/201"
        const val MYSTIC_TRAINING_ROOM_ID = "1/200"
        const val MAGE_TRAINING_ROOM_ID = "1/274"

        /**
         * Returns the default Newhaven training halls and class-specific guild trainers.
         */
        fun defaultNewhavenTrainers(): List<TrainerDefinition> = listOf(
            TrainerDefinition(
                id = 1,
                name = "Master Guild Trainer (Halls of Training)",
                roomId = HALLS_OF_TRAINING_ROOM_ID,
                allowedClassIds = emptySet(),
            ),
            TrainerDefinition(
                id = 2,
                name = "Shadow Guildmaster (Thief Training Room)",
                roomId = THIEF_TRAINING_ROOM_ID,
                allowedClassIds = setOf(ClassTitleCatalog.CLASS_ID_THIEF),
            ),
            TrainerDefinition(
                id = 3,
                name = "Grand Sensei (Mystic Training Room)",
                roomId = MYSTIC_TRAINING_ROOM_ID,
                allowedClassIds = setOf(ClassTitleCatalog.CLASS_ID_MYSTIC),
            ),
            TrainerDefinition(
                id = 4,
                name = "Archmage Tutor (Arcane Training Room)",
                roomId = MAGE_TRAINING_ROOM_ID,
                allowedClassIds = setOf(ClassTitleCatalog.CLASS_ID_MAGE),
            ),
        )
    }
}

/**
 * Domain service governing level-up training, 5-level class title updates,
 * trainer location/cost validation, and CP stat upgrades (F-016).
 */
interface TrainerService {
    /**
     * Trains [player] up by one level if they meet experience, max-level, optional trainer-location,
     * and optional currency requirements. Updates HP, mana, CP, lives, known spells, and `player.title`.
     *
     * @param player Acting player character.
     * @param enforceLocation When `true`, requires an eligible trainer in `player.roomId`.
     * @param chargeCost When `true`, deducts the calculated training fee from `player.totalCopper`.
     * @param rng Optional RNG for deterministic HP roll testing.
     * @return [Result.success] with [LevelUpResult], or [Result.failure] with a reason.
     */
    fun trainLevelUp(
        player: PlayerCharacter,
        enforceLocation: Boolean = false,
        chargeCost: Boolean = true,
        rng: Random = Random,
    ): Result<LevelUpResult>

    /**
     * Upgrades one of [player]'s primary stats by [points] using Character Points (CP),
     * enforcing racial stat maximums, CP availability, and optional trainer location/currency fee.
     *
     * @param player Acting player character.
     * @param statKey Stat name or abbreviation (`str`, `int`, `wil`, `agi`, `hlt`, `chm`).
     * @param points Positive number of points to add.
     * @param enforceLocation When `true`, requires an eligible trainer in `player.roomId`.
     * @param chargeCost When `true`, deducts the stat training fee from `player.totalCopper`.
     * @return [Result.success] with [StatUpgradeResult], or [Result.failure] with a reason.
     */
    fun upgradeStat(
        player: PlayerCharacter,
        statKey: String,
        points: Int = 1,
        enforceLocation: Boolean = false,
        chargeCost: Boolean = false,
    ): Result<StatUpgradeResult>

    /**
     * Computes the copper fee required to train to [targetLevel] at [trainer].
     */
    fun calculateLevelTrainingCost(targetLevel: Int, trainer: TrainerDefinition? = null): Long

    /**
     * Computes the copper fee required to upgrade a stat by [points] at [trainer].
     */
    fun calculateStatUpgradeCost(points: Int, trainer: TrainerDefinition? = null): Long
}

/**
 * Default implementation of [TrainerService] wired via DI to [TrainerRepository] and [SpellCatalogRepository].
 */
class DefaultTrainerService(
    private val trainerRepository: TrainerRepository,
    private val spellCatalog: SpellCatalogRepository,
    private val worldRepository: WorldRepository? = null,
    private val shopRepository: ShopRepository? = null,
) : TrainerService {

    companion object {
        const val MAX_CHARACTER_LEVEL = 75
        const val LIVES_RESTORED_ON_LEVEL_UP = 5
        const val MAX_LIVES = 9
    }

    override fun trainLevelUp(
        player: PlayerCharacter,
        enforceLocation: Boolean,
        chargeCost: Boolean,
        rng: Random,
    ): Result<LevelUpResult> {
        val trainer = resolveTrainerIfRequired(player, enforceLocation)
            .getOrElse { return Result.failure(it) }

        val previousLevel = player.level
        val nextLevel = previousLevel + 1
        if (nextLevel > MAX_CHARACTER_LEVEL) {
            return Result.failure(IllegalStateException("You have reached the maximum level ($MAX_CHARACTER_LEVEL)."))
        }

        if (enforceLocation && trainer != null) {
            if (trainer.minLevel > 0 && nextLevel < trainer.minLevel) {
                return Result.failure(
                    IllegalStateException("You have not progressed far enough to use the training provided here."),
                )
            }
            if (trainer.maxLevel > 0 && nextLevel > trainer.maxLevel) {
                return Result.failure(
                    IllegalStateException("You have progressed too far to use the training provided here."),
                )
            }
        }

        val requiredExp = CharacterFormulas.getTotalExpForLevel(nextLevel, player.race, player.charClass)
        if (player.experience < requiredExp) {
            val remaining = requiredExp - player.experience
            return Result.failure(
                IllegalStateException("You need $remaining more experience before you can train to level $nextLevel."),
            )
        }

        val costCopper = if (chargeCost) calculateLevelTrainingCost(nextLevel, trainer) else 0L
        if (costCopper > 0L && player.totalCopper < costCopper) {
            return Result.failure(
                IllegalStateException(
                    "Training to level $nextLevel costs ${CurrencyHelper.breakdown(costCopper).formatText()}, which you cannot afford.",
                ),
            )
        }

        val previousTitle = player.title
        val previousMaxMana = player.maxMana
        val stats = player.effectiveStats()
        val hpGain = CharacterFormulas.rollLevelUpHpGain(stats.health, previousLevel, player.race, player.charClass, rng)
        val cpGain = CharacterFormulas.cpGainOnTrain(nextLevel)
        val newMaxMana = CharacterFormulas.calculateMaxMana(nextLevel, player.charClass)
        val manaGain = (newMaxMana - previousMaxMana).coerceAtLeast(0)
        val newTitle = ClassTitleCatalog.titleFor(player.charClass.id, nextLevel, player.charClass.levelTitles)

        if (costCopper > 0L) {
            player.totalCopper -= costCopper
        }
        player.level = nextLevel
        player.maxHp += hpGain
        player.currentHp = player.maxHp
        player.maxMana = newMaxMana
        player.currentMana = player.maxMana
        player.characterPoints += cpGain
        player.lives = (player.lives + LIVES_RESTORED_ON_LEVEL_UP).coerceAtMost(MAX_LIVES)
        player.title = newTitle

        val newlyLearned = mutableListOf<String>()
        for (spell in spellCatalog.allSpells()) {
            if (spell.school == player.charClass.magerySchool &&
                spell.minLevel <= player.level &&
                !player.knownSpellIds.contains(spell.id)
            ) {
                player.knownSpellIds.add(spell.id)
                newlyLearned += "${spell.name} (${spell.shortName})"
            }
        }

        return Result.success(
            LevelUpResult(
                previousLevel = previousLevel,
                newLevel = nextLevel,
                hpGained = hpGain,
                newMaxHp = player.maxHp,
                manaGained = manaGain,
                newMaxMana = player.maxMana,
                cpGained = cpGain,
                trainingCostCopper = costCopper,
                previousTitle = previousTitle,
                newTitle = newTitle,
                titleChanged = previousTitle != newTitle,
                newlyLearnedSpells = newlyLearned,
            ),
        )
    }

    override fun upgradeStat(
        player: PlayerCharacter,
        statKey: String,
        points: Int,
        enforceLocation: Boolean,
        chargeCost: Boolean,
    ): Result<StatUpgradeResult> {
        if (points <= 0) {
            return Result.failure(IllegalArgumentException("Stat upgrade points must be greater than zero."))
        }

        val trainer = resolveTrainerIfRequired(player, enforceLocation)
            .getOrElse { return Result.failure(it) }

        if (player.characterPoints < points) {
            return Result.failure(
                IllegalStateException(
                    "Insufficient Character Points: need $points CP, but you only have ${player.characterPoints} CP.",
                ),
            )
        }

        val normalized = normalizeStatKey(statKey)
            ?: return Result.failure(
                IllegalArgumentException("Unknown stat '$statKey'. Use str, int, wil, agi, hlt, or chm."),
            )

        val current = player.baseStats
        val max = player.race.maxStats
        val (prevValue, maxValue) = statBoundsFor(normalized, current, max)

        if (prevValue >= maxValue) {
            return Result.failure(
                IllegalStateException("$normalized is already at your racial maximum ($maxValue)."),
            )
        }

        val targetValue = prevValue + points
        if (targetValue > maxValue) {
            val allowed = maxValue - prevValue
            return Result.failure(
                IllegalStateException(
                    "Cannot add $points to $normalized: racial maximum is $maxValue (only $allowed point(s) remaining).",
                ),
            )
        }

        val costCopper = if (chargeCost) calculateStatUpgradeCost(points, trainer) else 0L
        if (costCopper > 0L && player.totalCopper < costCopper) {
            return Result.failure(
                IllegalStateException(
                    "Upgrading $normalized by $points costs ${CurrencyHelper.breakdown(costCopper).formatText()}, which you cannot afford.",
                ),
            )
        }

        if (costCopper > 0L) {
            player.totalCopper -= costCopper
        }
        player.baseStats = withUpdatedStat(normalized, current, targetValue)
        player.characterPoints -= points

        return Result.success(
            StatUpgradeResult(
                statKey = normalized,
                previousValue = prevValue,
                newValue = targetValue,
                pointsAdded = points,
                cpSpent = points,
                remainingCp = player.characterPoints,
                costCopper = costCopper,
            ),
        )
    }

    override fun calculateLevelTrainingCost(targetLevel: Int, trainer: TrainerDefinition?): Long {
        val base = trainer?.levelTrainingBaseCostCopper ?: TrainerDefinition.DEFAULT_LEVEL_TRAINING_BASE_COPPER
        return targetLevel.coerceAtLeast(1).toLong() * base
    }

    override fun calculateStatUpgradeCost(points: Int, trainer: TrainerDefinition?): Long {
        val perPoint = trainer?.statUpgradeCostPerPointCopper ?: TrainerDefinition.DEFAULT_STAT_UPGRADE_COPPER
        return points.coerceAtLeast(0).toLong() * perPoint
    }

    private fun resolveTrainerIfRequired(
        player: PlayerCharacter,
        enforceLocation: Boolean,
    ): Result<TrainerDefinition?> {
        // 1. Check PostgreSQL/shop-backed training rooms (MajorMUD ShopType == 8)
        val room = worldRepository?.getRoom(player.roomId)
        val roomShop = if (room != null && room.shopId > 0) shopRepository?.getShop(room.shopId)?.definition else null
        if (roomShop != null) {
            if (roomShop.shopTypeId == ShopDefinition.SHOP_TYPE_TRAINING) {
                val shopTrainer = TrainerDefinition(
                    id = roomShop.id,
                    name = roomShop.name,
                    roomId = player.roomId,
                    allowedClassIds = if (roomShop.classLimit > 0) setOf(roomShop.classLimit) else emptySet(),
                    minLevel = roomShop.minLevel,
                    maxLevel = roomShop.maxLevel,
                )
                if (enforceLocation && !shopTrainer.acceptsClass(player.charClass.id)) {
                    return Result.failure(IllegalStateException("This shop is not suitable for your training."))
                }
                return Result.success(shopTrainer)
            }
            // Non-training shop in this room: check static trainer fallback, otherwise reject
            val fallbackTrainers = trainerRepository.findTrainersInRoom(player.roomId)
            val eligibleFallback = fallbackTrainers.firstOrNull { it.acceptsClass(player.charClass.id) }
            if (!enforceLocation) return Result.success(eligibleFallback)
            if (eligibleFallback != null) return Result.success(eligibleFallback)
            return Result.failure(IllegalStateException("This shop is not suitable for your training."))
        }

        // 2. Fallback to static TrainerRepository rooms
        val trainersInRoom = trainerRepository.findTrainersInRoom(player.roomId)
        val eligible = trainersInRoom.firstOrNull { it.acceptsClass(player.charClass.id) }
        if (!enforceLocation) {
            return Result.success(eligible)
        }
        if (trainersInRoom.isEmpty()) {
            return Result.failure(
                IllegalStateException("You must be in an appropriate training room to train!"),
            )
        }
        if (eligible == null) {
            return Result.failure(
                IllegalStateException("This shop is not suitable for your training."),
            )
        }
        return Result.success(eligible)
    }

    private fun normalizeStatKey(raw: String): String? = when (raw.trim().lowercase()) {
        "str", "strength" -> PrimaryStats.KEY_STRENGTH
        "int", "intellect" -> PrimaryStats.KEY_INTELLECT
        "wil", "wis", "willpower" -> PrimaryStats.KEY_WILLPOWER
        "agi", "agility" -> PrimaryStats.KEY_AGILITY
        "hlt", "hea", "health" -> PrimaryStats.KEY_HEALTH
        "chm", "charm" -> PrimaryStats.KEY_CHARM
        else -> null
    }

    private fun statBoundsFor(statKey: String, current: PrimaryStats, max: PrimaryStats): Pair<Int, Int> =
        when (statKey) {
            PrimaryStats.KEY_STRENGTH -> current.strength to max.strength
            PrimaryStats.KEY_INTELLECT -> current.intellect to max.intellect
            PrimaryStats.KEY_WILLPOWER -> current.willpower to max.willpower
            PrimaryStats.KEY_AGILITY -> current.agility to max.agility
            PrimaryStats.KEY_HEALTH -> current.health to max.health
            PrimaryStats.KEY_CHARM -> current.charm to max.charm
            else -> 0 to 0
        }

    private fun withUpdatedStat(statKey: String, current: PrimaryStats, newValue: Int): PrimaryStats =
        when (statKey) {
            PrimaryStats.KEY_STRENGTH -> current.copy(strength = newValue)
            PrimaryStats.KEY_INTELLECT -> current.copy(intellect = newValue)
            PrimaryStats.KEY_WILLPOWER -> current.copy(willpower = newValue)
            PrimaryStats.KEY_AGILITY -> current.copy(agility = newValue)
            PrimaryStats.KEY_HEALTH -> current.copy(health = newValue)
            PrimaryStats.KEY_CHARM -> current.copy(charm = newValue)
            else -> current
        }
}
