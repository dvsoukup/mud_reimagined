package com.mudreimagined.features.authentication

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [DefaultQrLoginService] verifying challenge creation, mobile approval,
 * single-use polling consumption, and expiration.
 */
class QrLoginServiceTest {

    /**
     * Mutable deterministic clock for testing QR token expiry without sleeping.
     */
    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("UTC")
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = current
    }

    companion object {
        private const val TEST_TTL_SECONDS = 60L
        private const val MOBILE_IP = "192.168.1.42"
    }

    /**
     * Verifies the full happy path: create -> poll pending -> approve -> poll receives session once -> consumed.
     */
    @Test
    fun `qr login lifecycle issues single-use session after mobile approval`() {
        val repo = InMemoryAccountRepository()
        val account = repo.createAccount("mobile@example.com", "hashed-pw", "MobileHero")
        val clock = MutableClock(Instant.parse("2026-01-01T12:00:00Z"))
        val service = DefaultQrLoginService(repo, clock = clock, ttlSeconds = TEST_TTL_SECONDS)

        val challenge = service.createQrChallenge()
        assertEquals(QrChallengeStatus.PENDING, challenge.status)
        assertEquals(clock.current.plusSeconds(TEST_TTL_SECONDS), challenge.expiresAt)

        val pendingPoll = service.pollQrChallenge(challenge.token).getOrThrow()
        assertEquals(QrChallengeStatus.PENDING, pendingPoll.status)
        assertNull(pendingPoll.session)

        val approved = service.approveQrChallenge(challenge.token, account.id, MOBILE_IP).getOrThrow()
        assertEquals(QrChallengeStatus.APPROVED, approved.status)
        assertEquals(account.id, approved.approvedAccountId)

        // First poll after approval receives the session
        val approvedPoll = service.pollQrChallenge(challenge.token).getOrThrow()
        assertEquals(QrChallengeStatus.APPROVED, approvedPoll.status)
        assertNotNull(approvedPoll.session)
        assertEquals(account.id, approvedPoll.session!!.accountId)

        // Second poll sees CONSUMED with no session re-issued
        val secondPoll = service.pollQrChallenge(challenge.token).getOrThrow()
        assertEquals(QrChallengeStatus.CONSUMED, secondPoll.status)
        assertNull(secondPoll.session)

        // Re-approving an already approved/consumed token fails
        assertTrue(service.approveQrChallenge(challenge.token, account.id, MOBILE_IP).isFailure)
    }

    /**
     * Verifies that expired QR challenges cannot be approved and report EXPIRED on poll.
     */
    @Test
    fun `expired qr challenge rejects approval and reports EXPIRED on poll`() {
        val repo = InMemoryAccountRepository()
        val account = repo.createAccount("late@example.com", "hashed-pw", "LateHero")
        val clock = MutableClock(Instant.parse("2026-01-01T12:00:00Z"))
        val service = DefaultQrLoginService(repo, clock = clock, ttlSeconds = TEST_TTL_SECONDS)

        val challenge = service.createQrChallenge()
        clock.current = clock.current.plusSeconds(TEST_TTL_SECONDS + 1)

        assertTrue(service.approveQrChallenge(challenge.token, account.id, MOBILE_IP).isFailure)

        val poll = service.pollQrChallenge(challenge.token).getOrThrow()
        assertEquals(QrChallengeStatus.EXPIRED, poll.status)
        assertNull(poll.session)
    }
}
