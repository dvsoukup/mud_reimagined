package com.mudreimagined.features.realm

import com.mudreimagined.features.authentication.ProfanityFilter
import kotlin.math.abs

/**
 * Result of checking whether a realm-governed gameplay action is permitted (F-049.5).
 *
 * @property allowed Whether the action is permitted under the active realm's ruleset.
 * @property reason Human-readable explanation when [allowed] is `false`.
 */
data class RealmRuleCheckResult(
    val allowed: Boolean,
    val reason: String? = null,
) {
    companion object {
        fun allow(): RealmRuleCheckResult = RealmRuleCheckResult(allowed = true)
        fun deny(reason: String): RealmRuleCheckResult = RealmRuleCheckResult(allowed = false, reason = reason)
    }
}

/**
 * Domain service enforcing per-realm gameplay rules at runtime (F-049.5):
 * - PvP eligibility (None, 5-level bracket, or Uncapped)
 * - Chat profanity censorship (Censored vs Uncensored)
 * - Death-pile corpse robbing toggle
 * - 9-life cap & shop life-purchase restriction
 */
interface RealmRulesetService {
    /** Resolves the [RealmDefinition] for [realmId], falling back to Silvermere if unknown. */
    fun resolveRealm(realmId: Int): RealmDefinition

    /**
     * Checks whether [attackerLevel] may initiate PvP combat against [targetLevel] on [realmId].
     */
    fun canEngagePvp(realmId: Int, attackerLevel: Int, targetLevel: Int): RealmRuleCheckResult

    /**
     * Filters [message] for chat delivery on [realmId]. On censored realms (Silvermere),
     * offensive terms are masked; on uncensored realms (Khazarad, Rhuduar), the message is unchanged.
     */
    fun filterChatMessage(realmId: Int, message: String): String

    /**
     * Returns `true` if non-owners are permitted to rob/loot another player's death pile on [realmId].
     */
    fun isCorpseRobbingAllowed(realmId: Int): Boolean

    /**
     * Checks whether a character with [currentLives] may purchase an additional life in a shop on [realmId].
     */
    fun canBuyExtraLife(realmId: Int, currentLives: Int): RealmRuleCheckResult
}

/**
 * Default implementation of [RealmRulesetService] backed by [RealmCatalogRepository] and [ProfanityFilter].
 */
class DefaultRealmRulesetService(
    private val realmCatalog: RealmCatalogRepository,
    private val profanityFilter: ProfanityFilter,
) : RealmRulesetService {

    override fun resolveRealm(realmId: Int): RealmDefinition =
        realmCatalog.getRealm(realmId)
            ?: realmCatalog.getRealm(RealmCatalogRepository.REALM_ID_SILVERMERE)
            ?: RealmCatalogRepository.INITIAL_REALMS.first()

    override fun canEngagePvp(realmId: Int, attackerLevel: Int, targetLevel: Int): RealmRuleCheckResult {
        val realm = resolveRealm(realmId)
        val rules = realm.ruleset
        return when (rules.pvpMode) {
            PvpMode.NONE -> RealmRuleCheckResult.deny(
                "PvP combat is disabled on ${realm.name}.",
            )
            PvpMode.LEVEL_BRACKET -> {
                val gap = abs(attackerLevel - targetLevel)
                if (gap > rules.pvpLevelGap) {
                    RealmRuleCheckResult.deny(
                        "On ${realm.name}, PvP is only allowed within ${rules.pvpLevelGap} levels (level difference: $gap).",
                    )
                } else {
                    RealmRuleCheckResult.allow()
                }
            }
            PvpMode.UNCAPPED -> RealmRuleCheckResult.allow()
        }
    }

    override fun filterChatMessage(realmId: Int, message: String): String {
        val realm = resolveRealm(realmId)
        if (!realm.ruleset.chatCensored || message.isBlank()) {
            return message
        }
        if (!profanityFilter.containsProfanity(message)) {
            return message
        }
        // Mask individual tokens that trigger the profanity filter while keeping benign words intact.
        return WORD_TOKEN_REGEX.replace(message) { match ->
            val token = match.value
            if (profanityFilter.containsProfanity(token)) {
                CENSOR_MASK.repeat(token.length.coerceAtLeast(MIN_MASK_LENGTH))
            } else {
                token
            }
        }
    }

    override fun isCorpseRobbingAllowed(realmId: Int): Boolean =
        resolveRealm(realmId).ruleset.corpseRobbingEnabled

    override fun canBuyExtraLife(realmId: Int, currentLives: Int): RealmRuleCheckResult {
        val realm = resolveRealm(realmId)
        val rules = realm.ruleset
        if (!rules.canBuyLives) {
            return RealmRuleCheckResult.deny(
                "Extra lives cannot be purchased on ${realm.name} (hardcore ${rules.maxLives}-life limit).",
            )
        }
        if (rules.maxLives > RealmRuleset.UNCAPPED_LIVES && currentLives >= rules.maxLives) {
            return RealmRuleCheckResult.deny(
                "You have already reached ${realm.name}'s maximum cap of ${rules.maxLives} lives.",
            )
        }
        return RealmRuleCheckResult.allow()
    }

    companion object {
        private val WORD_TOKEN_REGEX = Regex("[A-Za-z0-9@\$!]+")
        private const val CENSOR_MASK = "*"
        private const val MIN_MASK_LENGTH = 3
    }
}
