package com.mudreimagined.features.character

import com.mudreimagined.features.commands.TerminalEmitter
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RealmLogoutServiceTest {

    private fun createFixture(initialNowMs: Long = 1_000_000L): Triple<RealmLogoutService, PlayerCharacter, () -> Unit> {
        var nowMs = initialNowMs
        val bus = InMemoryMessageBus()
        val terminal = TerminalEmitter(bus)
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val player = charService.getOrCreateCharacter("sess-logout-1")
        val service = RealmLogoutService(charService, terminal, clock = { nowMs })
        return Triple(service, player) { nowMs += 1_000L }
    }

    @Test
    fun `requestLogout blocks while player is in active combat`() = runBlocking {
        val (service, player, _) = createFixture()
        player.inCombat = true

        val result = service.requestLogout(player)
        assertIs<LogoutRequestResult.BlockedInCombat>(result)
        assertFalse(player.isLoggingOut)
    }

    @Test
    fun `requestLogout enforces 30 second post-combat cooldown and reports remaining seconds`() = runBlocking {
        var nowMs = 1_000_000L
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val player = charService.getOrCreateCharacter("sess-cooldown")
        val service = RealmLogoutService(charService, TerminalEmitter(bus), clock = { nowMs })

        player.recordCombatActivity(nowMs)
        nowMs += 12_000L // 18 seconds left in 30s cooldown

        val blocked = service.requestLogout(player)
        val cooldown = assertIs<LogoutRequestResult.BlockedCombatCooldown>(blocked)
        assertEquals(18, cooldown.remainingSeconds)
        assertFalse(player.isLoggingOut)

        nowMs += 18_000L // full 30 seconds elapsed
        val started = service.requestLogout(player)
        assertIs<LogoutRequestResult.Started>(started)
        assertTrue(player.isLoggingOut)
        assertTrue(player.isKneeling)
    }

    @Test
    fun `kneel logout completes after 10 seconds and invokes completion callback`() = runBlocking {
        var nowMs = 2_000_000L
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val player = charService.getOrCreateCharacter("sess-10s")
        val service = RealmLogoutService(charService, TerminalEmitter(bus), clock = { nowMs })

        var completedPlayer: PlayerCharacter? = null
        service.onLogoutCompleted = { completedPlayer = it }

        val started = assertIs<LogoutRequestResult.Started>(service.requestLogout(player))
        assertEquals(nowMs + PlayerCharacter.LOGOUT_CHANNEL_DURATION_MS, started.readyAtEpochMs)

        // At 9 seconds, still kneeling
        nowMs += 9_000L
        service.tickLogouts(nowMs)
        assertTrue(player.isLoggingOut)
        assertEquals(null, completedPlayer)

        // At 10 seconds, logout completes
        nowMs += 1_000L
        service.tickLogouts(nowMs)
        assertFalse(player.isLoggingOut)
        assertEquals(player, completedPlayer)
    }

    @Test
    fun `combat activity interrupts active logout countdown`() = runBlocking {
        var nowMs = 3_000_000L
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val player = charService.getOrCreateCharacter("sess-interrupt")
        val service = RealmLogoutService(charService, TerminalEmitter(bus), clock = { nowMs })

        var completed = false
        service.onLogoutCompleted = { completed = true }

        assertIs<LogoutRequestResult.Started>(service.requestLogout(player))
        nowMs += 4_000L
        assertTrue(player.recordCombatActivity(nowMs))
        assertFalse(player.isLoggingOut)

        nowMs += 10_000L
        service.tickLogouts(nowMs)
        assertFalse(completed)
    }
}
