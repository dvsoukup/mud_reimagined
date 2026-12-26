package com.mudreimagined.features.authentication

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [ConfigurableProfanityFilter].
 */
class ProfanityFilterTest {

    /**
     * Verifies direct profanity, leetspeak, and separator obfuscation are detected
     * while normal fantasy names are accepted.
     */
    @Test
    fun `containsProfanity catches obfuscated offensive terms without false positives`() {
        val filter = ConfigurableProfanityFilter()

        assertTrue(filter.containsProfanity("badfuckword"))
        assertTrue(filter.containsProfanity("f.u.c.k"))
        assertTrue(filter.containsProfanity("sh1t_lord"))
        assertTrue(filter.containsProfanity("a$\$hole"))
        assertTrue(filter.containsProfanity("big ass"))

        assertFalse(filter.containsProfanity("Aldric"))
        assertFalse(filter.containsProfanity("Cassian"))
        assertFalse(filter.containsProfanity("ShadowAssassin"))
        assertFalse(filter.containsProfanity("Valen"))
    }

    /**
     * Verifies name length validation, custom blocked terms, and email local-part filtering.
     */
    @Test
    fun `validateName and validateEmailLocalPart enforce length and profanity rules`() {
        val filter = ConfigurableProfanityFilter(
            blockedTerms = ConfigurableProfanityFilter.DEFAULT_BLOCKED_TERMS + "griefbot",
        )

        assertTrue(filter.validateName("A").isFailure)
        assertTrue(filter.validateName("A".repeat(30)).isFailure)
        assertTrue(filter.validateName("GriefBot99").isFailure)
        assertTrue(filter.validateName("Aldric").isSuccess)

        assertTrue(filter.validateEmailLocalPart("sh1tface@example.com").isFailure)
        assertTrue(filter.validateEmailLocalPart("hero.aldric@example.com").isSuccess)
    }
}
