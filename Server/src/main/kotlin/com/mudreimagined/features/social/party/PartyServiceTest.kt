package com.mudreimagined.features.social.party

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.protocol.PartyStateEvent
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultPartyService] covering invitations, acceptance/decline, kicking,
 * leaving & leader succession, 10-player cap enforcement, Front/Mid/Back tactical ranks,
 * and [PartyStateEvent] broadcasts over [InMemoryMessageBus].
 */
class PartyServiceTest {

    companion object {
        private const val EVENT_TIMEOUT_MS = 2_000L
        private const val START_EPOCH_MS = 1_700_000_000_000L
        private const val LEADER_SESSION = "party-sess-1"
        private const val MEMBER_TWO_SESSION = "party-sess-2"
        private const val MEMBER_THREE_SESSION = "party-sess-3"
        private const val OVERFLOW_SESSION = "party-sess-11"
        private const val RACE_HUMAN_ID = 1
        private const val CLASS_WARRIOR_ID = 1
    }

    private data class Fixture(
        val partyService: DefaultPartyService,
        val characterService: DefaultCharacterService,
        val messageBus: InMemoryMessageBus,
        var nowMs: Long = START_EPOCH_MS,
    ) {
        fun spawnPlayer(sessionId: String, name: String) =
            characterService.createOrReroll(
                sessionId = sessionId,
                name = name,
                raceId = RACE_HUMAN_ID,
                classId = CLASS_WARRIOR_ID,
                lawful = true,
            )
    }

    private fun createFixture(): Fixture {
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        var currentTime = START_EPOCH_MS
        val partyService = DefaultPartyService(
            characterService = charService,
            messageBus = bus,
            clock = { currentTime },
        )
        return Fixture(partyService, charService, bus, currentTime)
    }

    @Test
    fun `invite accept and decline manage membership and publish PartyStateEvent`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Aldric")
        fixture.spawnPlayer(MEMBER_TWO_SESSION, "Lyra")
        fixture.spawnPlayer(MEMBER_THREE_SESSION, "Bram")

        val inviteTwo = fixture.partyService.invite(LEADER_SESSION, "Lyra")
        assertTrue(inviteTwo.isSuccess)

        val leaderEventDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.messageBus.subscribe("session:$LEADER_SESSION").first()
            }
        }
        val memberEventDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.messageBus.subscribe("session:$MEMBER_TWO_SESSION").first()
            }
        }

        val accepted = fixture.partyService.acceptInvite(MEMBER_TWO_SESSION)
        assertTrue(accepted.isSuccess)
        assertEquals(2, accepted.getOrThrow().members.size)

        val leaderPayload = PartyStateEvent.parseFrom(leaderEventDeferred.await().payload)
        val memberPayload = PartyStateEvent.parseFrom(memberEventDeferred.await().payload)
        assertEquals(2, leaderPayload.membersCount)
        assertEquals(LEADER_SESSION, leaderPayload.leaderSessionId)
        assertEquals(leaderPayload.partyId, memberPayload.partyId)

        // Invite third player and decline
        assertTrue(fixture.partyService.invite(LEADER_SESSION, "Bram").isSuccess)
        assertNotNull(fixture.partyService.getPendingInvite(MEMBER_THREE_SESSION))
        assertTrue(fixture.partyService.declineInvite(MEMBER_THREE_SESSION).isSuccess)
        assertNull(fixture.partyService.getPendingInvite(MEMBER_THREE_SESSION))
        assertNull(fixture.partyService.getPartyForSession(MEMBER_THREE_SESSION))
    }

    @Test
    fun `party enforces hard cap of 10 players`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Leader1")

        // Fill party to exact maximum (10 players total)
        for (i in 2..Party.MAX_PARTY_SIZE) {
            val sid = "party-sess-$i"
            val name = "Hero$i"
            fixture.spawnPlayer(sid, name)
            assertTrue(fixture.partyService.invite(LEADER_SESSION, name).isSuccess)
            assertTrue(fixture.partyService.acceptInvite(sid).isSuccess)
        }

        val fullParty = fixture.partyService.getPartyForSession(LEADER_SESSION)
        assertNotNull(fullParty)
        assertEquals(Party.MAX_PARTY_SIZE, fullParty.members.size)
        assertTrue(fullParty.isFull())

        // 11th player invite must be rejected
        fixture.spawnPlayer(OVERFLOW_SESSION, "Hero11")
        val overflowResult = fixture.partyService.invite(LEADER_SESSION, "Hero11")
        assertTrue(overflowResult.isFailure)
        assertTrue(overflowResult.exceptionOrNull()?.message?.contains("10") == true)
    }

    @Test
    fun `kick leave and leader transfer enforce permissions and succession`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Aldric")
        fixture.spawnPlayer(MEMBER_TWO_SESSION, "Lyra")
        fixture.spawnPlayer(MEMBER_THREE_SESSION, "Bram")

        fixture.partyService.invite(LEADER_SESSION, "Lyra")
        fixture.partyService.acceptInvite(MEMBER_TWO_SESSION)
        fixture.partyService.invite(LEADER_SESSION, "Bram")
        fixture.partyService.acceptInvite(MEMBER_THREE_SESSION)

        // Non-leader cannot kick
        assertTrue(fixture.partyService.kick(MEMBER_TWO_SESSION, "Bram").isFailure)

        // Leader kicks Bram
        val afterKick = fixture.partyService.kick(LEADER_SESSION, "Bram")
        assertTrue(afterKick.isSuccess)
        assertNull(fixture.partyService.getPartyForSession(MEMBER_THREE_SESSION))
        assertEquals(2, afterKick.getOrThrow().members.size)

        // Leader transfers leadership to Lyra
        val transferred = fixture.partyService.transferLeader(LEADER_SESSION, "Lyra")
        assertTrue(transferred.isSuccess)
        assertEquals(MEMBER_TWO_SESSION, transferred.getOrThrow().leaderSessionId)

        // New leader leaves -> remaining member (Aldric) automatically becomes leader
        assertTrue(fixture.partyService.leave(MEMBER_TWO_SESSION).isSuccess)
        val remainingParty = fixture.partyService.getPartyForSession(LEADER_SESSION)
        assertNotNull(remainingParty)
        assertEquals(LEADER_SESSION, remainingParty.leaderSessionId)
        assertEquals(1, remainingParty.members.size)

        // Last member leaves -> party is disbanded
        assertTrue(fixture.partyService.leave(LEADER_SESSION).isSuccess)
        assertNull(fixture.partyService.getPartyForSession(LEADER_SESSION))
    }

    @Test
    fun `front mid and back ranks confer distinct tactical modifiers and update via PartyStateEvent`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Aldric")
        fixture.spawnPlayer(MEMBER_TWO_SESSION, "Lyra")

        fixture.partyService.invite(LEADER_SESSION, "Lyra")
        fixture.partyService.acceptInvite(MEMBER_TWO_SESSION)

        // Leader starts FRONT, joiner starts MID
        assertEquals(PartyRank.FRONT, fixture.partyService.getMemberRank(LEADER_SESSION))
        assertEquals(PartyRank.MID, fixture.partyService.getMemberRank(MEMBER_TWO_SESSION))

        // Verify tactical modifier distinctions
        assertTrue(PartyRank.FRONT.meleeDamageMultiplier > PartyRank.MID.meleeDamageMultiplier)
        assertTrue(PartyRank.FRONT.armorClassBonus > PartyRank.MID.armorClassBonus)
        assertTrue(PartyRank.FRONT.aggroWeight > PartyRank.MID.aggroWeight)
        assertTrue(PartyRank.BACK.rangedAndSpellMultiplier > PartyRank.MID.rangedAndSpellMultiplier)
        assertTrue(PartyRank.BACK.aggroWeight < PartyRank.MID.aggroWeight)
        assertTrue(PartyRank.BACK.protectedFromMeleeWhenFrontStands)
        assertFalse(PartyRank.FRONT.protectedFromMeleeWhenFrontStands)

        val eventDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                fixture.messageBus.subscribe("session:$LEADER_SESSION").first()
            }
        }

        // Move Lyra to BACK rank
        val updated = fixture.partyService.setRank(MEMBER_TWO_SESSION, PartyRank.BACK).getOrThrow()
        assertEquals(PartyRank.BACK, fixture.partyService.getMemberRank(MEMBER_TWO_SESSION))

        val protoEvent = PartyStateEvent.parseFrom(eventDeferred.await().payload)
        val lyraProto = protoEvent.membersList.first { it.sessionId == MEMBER_TWO_SESSION }
        assertEquals("BACK", lyraProto.rank)

        // Back rank is protected from melee while Front rank stands, and exposed if Front falls
        assertTrue(updated.isProtectedFromMelee(MEMBER_TWO_SESSION) { sid -> sid == LEADER_SESSION })
        assertFalse(updated.isProtectedFromMelee(MEMBER_TWO_SESSION) { false })
    }

    @Test
    fun `leader is always front rank and cannot change rank`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Aldric")
        fixture.spawnPlayer(MEMBER_TWO_SESSION, "Lyra")

        fixture.partyService.invite(LEADER_SESSION, "Lyra")
        fixture.partyService.acceptInvite(MEMBER_TWO_SESSION)

        // Leader cannot switch to MID or BACK
        assertTrue(fixture.partyService.setRank(LEADER_SESSION, PartyRank.MID).isFailure)
        assertTrue(fixture.partyService.setRank(LEADER_SESSION, PartyRank.BACK).isFailure)
        assertEquals(PartyRank.FRONT, fixture.partyService.getMemberRank(LEADER_SESSION))

        // Transferring leadership to a BACK-rank member automatically promotes them to FRONT
        assertTrue(fixture.partyService.setRank(MEMBER_TWO_SESSION, PartyRank.BACK).isSuccess)
        assertEquals(PartyRank.BACK, fixture.partyService.getMemberRank(MEMBER_TWO_SESSION))

        val transferred = fixture.partyService.transferLeader(LEADER_SESSION, "Lyra")
        assertTrue(transferred.isSuccess)
        assertEquals(PartyRank.FRONT, fixture.partyService.getMemberRank(MEMBER_TWO_SESSION))

        // New leader also cannot leave FRONT
        assertTrue(fixture.partyService.setRank(MEMBER_TWO_SESSION, PartyRank.MID).isFailure)
        assertTrue(fixture.partyService.setRank(MEMBER_TWO_SESSION, PartyRank.BACK).isFailure)
    }

    @Test
    fun `mid and back rank counts cannot exceed front rank count`() = runBlocking {
        val fixture = createFixture()
        fixture.spawnPlayer(LEADER_SESSION, "Aldric")
        fixture.spawnPlayer(MEMBER_TWO_SESSION, "Lyra")
        fixture.spawnPlayer(MEMBER_THREE_SESSION, "Bram")
        fixture.spawnPlayer("party-sess-4", "Cora")

        // 1 FRONT (Aldric), Lyra joins -> MID (1F, 1M)
        fixture.partyService.invite(LEADER_SESSION, "Lyra")
        fixture.partyService.acceptInvite(MEMBER_TWO_SESSION)
        assertEquals(PartyRank.FRONT, fixture.partyService.getMemberRank(LEADER_SESSION))
        assertEquals(PartyRank.MID, fixture.partyService.getMemberRank(MEMBER_TWO_SESSION))

        // Bram joins when mid is at capacity (1M == 1F) -> joins as FRONT (2F, 1M)
        fixture.partyService.invite(LEADER_SESSION, "Bram")
        fixture.partyService.acceptInvite(MEMBER_THREE_SESSION)
        assertEquals(PartyRank.FRONT, fixture.partyService.getMemberRank(MEMBER_THREE_SESSION))

        // Cora joins -> MID (2F, 2M)
        fixture.partyService.invite(LEADER_SESSION, "Cora")
        fixture.partyService.acceptInvite("party-sess-4")
        assertEquals(PartyRank.MID, fixture.partyService.getMemberRank("party-sess-4"))

        // Bram (non-leader FRONT) cannot move to MID or BACK because 2M > 1F would violate capacity
        assertTrue(fixture.partyService.setRank(MEMBER_THREE_SESSION, PartyRank.MID).isFailure)
        assertTrue(fixture.partyService.setRank(MEMBER_THREE_SESSION, PartyRank.BACK).isFailure)

        // Move Lyra and Cora to BACK (2F, 0M, 2B) -> valid!
        assertTrue(fixture.partyService.setRank(MEMBER_TWO_SESSION, PartyRank.BACK).isSuccess)
        assertTrue(fixture.partyService.setRank("party-sess-4", PartyRank.BACK).isSuccess)

        // Bram still cannot move to BACK (would be 1F, 0M, 3B)
        assertTrue(fixture.partyService.setRank(MEMBER_THREE_SESSION, PartyRank.BACK).isFailure)

        // If Bram (FRONT) leaves, one BACK member is automatically pulled forward to FRONT (2F, 0M, 1B)
        assertTrue(fixture.partyService.leave(MEMBER_THREE_SESSION).isSuccess)
        val party = fixture.partyService.getPartyForSession(LEADER_SESSION)
        assertNotNull(party)
        val frontCount = party.members.count { it.rank == PartyRank.FRONT }
        val midCount = party.members.count { it.rank == PartyRank.MID }
        val backCount = party.members.count { it.rank == PartyRank.BACK }
        assertTrue(midCount <= frontCount)
        assertTrue(backCount <= frontCount)
    }
}
