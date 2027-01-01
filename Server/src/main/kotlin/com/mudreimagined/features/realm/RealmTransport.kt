package com.mudreimagined.features.realm

import com.mudreimagined.features.admin.sysop.AdminHttpAuthOutcome
import com.mudreimagined.features.admin.sysop.SysopAuthorizationService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * HTTP admin/ops transport layer for F-036 Realm Generation, F-041 Import Pipeline Validation,
 * and Live Content Updates. Delegates all business logic strictly to [RealmService].
 *
 * When [sysopAuthorizationService] is provided and `ServerConfig.adminToken` is configured,
 * all `/api/admin/realm` routes require a valid `X-Sysop-Token` or `Authorization: Bearer <token>` header.
 */
class RealmTransport(
    private val realmService: RealmService,
    private val sysopAuthorizationService: SysopAuthorizationService? = null,
    private val realmSchemaResolver: RealmSchemaResolver? = null,
) {
    private fun resolveSchemaFromQuery(call: ApplicationCall): String? {
        val explicitSchema = call.request.queryParameters["realmSchema"]?.takeIf { it.isNotBlank() }
        if (explicitSchema != null) return explicitSchema
        val realmId = call.request.queryParameters["realmId"]?.toIntOrNull()
        if (realmId != null && realmSchemaResolver != null) {
            return realmSchemaResolver.resolveSchemaForRealmId(realmId)
        }
        val realmSlug = call.request.queryParameters["realm"]?.takeIf { it.isNotBlank() }
        if (realmSlug != null && realmSchemaResolver != null) {
            return realmSchemaResolver.resolveSchemaForRealmSlug(realmSlug)
        }
        return null
    }

    /**
     * Installs the `/api/admin/realm` endpoints on the Ktor [Routing] tree.
     */
    fun installRoutes(routing: Routing) {
        routing.route("/api/admin/realm") {
            get("/status") {
                if (!authorizeRequest(call, "/api/admin/realm/status")) return@get
                val realmSchema = resolveSchemaFromQuery(call)
                val status = realmService.getRealmStatus(realmSchema)
                val json = buildString {
                    append("{")
                    append("\"accounts\":${status.accountsCount},")
                    append("\"players\":${status.playersCount},")
                    append("\"stateRooms\":${status.stateRoomsCount},")
                    append("\"stateMobs\":${status.stateMobsCount},")
                    append("\"stateItems\":${status.stateItemsCount},")
                    append("\"stateShops\":${status.stateShopsCount},")
                    append("\"stateShopItems\":${status.stateShopItemsCount},")
                    append("\"contentRooms\":${status.contentRoomsCount},")
                    append("\"contentSpells\":${status.contentSpellsCount},")
                    append("\"contentAbilities\":${status.contentAbilitiesCount},")
                    append("\"messagesCombat\":${status.messagesCombatCount},")
                    append("\"messagesMonsters\":${status.messagesMonstersCount},")
                    append("\"messagesSpells\":${status.messagesSpellsCount},")
                    append("\"messagesItems\":${status.messagesItemsCount}")
                    append("}")
                }
                call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
            }

            get("/validate-import") {
                if (!authorizeRequest(call, "/api/admin/realm/validate-import")) return@get
                val report = realmService.validateImportSchema()
                call.respondText(
                    serializeValidationReport(report),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            post("/import-content") {
                if (!authorizeRequest(call, "/api/admin/realm/import-content")) return@post
                val report = realmService.runImportToContent()
                call.respondText(
                    serializeImportReport(report),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            post("/generate") {
                if (!authorizeRequest(call, "/api/admin/realm/generate")) return@post
                val runImport = call.request.queryParameters["runImport"]?.toBooleanStrictOrNull() ?: false
                val resetPlayers = call.request.queryParameters["resetPlayers"]?.toBooleanStrictOrNull() ?: true
                val realmId = call.request.queryParameters["realmId"]?.toIntOrNull()
                val realmSlug = call.request.queryParameters["realm"]?.takeIf { it.isNotBlank() }
                val realmSchema = call.request.queryParameters["realmSchema"]?.takeIf { it.isNotBlank() }
                val report = realmService.generateFreshRealm(
                    RealmGenerationOptions(
                        runImportPipeline = runImport,
                        resetPlayersToSpawn = resetPlayers,
                        realmId = realmId,
                        realmSlug = realmSlug,
                        realmSchema = realmSchema,
                    ),
                )
                val statusCode = if (report.aborted) {
                    HttpStatusCode.UnprocessableEntity
                } else {
                    HttpStatusCode.OK
                }
                val json = buildString {
                    append("{")
                    append("\"aborted\":${report.aborted},")
                    append("\"preservedAccounts\":${report.preservedAccounts},")
                    append("\"refreshedPlayers\":${report.refreshedPlayers},")
                    append("\"hydratedRooms\":${report.hydratedRooms},")
                    append("\"hydratedRoomCurrencies\":${report.hydratedRoomCurrencies},")
                    append("\"hydratedShops\":${report.hydratedShops},")
                    append("\"hydratedShopItems\":${report.hydratedShopItems},")
                    append("\"hydratedMobs\":${report.hydratedMobs},")
                    append("\"hydratedMobCurrencies\":${report.hydratedMobCurrencies},")
                    append("\"hydratedGroundItems\":${report.hydratedGroundItems},")
                    append("\"hydratedShopItemLocations\":${report.hydratedShopItemLocations},")
                    append("\"hydratedMobItemLocations\":${report.hydratedMobItemLocations}")
                    if (report.validationReport != null) {
                        append(",\"validation\":${serializeValidationReport(report.validationReport)}")
                    }
                    if (report.importReport != null) {
                        append(",\"import\":${serializeImportReport(report.importReport)}")
                    }
                    append("}")
                }
                call.respondText(json, ContentType.Application.Json, statusCode)
            }

            post("/live-update") {
                if (!authorizeRequest(call, "/api/admin/realm/live-update")) return@post
                val realmSchema = resolveSchemaFromQuery(call)
                val report = realmService.applyLiveContentUpdate(realmSchema = realmSchema)
                val json = buildString {
                    append("{")
                    append("\"roomsAdded\":${report.roomsAdded},")
                    append("\"roomsRemoved\":${report.roomsRemoved},")
                    append("\"shopsAdded\":${report.shopsAdded},")
                    append("\"shopsRemoved\":${report.shopsRemoved},")
                    append("\"mobsRemoved\":${report.mobsRemoved},")
                    append("\"npcsSpawned\":${report.npcsSpawned},")
                    append("\"playersDiverted\":${report.playersDiverted.size},")
                    append("\"itemsReconciled\":${report.itemsReconciled.size}")
                    append("}")
                }
                call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
            }
        }
    }

    private fun serializeValidationReport(report: ImportValidationReport): String = buildString {
        append("{")
        append("\"isValid\":${report.isValid},")
        append("\"hasBlockingErrors\":${report.hasBlockingErrors},")
        append("\"checkedTables\":${report.checkedTables},")
        append("\"errorCount\":${report.errors.size},")
        append("\"warningCount\":${report.warnings.size},")
        append("\"issues\":[")
        report.issues.forEachIndexed { idx, issue ->
            if (idx > 0) append(",")
            append("{")
            append("\"severity\":\"${issue.severity.name}\",")
            append("\"category\":\"${issue.category.name}\",")
            append("\"tableName\":\"${escapeJson(issue.tableName)}\",")
            if (issue.columnName != null) {
                append("\"columnName\":\"${escapeJson(issue.columnName)}\",")
            } else {
                append("\"columnName\":null,")
            }
            append("\"affectedCount\":${issue.affectedCount},")
            append("\"message\":\"${escapeJson(issue.message)}\"")
            append("}")
        }
        append("]")
        append("}")
    }

    private fun serializeImportReport(report: ImportPipelineReport): String = buildString {
        append("{")
        append("\"combatMessages\":${report.combatMessagesCount},")
        append("\"monsterMessages\":${report.monsterMessagesCount},")
        append("\"spellMessages\":${report.spellMessagesCount},")
        append("\"itemMessages\":${report.itemMessagesCount},")
        append("\"systemMessages\":${report.systemMessagesCount},")
        append("\"castedSpells\":${report.castedSpellsCount},")
        append("\"abilities\":${report.abilitiesCount},")
        append("\"rooms\":${report.roomsCount},")
        append("\"roomExits\":${report.roomExitsCount},")
        append("\"roomPlacedItems\":${report.roomPlacedItemsCount},")
        append("\"shops\":${report.shopsCount},")
        append("\"shopItems\":${report.shopItemsCount},")
        append("\"textBlocks\":${report.textBlocksCount},")
        append("\"actions\":${report.actionsCount}")
        append("}")
    }

    private suspend fun authorizeRequest(call: ApplicationCall, endpoint: String): Boolean {
        val auth = sysopAuthorizationService ?: return true
        val token = extractAdminToken(call)
        return when (auth.authorizeAdminHttpRequest(token, endpoint)) {
            AdminHttpAuthOutcome.ALLOWED -> true
            AdminHttpAuthOutcome.MISSING_TOKEN -> {
                call.respondText(
                    """{"error":"Missing admin authorization token."}""",
                    ContentType.Application.Json,
                    HttpStatusCode.Unauthorized,
                )
                false
            }
            AdminHttpAuthOutcome.INVALID_TOKEN -> {
                call.respondText(
                    """{"error":"Invalid admin authorization token."}""",
                    ContentType.Application.Json,
                    HttpStatusCode.Forbidden,
                )
                false
            }
        }
    }

    private fun extractAdminToken(call: ApplicationCall): String? {
        val explicitHeader = call.request.headers[SYSOP_TOKEN_HEADER]?.trim()
        if (!explicitHeader.isNullOrEmpty()) return explicitHeader

        val authHeader = call.request.headers[HttpHeaders.Authorization]?.trim() ?: return null
        return if (authHeader.startsWith(BEARER_PREFIX, ignoreCase = true)) {
            authHeader.substring(BEARER_PREFIX.length).trim().takeIf { it.isNotEmpty() }
        } else {
            authHeader.takeIf { it.isNotEmpty() }
        }
    }

    private fun escapeJson(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")

    companion object {
        const val SYSOP_TOKEN_HEADER = "X-Sysop-Token"
        private const val BEARER_PREFIX = "Bearer "
    }
}
