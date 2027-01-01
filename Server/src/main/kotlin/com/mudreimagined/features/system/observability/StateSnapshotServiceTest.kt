package com.mudreimagined.features.system.observability

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.character.PersistedPlayer
import com.mudreimagined.features.character.PlayerRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import com.mudreimagined.shared.config.RealmGameplayConfig
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultStateSnapshotService] using a mocked/fake [PlayerRepository].
 */
class StateSnapshotServiceTest {

    companion object {
        private const val SAMPLE_EPOCH_MS = 1_700_000_123_000L
        private val PERSISTED_PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000042")
        private const val PLAYER_COPPER = 987L
        private const val PLAYER_ROOM_ID = "1/1400"
    }

    /**
     * In-memory fake [PlayerRepository] recording currency and setting writes, with optional failure injection.
     */
    private class FakePlayerRepository(
        private val shouldFail: Boolean = false,
    ) : PlayerRepository {
        val savedCurrencies = mutableListOf<Triple<UUID, String, Long>>()
        val savedSettings = mutableListOf<Triple<UUID, String, String>>()

        override fun findById(playerId: UUID, realmId: Int?, realmSchema: String?): PersistedPlayer? = null
        override fun findByAccountId(accountId: UUID, realmId: Int?, realmSchema: String?): List<PersistedPlayer> = emptyList()
        override fun createPlayer(player: PersistedPlayer, realmId: Int?, realmSchema: String?): Result<PersistedPlayer> =
            Result.failure(UnsupportedOperationException("Not used in snapshot test"))

        override fun upsertSetting(playerId: UUID, key: String, value: String, valueType: String, realmSchema: String?) {
            if (shouldFail) throw IllegalStateException("Simulated database unavailable")
            savedSettings.add(Triple(playerId, key, value))
        }

        override fun upsertCharacteristic(playerId: UUID, key: String, value: String, realmSchema: String?) = Unit
        override fun upsertStat(playerId: UUID, statKey: String, baseValue: Int, realmSchema: String?) = Unit
        override fun addKnownSpell(playerId: UUID, spellId: Int, realmSchema: String?) = Unit

        override fun setCurrency(playerId: UUID, currencyType: String, amount: Long, realmSchema: String?) {
            if (shouldFail) throw IllegalStateException("Simulated database unavailable")
            savedCurrencies.add(Triple(playerId, currencyType, amount))
        }
    }

    private fun createCharacterService(): DefaultCharacterService = DefaultCharacterService(
        catalog = InMemoryCharacterCatalogRepository(),
        itemCatalog = InMemoryItemCatalogRepository(),
        spellCatalog = InMemorySpellCatalogRepository(),
        messageBus = InMemoryMessageBus(),
    )

    /**
     * Verifies that [DefaultStateSnapshotService.takeSnapshot] persists active characters that have
     * a persisted player ID and updates [ServerMetricsRegistry].
     */
    @Test
    fun `takeSnapshot persists active persisted players and updates metrics`() {
        val characterService = createCharacterService()
        val persistedPlayer = characterService.getOrCreateCharacter("sess-1").apply {
            persistedPlayerId = PERSISTED_PLAYER_ID
            totalCopper = PLAYER_COPPER
            roomId = PLAYER_ROOM_ID
        }
        // Ephemeral session without persistedPlayerId should be observed without DB writes
        characterService.getOrCreateCharacter("sess-ephemeral")

        val fakeRepo = FakePlayerRepository()
        val metrics = DefaultServerMetricsRegistry(clock = { SAMPLE_EPOCH_MS })
        val service = DefaultStateSnapshotService(
            characterService = characterService,
            playerRepository = fakeRepo,
            metricsRegistry = metrics,
            realmConfig = RealmGameplayConfig(),
            clock = { SAMPLE_EPOCH_MS },
        )

        val outcome = service.takeSnapshot()

        assertTrue(outcome.succeeded)
        assertEquals(1, outcome.playersSnapshotted)
        assertEquals(2, outcome.activeSessionsObserved)
        assertEquals(SAMPLE_EPOCH_MS, outcome.timestampEpochMs)
        assertEquals(outcome, service.lastOutcome())
        assertEquals(1L, metrics.snapshot().totalSnapshotsSaved)
        assertEquals(listOf(Triple(persistedPlayer.persistedPlayerId!!, "copper", PLAYER_COPPER)), fakeRepo.savedCurrencies)
        assertTrue(fakeRepo.savedSettings.any { it.first == PERSISTED_PLAYER_ID && it.second == "last_room_id" && it.third == PLAYER_ROOM_ID })
    }

    /**
     * Verifies that [DefaultStateSnapshotService.takeSnapshot] degrades safely when the database
     * throws an exception, marking DB health false without propagating the error.
     */
    @Test
    fun `takeSnapshot handles unavailable database safely`() {
        val characterService = createCharacterService()
        characterService.getOrCreateCharacter("sess-1").apply {
            persistedPlayerId = PERSISTED_PLAYER_ID
        }

        val failingRepo = FakePlayerRepository(shouldFail = true)
        val metrics = DefaultServerMetricsRegistry(clock = { SAMPLE_EPOCH_MS })
        val service = DefaultStateSnapshotService(
            characterService = characterService,
            playerRepository = failingRepo,
            metricsRegistry = metrics,
            realmConfig = RealmGameplayConfig(),
            clock = { SAMPLE_EPOCH_MS },
        )

        val outcome = service.takeSnapshot()

        assertFalse(outcome.succeeded)
        assertNotNull(outcome.errorMessage)
        assertEquals(0L, metrics.snapshot().totalSnapshotsSaved)
        assertFalse(metrics.snapshot().databaseHealthy)
        assertFalse(metrics.snapshot().lastSnapshotSucceeded)
    }

    /**
     * Verifies that [DefaultStateSnapshotService.start] and [DefaultStateSnapshotService.stop]
     * are idempotent and clean up cleanly.
     */
    @Test
    fun `start and stop lifecycle calls are idempotent`() {
        val service = DefaultStateSnapshotService(
            characterService = createCharacterService(),
            playerRepository = FakePlayerRepository(),
            metricsRegistry = DefaultServerMetricsRegistry(),
            realmConfig = RealmGameplayConfig(snapshotIntervalSeconds = 60L),
        )

        service.start()
        service.start()
        service.stop()
        service.stop()
    }
}
