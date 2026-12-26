package com.mudreimagined.features.almanac

import com.mudreimagined.protocol.AlmanacSearchRequest
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.route

/**
 * REST and WebSocket Protobuf transport layer for F-025 Content Almanac.
 *
 * Delegates all search, filter, sort, and pagination logic strictly to [AlmanacService].
 */
class AlmanacTransport(
    private val almanacService: AlmanacService,
    private val messageBus: MessageBus,
) {
    /**
     * Registers WebSocket Protobuf handlers on the [MessageBus].
     */
    fun registerHandlers() {
        messageBus.registerHandler(EVENT_ALMANAC_SEARCH) { context, envelope ->
            val request = AlmanacSearchRequest.parseFrom(envelope.payload)
            val result = almanacService.searchProto(request)
            context.reply(
                eventEnvelope {
                    type = EVENT_ALMANAC_SEARCH_RESULTS
                    payload = result.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = envelope.correlationId
                },
            )
        }
    }

    /**
     * Installs `/api/almanac/{items,rooms,monsters,spells}` HTTP REST endpoints on [routing].
     */
    fun installRoutes(routing: Routing) {
        routing.route(BASE_ROUTE) {
            get("/items") {
                val query = parseQuery(AlmanacCategory.ITEMS, call.request.queryParameters)
                val page = almanacService.searchItems(query)
                call.respondText(
                    serializePage(page) { serializeItem(it) },
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            get("/rooms") {
                val query = parseQuery(AlmanacCategory.ROOMS, call.request.queryParameters)
                val page = almanacService.searchRooms(query)
                call.respondText(
                    serializePage(page) { serializeRoom(it) },
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            get("/monsters") {
                val query = parseQuery(AlmanacCategory.MONSTERS, call.request.queryParameters)
                val page = almanacService.searchMonsters(query)
                call.respondText(
                    serializePage(page) { serializeMonster(it) },
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }

            get("/spells") {
                val query = parseQuery(AlmanacCategory.SPELLS, call.request.queryParameters)
                val page = almanacService.searchSpells(query)
                call.respondText(
                    serializePage(page) { serializeSpell(it) },
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }
        }
    }

    private fun parseQuery(category: AlmanacCategory, params: Parameters): AlmanacQuery = AlmanacQuery(
        category = category,
        query = params["q"] ?: params["query"] ?: "",
        filterType = params["type"] ?: params["filterType"] ?: params["biome"] ?: params["school"],
        sortBy = AlmanacSortField.parseOrDefault(params["sortBy"]),
        sortDir = SortDirection.parseOrDefault(params["sortDir"]),
        minLevel = params["minLevel"]?.toIntOrNull(),
        maxLevel = params["maxLevel"]?.toIntOrNull(),
        page = params["page"]?.toIntOrNull() ?: AlmanacQuery.DEFAULT_PAGE,
        pageSize = params["pageSize"]?.toIntOrNull() ?: AlmanacQuery.DEFAULT_PAGE_SIZE,
    )

    private fun <T> serializePage(page: AlmanacPage<T>, itemSerializer: (T) -> String): String = buildString {
        append("{")
        append("\"page\":${page.page},")
        append("\"pageSize\":${page.pageSize},")
        append("\"totalItems\":${page.totalItems},")
        append("\"totalPages\":${page.totalPages},")
        append("\"items\":[")
        page.items.forEachIndexed { idx, item ->
            if (idx > 0) append(",")
            append(itemSerializer(item))
        }
        append("]}")
    }

    private fun serializeItem(item: AlmanacItemSummary): String = buildString {
        append("{")
        append("\"id\":${item.id},")
        append("\"name\":${jsonString(item.name)},")
        append("\"description\":${jsonString(item.description)},")
        append("\"itemType\":${jsonString(item.itemType)},")
        append("\"wearSlot\":${jsonString(item.wearSlot)},")
        append("\"level\":${item.level},")
        append("\"weight\":${item.weight},")
        append("\"priceCopper\":${item.priceCopper},")
        append("\"minDamage\":${item.minDamage},")
        append("\"maxDamage\":${item.maxDamage},")
        append("\"armorClass\":${item.armorClass},")
        append("\"damageResist\":${item.damageResist},")
        append("\"strReq\":${item.strReq},")
        append("\"isRanged\":${item.isRanged},")
        append("\"isJunk\":${item.isJunk},")
        append("\"isLoyal\":${item.isLoyal}")
        append("}")
    }

    private fun serializeRoom(room: AlmanacRoomSummary): String = buildString {
        append("{")
        append("\"roomId\":${jsonString(room.roomId)},")
        append("\"mapNumber\":${room.mapNumber},")
        append("\"roomNumber\":${room.roomNumber},")
        append("\"name\":${jsonString(room.name)},")
        append("\"biome\":${jsonString(room.biome)},")
        append("\"light\":${room.light},")
        append("\"shopId\":${room.shopId},")
        append("\"npcId\":${room.npcId},")
        append("\"exitCount\":${room.exitCount},")
        append("\"monsterCount\":${room.monsterCount},")
        append("\"recommendedLevel\":${room.recommendedLevel}")
        append("}")
    }

    private fun serializeMonster(mob: AlmanacMonsterSummary): String = buildString {
        append("{")
        append("\"entityId\":${mob.entityId},")
        append("\"name\":${jsonString(mob.name)},")
        append("\"mobType\":${jsonString(mob.mobType)},")
        append("\"level\":${mob.level},")
        append("\"maxHp\":${mob.maxHp},")
        append("\"armorClass\":${mob.armorClass},")
        append("\"minDamage\":${mob.minDamage},")
        append("\"maxDamage\":${mob.maxDamage},")
        append("\"expReward\":${mob.expReward},")
        append("\"hostile\":${mob.hostile},")
        append("\"isBoss\":${mob.isBoss},")
        append("\"isElite\":${mob.isElite},")
        append("\"mapNumber\":${mob.mapNumber},")
        append("\"sampleRoomId\":${jsonString(mob.sampleRoomId)},")
        append("\"spawnRoomCount\":${mob.spawnRoomCount}")
        append("}")
    }

    private fun serializeSpell(spell: AlmanacSpellSummary): String = buildString {
        append("{")
        append("\"id\":${spell.id},")
        append("\"shortName\":${jsonString(spell.shortName)},")
        append("\"name\":${jsonString(spell.name)},")
        append("\"school\":${jsonString(spell.school)},")
        append("\"minLevel\":${spell.minLevel},")
        append("\"manaCost\":${spell.manaCost},")
        append("\"difficulty\":${spell.difficulty},")
        append("\"energyCost\":${spell.energyCost},")
        append("\"targetType\":${jsonString(spell.targetType)},")
        append("\"effectKind\":${jsonString(spell.effectKind)},")
        append("\"element\":${jsonString(spell.element)},")
        append("\"minBase\":${spell.minBase},")
        append("\"maxBase\":${spell.maxBase},")
        append("\"durationTicks\":${spell.durationTicks},")
        append("\"castMessage\":${jsonString(spell.castMessage)}")
        append("}")
    }

    private fun jsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    companion object {
        const val BASE_ROUTE = "/api/almanac"
        const val EVENT_ALMANAC_SEARCH = "almanac.search"
        const val EVENT_ALMANAC_SEARCH_RESULTS = "almanac.search_results"
    }
}
