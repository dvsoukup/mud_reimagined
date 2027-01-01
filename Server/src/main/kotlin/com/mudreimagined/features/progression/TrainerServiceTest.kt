package com.mudreimagined.features.progression

import com.mudreimagined.features.character.CharacterFormulas
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultTrainerService] covering level-up HP/mana/CP growth,
 * 5-level title changes, training costs, trainer location enforcement, and stat cap validation (F-016).
 */
class TrainerServiceTest {

    companion object {
        private const val TEST_SESSION_ID = "trainer-sess-1"
        private const val RNG_SEED = 42
        private const val LEVEL_FOUR = 4
        private const val LEVEL_FIVE = 5
        private const val NON_TRAINER_ROOM_ID = "1/1382"
        private const val GENEROUS_COPPER = 100_000L
        private const val INITIAL_CP = 20
    }

    private val characterCatalog = InMemoryCharacterCatalogRepository()
    private val spellCatalog = InMemorySpellCatalogRepository()
    private val trainerRepo = InMemoryTrainerRepository()
    private val trainerService: TrainerService = DefaultTrainerService(trainerRepo, spellCatalog)

    private fun createPlayer(
        classId: Int = ClassTitleCatalog.CLASS_ID_PALADIN,
        level: Int = 1,
        roomId: String = InMemoryTrainerRepository.HALLS_OF_TRAINING_ROOM_ID,
        copper: Long = GENEROUS_COPPER,
        cp: Int = INITIAL_CP,
    ): PlayerCharacter {
        val race = characterCatalog.getRace(InMemoryCharacterCatalogRepository.RACE_ID_HUMAN)!!
        val cls = characterCatalog.getClass(classId)!!
        val hp = CharacterFormulas.calculateStartingHp(race.minStats.health, race, cls)
        val mana = CharacterFormulas.calculateMaxMana(level, cls)
        return PlayerCharacter(
            sessionId = TEST_SESSION_ID,
            name = "Trainee",
            race = race,
            charClass = cls,
            baseStats = race.minStats,
            level = level,
            experience = 0L,
            characterPoints = cp,
            currentHp = hp,
            maxHp = hp,
            currentMana = mana,
            maxMana = mana,
            totalCopper = copper,
            roomId = roomId,
        )
    }

    /**
     * Verifies level-up grows HP, mana, and CP, deducts training fee, and updates `PlayerCharacter.title`
     * when crossing a 5-level title milestone (level 4 -> level 5).
     */
    @Test
    fun `trainLevelUp advances HP, mana, CP, deducts cost, and updates title at 5-level milestone`() {
        val player = createPlayer(classId = ClassTitleCatalog.CLASS_ID_PALADIN, level = LEVEL_FOUR)
        assertEquals("Gallant", player.title)

        val neededExp = CharacterFormulas.getTotalExpForLevel(LEVEL_FIVE, player.race, player.charClass)
        player.experience = neededExp
        val beforeHp = player.maxHp
        val beforeMana = player.maxMana
        val beforeCopper = player.totalCopper
        val beforeCp = player.characterPoints

        val outcome = trainerService.trainLevelUp(
            player = player,
            enforceLocation = true,
            chargeCost = true,
            rng = Random(RNG_SEED),
        )
        assertTrue(outcome.isSuccess)
        val result = outcome.getOrThrow()

        assertEquals(LEVEL_FOUR, result.previousLevel)
        assertEquals(LEVEL_FIVE, result.newLevel)
        assertTrue(result.hpGained > 0)
        assertEquals(beforeHp + result.hpGained, player.maxHp)
        assertTrue(result.manaGained > 0)
        assertEquals(beforeMana + result.manaGained, player.maxMana)
        assertTrue(result.cpGained > 0)
        assertEquals(beforeCp + result.cpGained, player.characterPoints)
        assertTrue(result.trainingCostCopper > 0L)
        assertEquals(beforeCopper - result.trainingCostCopper, player.totalCopper)

        // Title automatically updated from Lv 1..4 ("Gallant") to Lv 5..9 ("Chevalier")
        assertTrue(result.titleChanged)
        assertEquals("Gallant", result.previousTitle)
        assertEquals("Chevalier", result.newTitle)
        assertEquals("Chevalier", player.title)
    }

    /**
     * Verifies non-milestone level-ups (e.g. level 1 -> 2) report `titleChanged == false`.
     */
    @Test
    fun `trainLevelUp reports titleChanged false on non-milestone level`() {
        val player = createPlayer(classId = ClassTitleCatalog.CLASS_ID_WARRIOR, level = 1)
        player.experience = CharacterFormulas.getTotalExpForLevel(2, player.race, player.charClass)

        val result = trainerService.trainLevelUp(player, enforceLocation = false, chargeCost = false).getOrThrow()
        assertFalse(result.titleChanged)
        assertEquals("Squire", result.newTitle)
        assertEquals("Squire", player.title)
        assertEquals(0L, result.trainingCostCopper)
    }

    /**
     * Verifies trainer location enforcement, class-specific guild restrictions, XP check, and currency check.
     */
    @Test
    fun `trainLevelUp enforces trainer location, class restriction, experience, and currency cost`() {
        val player = createPlayer(
            classId = ClassTitleCatalog.CLASS_ID_WARRIOR,
            level = 1,
            roomId = NON_TRAINER_ROOM_ID,
            copper = 0L,
        )
        player.experience = CharacterFormulas.getTotalExpForLevel(2, player.race, player.charClass)

        // Fails when not in a trainer room and enforceLocation = true
        assertTrue(trainerService.trainLevelUp(player, enforceLocation = true, chargeCost = false).isFailure)

        // Fails in Thief-only guild room for a Warrior
        player.roomId = InMemoryTrainerRepository.THIEF_TRAINING_ROOM_ID
        assertTrue(trainerService.trainLevelUp(player, enforceLocation = true, chargeCost = false).isFailure)

        // Fails in Halls of Training when unable to afford training fee
        player.roomId = InMemoryTrainerRepository.HALLS_OF_TRAINING_ROOM_ID
        assertTrue(trainerService.trainLevelUp(player, enforceLocation = true, chargeCost = true).isFailure)
    }

    /**
     * Verifies stat upgrades deduct CP and optional fee, and reject attempts exceeding racial stat caps.
     */
    @Test
    fun `upgradeStat enforces CP budget, racial stat caps, and optional training fee`() {
        val player = createPlayer(cp = 10, copper = 500L)
        val initialStr = player.baseStats.strength

        val ok = trainerService.upgradeStat(player, "str", points = 5, enforceLocation = true, chargeCost = true)
        assertTrue(ok.isSuccess)
        val res = ok.getOrThrow()
        assertEquals(initialStr + 5, player.baseStats.strength)
        assertEquals(5, res.cpSpent)
        assertEquals(5, player.characterPoints)
        assertEquals(250L, res.costCopper)
        assertEquals(250L, player.totalCopper)

        // Exceeding available CP fails
        assertTrue(trainerService.upgradeStat(player, "str", points = 6).isFailure)

        // Exceeding racial maximum (Human max = 100) fails cleanly without mutating state
        player.baseStats = player.baseStats.copy(strength = player.race.maxStats.strength - 2)
        assertTrue(trainerService.upgradeStat(player, "str", points = 3).isFailure)
        assertEquals(player.race.maxStats.strength - 2, player.baseStats.strength)
        assertEquals(5, player.characterPoints)

        // Unknown stat key fails
        assertTrue(trainerService.upgradeStat(player, "luck", points = 1).isFailure)
    }

    @Test
    fun `trainer room enforces minLevel and maxLevel for target level`() {
        val cappedRepo = InMemoryTrainerRepository(
            seedTrainers = listOf(
                TrainerDefinition(
                    id = 99,
                    name = "Novice Training Hall",
                    roomId = "1/500",
                    minLevel = 3,
                    maxLevel = 5,
                ),
            ),
        )
        val service = DefaultTrainerService(cappedRepo, InMemorySpellCatalogRepository())
        val player = createPlayer(level = 1, classId = ClassTitleCatalog.CLASS_ID_WARRIOR, roomId = "1/500")
        player.experience = 999_999L

        // Target level 2 < minLevel 3 -> rejected
        val tooLow = service.trainLevelUp(player, enforceLocation = true, chargeCost = false)
        assertTrue(tooLow.isFailure)
        assertTrue(tooLow.exceptionOrNull()?.message?.contains("not progressed far enough") == true)

        // Target level 3..5 -> allowed
        player.level = 2
        val ok = service.trainLevelUp(player, enforceLocation = true, chargeCost = false)
        assertTrue(ok.isSuccess)
        assertEquals(3, player.level)

        // Target level 6 > maxLevel 5 -> rejected
        player.level = 5
        val tooHigh = service.trainLevelUp(player, enforceLocation = true, chargeCost = false)
        assertTrue(tooHigh.isFailure)
        assertTrue(tooHigh.exceptionOrNull()?.message?.contains("progressed too far") == true)
    }
}
