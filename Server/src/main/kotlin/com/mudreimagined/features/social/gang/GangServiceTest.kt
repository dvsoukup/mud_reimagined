package com.mudreimagined.features.social.gang

import com.mudreimagined.features.character.DefaultCharacterService
import com.mudreimagined.features.character.InMemoryCharacterCatalogRepository
import com.mudreimagined.features.items.InMemoryItemCatalogRepository
import com.mudreimagined.features.magic.InMemorySpellCatalogRepository
import com.mudreimagined.shared.bus.InMemoryMessageBus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultGangService] covering 1 Leader / 2 Captains / 4 Sergeants / unlimited
 * Members cap enforcement, promotion/demotion permission hierarchy, kicking, leadership transfer,
 * disbanding, and online gang member session lookup.
 */
class GangServiceTest {

    companion object {
        private const val START_EPOCH_MS = 1_700_000_000_000L
        private const val GANG_NAME = "Silver Vanguard"
        private const val RACE_HUMAN_ID = 1
        private const val CLASS_WARRIOR_ID = 1
    }

    private data class Fixture(
        val gangService: DefaultGangService,
        val characterService: DefaultCharacterService,
        val repository: InMemoryGangRepository,
    ) {
        fun spawnPlayer(sessionId: String, name: String) =
            characterService.createOrReroll(
                sessionId = sessionId,
                name = name,
                raceId = RACE_HUMAN_ID,
                classId = CLASS_WARRIOR_ID,
                lawful = true,
            )

        fun addMemberToGang(leaderSession: String, memberSession: String, memberName: String) {
            spawnPlayer(memberSession, memberName)
            assertTrue(gangService.invite(leaderSession, memberName).isSuccess)
            assertTrue(gangService.acceptInvite(memberSession).isSuccess)
        }
    }

    private fun createFixture(): Fixture {
        val bus = InMemoryMessageBus()
        val charService = DefaultCharacterService(
            catalog = InMemoryCharacterCatalogRepository(),
            itemCatalog = InMemoryItemCatalogRepository(),
            spellCatalog = InMemorySpellCatalogRepository(),
            messageBus = bus,
        )
        val repo = InMemoryGangRepository()
        val service = DefaultGangService(
            gangRepository = repo,
            characterService = charService,
            clock = { START_EPOCH_MS },
        )
        return Fixture(service, charService, repo)
    }

    @Test
    fun `enforces strict caps of 1 Leader 2 Captains 4 Sergeants and unlimited Members`() {
        val fixture = createFixture()
        val leaderSession = "gang-leader"
        fixture.spawnPlayer(leaderSession, "Aldric")

        val created = fixture.gangService.createGang(leaderSession, GANG_NAME)
        assertTrue(created.isSuccess)
        assertEquals(1, created.getOrThrow().countByRank(GangRank.LEADER))

        // Add 9 members (total 10 in gang)
        for (i in 1..9) {
            fixture.addMemberToGang(leaderSession, "gang-mem-$i", "Member$i")
        }

        // Promote 2 members to Captain -> succeeds; 3rd Captain must fail
        assertTrue(fixture.gangService.promote(leaderSession, "Member1", GangRank.CAPTAIN).isSuccess)
        assertTrue(fixture.gangService.promote(leaderSession, "Member2", GangRank.CAPTAIN).isSuccess)
        val thirdCaptain = fixture.gangService.promote(leaderSession, "Member3", GangRank.CAPTAIN)
        assertTrue(thirdCaptain.isFailure)
        assertTrue(thirdCaptain.exceptionOrNull()?.message?.contains("2") == true)

        // Direct promotion to a second Leader must fail (1 Leader cap)
        val secondLeader = fixture.gangService.promote(leaderSession, "Member1", GangRank.LEADER)
        assertTrue(secondLeader.isFailure)
        assertTrue(secondLeader.exceptionOrNull()?.message?.contains("1") == true)

        // Promote 4 members to Sergeant -> succeeds; 5th Sergeant must fail
        assertTrue(fixture.gangService.promote(leaderSession, "Member3", GangRank.SERGEANT).isSuccess)
        assertTrue(fixture.gangService.promote(leaderSession, "Member4", GangRank.SERGEANT).isSuccess)
        assertTrue(fixture.gangService.promote(leaderSession, "Member5", GangRank.SERGEANT).isSuccess)
        assertTrue(fixture.gangService.promote(leaderSession, "Member6", GangRank.SERGEANT).isSuccess)
        val fifthSergeant = fixture.gangService.promote(leaderSession, "Member7", GangRank.SERGEANT)
        assertTrue(fifthSergeant.isFailure)
        assertTrue(fifthSergeant.exceptionOrNull()?.message?.contains("4") == true)

        // Unlimited Members: adding more members beyond officer caps succeeds
        fixture.addMemberToGang(leaderSession, "gang-mem-10", "Member10")
        fixture.addMemberToGang(leaderSession, "gang-mem-11", "Member11")

        val gang = fixture.gangService.getGangForSession(leaderSession)
        assertNotNull(gang)
        assertEquals(GangRank.MAX_LEADERS, gang.countByRank(GangRank.LEADER))
        assertEquals(GangRank.MAX_CAPTAINS, gang.countByRank(GangRank.CAPTAIN))
        assertEquals(GangRank.MAX_SERGEANTS, gang.countByRank(GangRank.SERGEANT))
        assertEquals(5, gang.countByRank(GangRank.MEMBER))
    }

    @Test
    fun `enforces promotion demotion invite and kick permission hierarchy`() {
        val fixture = createFixture()
        val leader = "g-ldr"
        val captain = "g-cpt"
        val sergeant = "g-sgt"
        val member = "g-mem"
        val recruit = "g-rec"

        fixture.spawnPlayer(leader, "Aldric")
        fixture.gangService.createGang(leader, GANG_NAME)
        fixture.addMemberToGang(leader, captain, "Lyra")
        fixture.addMemberToGang(leader, sergeant, "Bram")
        fixture.addMemberToGang(leader, member, "Cora")
        fixture.spawnPlayer(recruit, "Dorian")

        fixture.gangService.promote(leader, "Lyra", GangRank.CAPTAIN)
        fixture.gangService.promote(leader, "Bram", GangRank.SERGEANT)

        // Member cannot invite, promote, or kick
        assertTrue(fixture.gangService.invite(member, "Dorian").isFailure)
        assertTrue(fixture.gangService.promote(member, "Bram", GangRank.CAPTAIN).isFailure)
        assertTrue(fixture.gangService.kick(member, "Bram").isFailure)

        // Sergeant can invite, cannot promote to Sergeant/Captain, cannot kick Captain
        assertTrue(fixture.gangService.invite(sergeant, "Dorian").isSuccess)
        assertTrue(fixture.gangService.acceptInvite(recruit).isSuccess)
        assertTrue(fixture.gangService.promote(sergeant, "Cora", GangRank.SERGEANT).isFailure)
        assertTrue(fixture.gangService.kick(sergeant, "Lyra").isFailure)

        // Captain can promote Member -> Sergeant and demote Sergeant -> Member, but cannot promote to Captain
        assertTrue(fixture.gangService.promote(captain, "Cora", GangRank.SERGEANT).isSuccess)
        assertTrue(fixture.gangService.promote(captain, "Bram", GangRank.CAPTAIN).isFailure)
        assertTrue(fixture.gangService.demote(captain, "Cora").isSuccess)
        assertEquals(
            GangRank.MEMBER,
            fixture.gangService.getGangForSession(leader)?.findMember(member)?.rank,
        )

        // Sergeant can kick Member
        assertTrue(fixture.gangService.kick(sergeant, "Dorian").isSuccess)
        assertNull(fixture.gangService.getGangForSession(recruit))

        // Only Leader can disband
        assertTrue(fixture.gangService.disband(captain).isFailure)
    }

    @Test
    fun `leadership transfer roster ordering and online session lookup work accurately`() {
        val fixture = createFixture()
        val leader = "t-ldr"
        val captain = "t-cpt"
        val outsider = "t-out"

        fixture.spawnPlayer(leader, "Aldric")
        fixture.gangService.createGang(leader, GANG_NAME)
        fixture.addMemberToGang(leader, captain, "Lyra")
        fixture.spawnPlayer(outsider, "Outsider")
        fixture.gangService.promote(leader, "Lyra", GangRank.CAPTAIN)

        // Online gang sessions strictly include gang members only
        val onlineIds = fixture.gangService.getOnlineGangMemberSessionIds(leader).toSet()
        assertEquals(setOf(leader, captain), onlineIds)

        // Transfer leadership from Aldric -> Lyra (Aldric steps down to Captain)
        val transferred = fixture.gangService.transferLeadership(leader, "Lyra")
        assertTrue(transferred.isSuccess)
        val gang = transferred.getOrThrow()
        assertEquals(captain, gang.leaderPlayerKey)
        assertEquals(GangRank.LEADER, gang.findMember(captain)?.rank)
        assertEquals(GangRank.CAPTAIN, gang.findMember(leader)?.rank)

        // Roster is sorted highest rank first
        val roster = fixture.gangService.getGangRoster(captain)
        assertEquals(listOf("Lyra", "Aldric"), roster.map { it.playerName })

        // New leader disbands gang
        assertTrue(fixture.gangService.disband(captain).isSuccess)
        assertNull(fixture.gangService.getGangForSession(captain))
        assertNull(fixture.gangService.getGangForSession(leader))
    }
}
