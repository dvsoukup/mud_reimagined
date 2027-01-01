package com.mudreimagined.features.quests

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.features.reputation.DefaultReputationService
import com.mudreimagined.features.reputation.ReputationTier
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultQuestService] and [QuestCommandHandler] using in-memory repositories,
 * covering quest chaining, prerequisites, level & reputation gating, all objective types,
 * reward granting, repeatability, abandonment, and world triggers.
 */
class QuestServiceTest {

    private val charCatalog = InMemoryCharacterCatalogRepository()
    private val itemCatalog = InMemoryItemCatalogRepository()
    private val reputationService = DefaultReputationService()

    private fun createPlayer(
        sessionId: String = "quest-sess-1",
        level: Int = 1,
        evilPoints: Int = 0,
        roomId: String = InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID,
    ): PlayerCharacter {
        val race = charCatalog.getRace(1)!!
        val charClass = charCatalog.getClass(1)!!
        return PlayerCharacter(
            sessionId = sessionId,
            name = "Aldric",
            race = race,
            charClass = charClass,
            baseStats = PrimaryStats(50, 50, 50, 50, 50, 50),
            level = level,
            experience = 0L,
            currentHp = 50,
            maxHp = 50,
            currentMana = 20,
            maxMana = 20,
            evilPoints = evilPoints,
            totalCopper = 100L,
            roomId = roomId,
        )
    }

    private fun createService(
        repo: QuestRepository = InMemoryQuestRepository(),
    ): DefaultQuestService = DefaultQuestService(
        questRepository = repo,
        reputationService = reputationService,
        itemCatalog = itemCatalog,
        clockEpochMs = { 1_700_000_000_000L },
    )

    @Test
    fun `accepts, tracks kill and visit objectives, completes, and grants all rewards`() {
        val service = createService()
        val player = createPlayer(evilPoints = 0)

        val acceptResult = service.acceptQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE)
        assertTrue(acceptResult.isSuccess)

        // Duplicate accept is rejected
        assertTrue(service.acceptQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE).isFailure)

        // Completing before objectives finish fails
        assertTrue(service.completeQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE).isFailure)

        // Kill 3 goblins
        val kill1 = service.onMonsterKilled(player, "Gate Goblin")
        assertEquals(1, kill1.size)
        assertEquals(1, kill1[0].currentCount)
        assertFalse(kill1[0].objectiveCompleted)

        service.onMonsterKilled(player, "Gate Goblin")
        val kill3 = service.onMonsterKilled(player, "Goblin Scout")
        assertEquals(3, kill3[0].currentCount)
        assertTrue(kill3[0].objectiveCompleted)
        assertFalse(kill3[0].questReadyToComplete)

        // Visit Eastern Road
        val visit = service.onRoomEntered(player, InMemoryQuestRepository.EASTERN_ROAD_ROOM_ID)
        assertEquals(1, visit.size)
        assertTrue(visit[0].objectiveCompleted)
        assertTrue(visit[0].questReadyToComplete)

        // Complete quest and verify XP, copper, item, and reputation rewards
        val xpBefore = player.experience
        val copperBefore = player.totalCopper
        val repBefore = reputationService.getReputationScore(player)

        val completeResult = service.completeQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE)
        assertTrue(completeResult.isSuccess)
        val completion = completeResult.getOrThrow()

        assertEquals(300L, completion.xpGranted)
        assertEquals(150L, completion.copperGranted)
        assertEquals(listOf("minor healing potion"), completion.itemsGranted)
        assertEquals(15, completion.reputationDelta)

        assertEquals(xpBefore + 300L, player.experience)
        assertEquals(copperBefore + 150L, player.totalCopper)
        assertEquals(repBefore + 15, reputationService.getReputationScore(player))
        assertTrue(player.inventory.any { it.template.name == "minor healing potion" })

        // Non-repeatable quest cannot be accepted again
        assertTrue(service.acceptQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE).isFailure)
        assertEquals(1, service.listCompletedQuests(player).size)
        assertEquals(0, service.listActiveQuests(player).size)
    }

    @Test
    fun `enforces prerequisite quest chaining and executes world triggers and item collection`() {
        val service = createService()
        val player = createPlayer(evilPoints = 0)

        // Chained quest #2 cannot be accepted before #1 is completed
        val blocked = service.acceptQuest(player, InMemoryQuestRepository.SLUG_SEWER_SEAL)
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull()?.message?.contains("Newhaven Gate Defense") == true)

        // Complete prerequisite quest #1
        service.acceptQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE)
        repeat(3) { service.onMonsterKilled(player, "goblin") }
        service.onRoomEntered(player, InMemoryQuestRepository.EASTERN_ROAD_ROOM_ID)
        assertTrue(service.completeQuest(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE).isSuccess)

        // Now quest #2 appears in available quests and can be accepted
        assertTrue(
            service.listAvailableQuests(player, InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID)
                .any { it.slug == InMemoryQuestRepository.SLUG_SEWER_SEAL },
        )
        assertTrue(service.acceptQuest(player, InMemoryQuestRepository.SLUG_SEWER_SEAL).isSuccess)

        // Pulling lever in Eastern Road fires world trigger and advances TRIGGER_ACTION objective
        val triggerRes = service.onWorldTriggerExecuted(
            player,
            InMemoryQuestRepository.EASTERN_ROAD_ROOM_ID,
            "pull lever",
        )
        assertTrue(triggerRes.isSuccess)
        val triggerData = triggerRes.getOrThrow()
        assertEquals(1, triggerData.questUpdates.size)
        assertTrue(triggerData.questUpdates[0].objectiveCompleted)

        // Collect a torch to finish objective 2
        val collectUpdates = service.onItemCollected(player, "torch")
        assertEquals(1, collectUpdates.size)
        assertTrue(collectUpdates[0].questReadyToComplete)

        val done = service.completeQuest(player, InMemoryQuestRepository.SLUG_SEWER_SEAL)
        assertTrue(done.isSuccess)
        assertTrue(player.inventory.any { it.template.name == "silver ring of warding" })
    }

    @Test
    fun `enforces level and reputation tier gating and talk npc objectives`() {
        val service = createService()

        // Level 1 Neutral player fails level check first
        val lowLevelNeutral = createPlayer(sessionId = "s-low", level = 1, evilPoints = 0)
        val failLevel = service.acceptQuest(lowLevelNeutral, InMemoryQuestRepository.SLUG_SANCTUARY_BLESSING)
        assertTrue(failLevel.isFailure)
        assertTrue(failLevel.exceptionOrNull()?.message?.contains("level 2") == true)

        // Level 2 Neutral player fails reputation check (requires GOOD)
        val lvl2Neutral = createPlayer(sessionId = "s-neut", level = 2, evilPoints = 0)
        val failRep = service.acceptQuest(lvl2Neutral, InMemoryQuestRepository.SLUG_SANCTUARY_BLESSING)
        assertTrue(failRep.isFailure)
        assertTrue(failRep.exceptionOrNull()?.message?.contains("Good") == true)

        // Level 2 Good player succeeds and completes via TALK_NPC
        val lvl2Good = createPlayer(sessionId = "s-good", level = 2, evilPoints = -60)
        assertTrue(service.acceptQuest(lvl2Good, InMemoryQuestRepository.SLUG_SANCTUARY_BLESSING).isSuccess)

        val talkUpdates = service.onNpcTalked(lvl2Good, "High Cleric Seraphina")
        assertEquals(1, talkUpdates.size)
        assertTrue(talkUpdates[0].questReadyToComplete)

        val complete = service.completeQuest(lvl2Good, InMemoryQuestRepository.SLUG_SANCTUARY_BLESSING)
        assertTrue(complete.isSuccess)
        assertEquals(30, complete.getOrThrow().reputationDelta)
    }

    @Test
    fun `supports repeatable quests and abandoning active quests`() {
        val service = createService()
        val player = createPlayer(evilPoints = 50) // OUTLAW meets bounty_goblin_ears minRep OUTLAW

        // Accept and abandon
        assertTrue(service.acceptQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY).isSuccess)
        service.onMonsterKilled(player, "goblin")
        assertTrue(service.abandonQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY).isSuccess)
        assertEquals(0, service.listActiveQuests(player).size)

        // Re-accept after abandon starts fresh at 0/2
        val reAccepted = service.acceptQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY)
        assertTrue(reAccepted.isSuccess)
        assertEquals(0, reAccepted.getOrThrow().objectives.values.first().currentCount)

        // Complete first time
        repeat(2) { service.onMonsterKilled(player, "goblin") }
        assertTrue(service.completeQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY).isSuccess)

        // Repeatable quest can be accepted and completed a second time
        assertTrue(service.acceptQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY).isSuccess)
        repeat(2) { service.onMonsterKilled(player, "goblin") }
        assertTrue(service.completeQuest(player, InMemoryQuestRepository.SLUG_ROAD_PATROL_BOUNTY).isSuccess)
        assertEquals(300L, player.experience)
    }

    @Test
    fun `evaluates world trigger conditions and executes reputation and message effects`() {
        val service = createService()
        val outlaw = createPlayer(sessionId = "s-outlaw", evilPoints = 60)

        // 'pray shrine' requires NEUTRAL reputation, so OUTLAW fails
        val blockedPray = service.onWorldTriggerExecuted(
            outlaw,
            InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID,
            "pray shrine",
        )
        assertTrue(blockedPray.isFailure)

        // Neutral player succeeds and gains +5 reputation
        val neutral = createPlayer(sessionId = "s-neutral", evilPoints = 0)
        val okPray = service.onWorldTriggerExecuted(
            neutral,
            InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID,
            "pray shrine",
        )
        assertTrue(okPray.isSuccess)
        assertEquals(5, reputationService.getReputationScore(neutral))

        // Unconditional 'ring bell' succeeds for anyone
        val bell = service.onWorldTriggerExecuted(
            outlaw,
            InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID,
            "ring bell",
        )
        assertTrue(bell.isSuccess)
        assertTrue(bell.getOrThrow().effectSummary.contains("watchtower bell"))

        // Unknown command fails with NoSuchElementException
        val unknown = service.onWorldTriggerExecuted(
            neutral,
            InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID,
            "dance wildly",
        )
        assertTrue(unknown.exceptionOrNull() is NoSuchElementException)
    }

    @Test
    fun `quest command handler dispatches accept, reputation, and world triggers cleanly`() = runBlocking {
        val bus = InMemoryMessageBus()
        val terminal = TerminalEmitter(bus)
        val spellCatalog = InMemorySpellCatalogRepository()
        val charService = DefaultCharacterService(charCatalog, itemCatalog, spellCatalog, bus)
        val questService = createService()
        val handler = QuestCommandHandler(questService, reputationService, charService, terminal)

        val player = charService.getOrCreateCharacter("handler-sess-1")
        player.roomId = InMemoryQuestRepository.NEWHAVEN_GATE_ROOM_ID
        assertEquals(ReputationTier.GOOD, reputationService.getTier(player))

        handler.handleQuestsCommand(player, "")
        handler.handleAccept(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE)
        assertEquals(1, questService.listActiveQuests(player).size)

        handler.handleReputation(player)
        assertTrue(handler.tryHandleWorldTrigger(player, "ring bell"))
        assertFalse(handler.tryHandleWorldTrigger(player, "nonexistent trigger"))

        handler.handleAbandon(player, InMemoryQuestRepository.SLUG_GOBLIN_MENACE)
        assertEquals(0, questService.listActiveQuests(player).size)
    }
}
