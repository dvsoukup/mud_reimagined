package com.mudreimagined.features.realm

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * HTTP admin/ops transport layer for F-036 Realm Generation, F-041 Import Pipeline Validation,
 * and Live Content Updates. Delegates all business logic strictly to [RealmService].
 */
class RealmTransport(
    private val realmService: RealmService,
) {
    /**
     * Installs the `/api/admin/realm` endpoints on the Ktor [Routing] tree.
     */
    fun installRoutes(routing: Routing) {
        routing.route("/api/admin/realm") {
            get("/status") {
                val status = realmService.getRealmStatus()
                val json = buildString {
                    append("{")
                    append("\"accounts\":${status.accountsCount},")
                    append("\"players\":${status.playersCount},")
                    append("\"stateRooms\":${status.stateRoomsCount},")
                    append("\"stateMobs\":${status.stateMobsCount},")
                    append("\"stateItems\":${status.stateItemsCount},")
                    append("\"stateShops\":${status.stateShopsCount},")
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
                val report = realmService.validateImportSchema()
                call.respondText(
                    serializeValidationReport(report),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            post("/import-content") {
                val report = realmService.runImportToContent()
                call.respondText(
                    serializeImportReport(report),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            post("/generate") {
                val runImport = call.request.queryParameters["runImport"]?.toBooleanStrictOrNull() ?: false
                val resetPlayers = call.request.queryParameters["resetPlayers"]?.toBooleanStrictOrNull() ?: true
                val report = realmService.generateFreshRealm(
                    RealmGenerationOptions(
                        runImportPipeline = runImport,
                        resetPlayersToSpawn = resetPlayers,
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
                    append("\"hydratedMobs\":${report.hydratedMobs},")
                    append("\"hydratedMobCurrencies\":${report.hydratedMobCurrencies},")
                    append("\"hydratedGroundItems\":${report.hydratedGroundItems}")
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
                val report = realmService.applyLiveContentUpdate()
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

    private fun escapeJson(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
}
