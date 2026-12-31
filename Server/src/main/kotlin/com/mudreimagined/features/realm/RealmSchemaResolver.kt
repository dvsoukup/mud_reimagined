package com.mudreimagined.features.realm

import java.util.UUID

/**
 * Dynamically resolves PostgreSQL realm schema names from `global.realms` and `global.player_realms`
 * so repositories never hardcode specific realm names (e.g. `realm_silvermere`, `realm_khazarad`)
 * and automatically support any newly provisioned realms at runtime (F-049).
 */
interface RealmSchemaResolver {
    /**
     * Resolves the validated PostgreSQL schema name for a known [realmId].
     */
    fun resolveSchemaForRealmId(realmId: Int): String

    /**
     * Resolves the validated PostgreSQL schema name for a realm [slugOrName] (e.g. `"khazarad"`).
     */
    fun resolveSchemaForRealmSlug(slugOrName: String): String

    /**
     * Dynamically resolves the validated PostgreSQL schema name for the realm that [playerId]
     * is permanently affixed to via `global.player_realms`.
     */
    fun resolveSchemaForPlayer(playerId: UUID): String

    /**
     * Returns the validated PostgreSQL schema name of the default (first active) realm.
     */
    fun defaultRealmSchema(): String

    /**
     * Returns all active realm PostgreSQL schema names ordered by realm ID.
     */
    fun allActiveRealmSchemas(): List<String>

    /**
     * Validates that [schemaName] is a safe lowercase SQL identifier (`^[a-z][a-z0-9_]*$`)
     * before interpolating it into SQL queries.
     */
    fun validateSchemaName(schemaName: String): String

    companion object {
        val VALID_SCHEMA_NAME_REGEX = Regex("^[a-z][a-z0-9_]*$")
        const val FALLBACK_DEFAULT_SCHEMA = "realm_silvermere"
    }
}

/**
 * Default [RealmSchemaResolver] backed by [RealmCatalogRepository].
 */
class DefaultRealmSchemaResolver(
    private val realmCatalog: RealmCatalogRepository,
) : RealmSchemaResolver {

    override fun resolveSchemaForRealmId(realmId: Int): String {
        val realm = realmCatalog.getRealm(realmId)
            ?: throw IllegalArgumentException("Unknown realm ID: $realmId.")
        return validateSchemaName(realm.schemaName)
    }

    override fun resolveSchemaForRealmSlug(slugOrName: String): String {
        val realm = realmCatalog.findRealm(slugOrName)
            ?: throw IllegalArgumentException("Unknown realm: '$slugOrName'.")
        return validateSchemaName(realm.schemaName)
    }

    override fun resolveSchemaForPlayer(playerId: UUID): String {
        val realm = realmCatalog.findPlayerRealm(playerId)
        return if (realm != null) {
            validateSchemaName(realm.schemaName)
        } else {
            defaultRealmSchema()
        }
    }

    override fun defaultRealmSchema(): String {
        val firstActive = realmCatalog.allRealms().firstOrNull()
        return validateSchemaName(firstActive?.schemaName ?: RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA)
    }

    override fun allActiveRealmSchemas(): List<String> {
        val schemas = realmCatalog.allRealms().map { validateSchemaName(it.schemaName) }
        return schemas.ifEmpty { listOf(RealmSchemaResolver.FALLBACK_DEFAULT_SCHEMA) }
    }

    override fun validateSchemaName(schemaName: String): String {
        val trimmed = schemaName.trim()
        require(RealmSchemaResolver.VALID_SCHEMA_NAME_REGEX.matches(trimmed)) {
            "Invalid PostgreSQL realm schema name: '$schemaName'."
        }
        return trimmed
    }
}
