package com.mudreimagined.features.authentication

import com.mudreimagined.features.character.CharacterAppearance
import com.mudreimagined.features.character.CharacterCatalogRepository
import com.mudreimagined.features.character.CharacterService
import com.mudreimagined.features.character.PlayerCharacter
import com.mudreimagined.features.character.PrimaryStats
import com.mudreimagined.features.character.RealmLogoutService
import com.mudreimagined.features.realm.RealmCatalogRepository
import com.mudreimagined.protocol.AuthLoginRequest
import com.mudreimagined.protocol.AuthLoginResponse
import com.mudreimagined.protocol.AuthRegisterRequest
import com.mudreimagined.protocol.SelectCharacterRequest
import com.mudreimagined.protocol.accountCharacterSummaryProto
import com.mudreimagined.protocol.authLoginResponse
import com.mudreimagined.protocol.characterCreationCatalogResponse
import com.mudreimagined.protocol.classCatalogEntryProto
import com.mudreimagined.protocol.eventEnvelope
import com.mudreimagined.protocol.primaryStatsProto
import com.mudreimagined.protocol.raceCatalogEntryProto
import com.mudreimagined.protocol.realmCatalogEntryProto
import com.mudreimagined.shared.bus.MessageBus
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * HTTP REST and WebSocket transport layer for F-004 Account Registration & Login
 * and F-005 Character Creation & Selection.
 *
 * Delegates all business rules strictly to [AccountService], [QrLoginService], and [CharacterService].
 */
class AuthenticationTransport(
    private val accountService: AccountService,
    private val qrLoginService: QrLoginService,
    private val characterService: CharacterService,
    private val characterCatalog: CharacterCatalogRepository,
    private val messageBus: MessageBus,
    private val realmCatalog: RealmCatalogRepository? = null,
    private val devAutoLoginEmail: String? = null,
    private val realmLogoutService: RealmLogoutService? = null,
) {
    private val socketToAccountSession = ConcurrentHashMap<String, AccountSession>()

    /**
     * Optional hook invoked when a player seamlessly reconnects to an already-live character in the realm
     * (e.g., after closing the client without logging out / linkdead).
     */
    @Volatile
    var onCharacterReconnected: (suspend (oldSessionId: String, newSessionId: String, player: PlayerCharacter) -> Unit)? = null

    /**
     * Registers WebSocket message bus handlers for `auth.register`, `auth.login`,
     * `auth.select_character`, and `auth.catalog`.
     */
    fun registerHandlers() {
        messageBus.registerHandler(EVENT_AUTH_REGISTER) { ctx, env ->
            val req = AuthRegisterRequest.parseFrom(env.payload)
            if (req.phoneNumber.isBlank()) {
                val err = authLoginResponse {
                    success = false
                    errorMessage = "A valid phone number is required for 2FA registration."
                }
                ctx.reply(
                    eventEnvelope {
                        type = EVENT_AUTH_REGISTER_RESPONSE
                        payload = err.toByteString()
                        timestampEpochMs = System.currentTimeMillis()
                        correlationId = env.correlationId
                        scope = "session:${ctx.sessionId}"
                    },
                )
                return@registerHandler
            }
            val result = accountService.registerAccount(
                email = req.email,
                password = req.password,
                displayName = req.displayName.takeIf { it.isNotBlank() },
                phoneNumber = req.phoneNumber.takeIf { it.isNotBlank() },
            )
            val response = result.fold(
                onSuccess = { account ->
                    val loginResult = accountService.login(req.email, req.password)
                    loginResult.fold(
                        onSuccess = { session ->
                            socketToAccountSession[ctx.sessionId] = session
                            authLoginResponse {
                                success = true
                                accountId = account.id.toString()
                                sessionToken = session.sessionToken
                                totpEnabled = account.totpEnabled
                            }
                        },
                        onFailure = { loginErr ->
                            if (loginErr is PhoneTwoFactorRequiredException) {
                                authLoginResponse {
                                    success = false
                                    accountId = account.id.toString()
                                    phone2FaRequired = true
                                    maskedPhone = loginErr.maskedPhone
                                    devCodeHint = loginErr.devCodeHint.orEmpty()
                                    errorMessage = loginErr.message ?: "Phone verification code required."
                                }
                            } else {
                                authLoginResponse {
                                    success = true
                                    accountId = account.id.toString()
                                    totpEnabled = account.totpEnabled
                                }
                            }
                        },
                    )
                },
                onFailure = { error ->
                    authLoginResponse {
                        success = false
                        errorMessage = error.message ?: "Registration failed."
                    }
                },
            )
            ctx.reply(
                eventEnvelope {
                    type = EVENT_AUTH_REGISTER_RESPONSE
                    payload = response.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = env.correlationId
                    scope = "session:${ctx.sessionId}"
                },
            )
        }

        messageBus.registerHandler(EVENT_AUTH_LOGIN) { ctx, env ->
            val req = AuthLoginRequest.parseFrom(env.payload)
            val result = accountService.login(
                email = req.email,
                password = req.password,
                totpCode = req.totpCode.takeIf { it.isNotBlank() },
                phoneCode = req.phoneCode.takeIf { it.isNotBlank() },
            )
            val response = result.fold(
                onSuccess = { session ->
                    socketToAccountSession[ctx.sessionId] = session
                    val chars = accountService.listCharacters(session.accountId)
                    authLoginResponse {
                        success = true
                        sessionToken = session.sessionToken
                        accountId = session.accountId.toString()
                        characters.addAll(
                            chars.map { c ->
                                accountCharacterSummaryProto {
                                    playerId = c.playerId.toString()
                                    fullName = c.fullName
                                    raceId = c.raceId
                                    classId = c.classId
                                    level = c.level
                                    mapId = c.mapId
                                    roomId = c.roomId
                                    realmId = c.realmId
                                    realmName = c.realmName
                                }
                            },
                        )
                    }
                },
                onFailure = { error ->
                    val message = error.message ?: "Login failed."
                    authLoginResponse {
                        success = false
                        errorMessage = message
                        totpRequired = message == DefaultAccountService.TOTP_REQUIRED_MESSAGE
                        if (error is PhoneTwoFactorRequiredException) {
                            phone2FaRequired = true
                            maskedPhone = error.maskedPhone
                            devCodeHint = error.devCodeHint.orEmpty()
                        }
                    }
                },
            )
            ctx.reply(
                eventEnvelope {
                    type = EVENT_AUTH_LOGIN_RESPONSE
                    payload = response.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = env.correlationId
                    scope = "session:${ctx.sessionId}"
                },
            )
        }

        messageBus.registerHandler(EVENT_AUTH_RESUME_SESSION) { ctx, env ->
            val req = AuthLoginResponse.parseFrom(env.payload)
            val result = accountService.createChildSession(req.sessionToken)
            val response = result.fold(
                onSuccess = { session ->
                    socketToAccountSession[ctx.sessionId] = session
                    val chars = accountService.listCharacters(session.accountId)
                    authLoginResponse {
                        success = true
                        sessionToken = session.sessionToken
                        accountId = session.accountId.toString()
                        characters.addAll(
                            chars.map { c ->
                                accountCharacterSummaryProto {
                                    playerId = c.playerId.toString()
                                    fullName = c.fullName
                                    raceId = c.raceId
                                    classId = c.classId
                                    level = c.level
                                    mapId = c.mapId
                                    roomId = c.roomId
                                    realmId = c.realmId
                                    realmName = c.realmName
                                }
                            },
                        )
                    }
                },
                onFailure = { error ->
                    authLoginResponse {
                        success = false
                        errorMessage = error.message ?: "Failed to resume account session."
                    }
                },
            )
            ctx.reply(
                eventEnvelope {
                    type = EVENT_AUTH_LOGIN_RESPONSE
                    payload = response.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = env.correlationId
                    scope = "session:${ctx.sessionId}"
                },
            )
        }

        messageBus.registerHandler(EVENT_AUTH_DEV_LOGIN) { ctx, env ->
            val configuredEmail = devAutoLoginEmail?.trim()?.takeIf { it.isNotEmpty() } ?: return@registerHandler
            val result = accountService.devLogin(configuredEmail)
            val response = result.fold(
                onSuccess = { session ->
                    socketToAccountSession[ctx.sessionId] = session
                    val chars = accountService.listCharacters(session.accountId)
                    authLoginResponse {
                        success = true
                        sessionToken = session.sessionToken
                        accountId = session.accountId.toString()
                        characters.addAll(
                            chars.map { c ->
                                accountCharacterSummaryProto {
                                    playerId = c.playerId.toString()
                                    fullName = c.fullName
                                    raceId = c.raceId
                                    classId = c.classId
                                    level = c.level
                                    mapId = c.mapId
                                    roomId = c.roomId
                                    realmId = c.realmId
                                    realmName = c.realmName
                                }
                            },
                        )
                    }
                },
                onFailure = { error ->
                    authLoginResponse {
                        success = false
                        errorMessage = error.message ?: "Dev auto-login failed."
                    }
                },
            )
            ctx.reply(
                eventEnvelope {
                    type = EVENT_AUTH_LOGIN_RESPONSE
                    payload = response.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = env.correlationId
                    scope = "session:${ctx.sessionId}"
                },
            )
        }

        messageBus.registerHandler(EVENT_AUTH_SELECT_CHARACTER) { ctx, env ->
            val req = SelectCharacterRequest.parseFrom(env.payload)
            val boundSession = socketToAccountSession[ctx.sessionId]

            val customStats = if (req.hasCustomStats()) {
                PrimaryStats(
                    strength = req.customStats.strength,
                    intellect = req.customStats.intellect,
                    willpower = req.customStats.willpower,
                    agility = req.customStats.agility,
                    health = req.customStats.health,
                    charm = req.customStats.charm,
                )
            } else {
                null
            }

            val appearance = if (req.hasAppearance()) {
                CharacterAppearance(
                    gender = req.appearance.gender.ifBlank { CharacterAppearance.DEFAULT_GENDER },
                    hairStyle = req.appearance.hairStyle.ifBlank { CharacterAppearance.DEFAULT_HAIR_STYLE },
                    hairColor = req.appearance.hairColor.ifBlank { CharacterAppearance.DEFAULT_HAIR_COLOR },
                    eyeColor = req.appearance.eyeColor.ifBlank { CharacterAppearance.DEFAULT_EYE_COLOR },
                    skinTone = req.appearance.skinTone.ifBlank { CharacterAppearance.DEFAULT_SKIN_TONE },
                    build = req.appearance.build.ifBlank { CharacterAppearance.DEFAULT_BUILD },
                )
            } else {
                CharacterAppearance()
            }

            var reconnectedFromSessionId: String? = null
            val existingUuid = req.existingPlayerId.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            val selectedResult = if (req.existingPlayerId.isNotBlank()) {
                if (existingUuid == null) {
                    Result.failure(IllegalArgumentException("Invalid character UUID: '${req.existingPlayerId}'."))
                } else if (boundSession == null) {
                    Result.failure(IllegalStateException("You must sign in before selecting an existing character."))
                } else {
                    val liveChar = characterService.findByPersistedPlayerId(existingUuid)
                    if (liveChar != null && liveChar.accountId == boundSession.accountId) {
                        val oldSessionId = liveChar.sessionId
                        reconnectedFromSessionId = oldSessionId
                        val rebound = if (oldSessionId != ctx.sessionId) {
                            socketToAccountSession.remove(oldSessionId)
                            characterService.rebindSession(oldSessionId, ctx.sessionId) ?: liveChar
                        } else {
                            liveChar.isLinkdead = false
                            liveChar.linkdeadSinceEpochMs = 0L
                            liveChar
                        }
                        Result.success(rebound)
                    } else {
                        characterService.loadExistingCharacter(
                            sessionId = ctx.sessionId,
                            accountId = boundSession.accountId,
                            playerId = existingUuid,
                        )
                    }
                }
            } else {
                val targetRealmId = if (req.realmId > 0) {
                    req.realmId
                } else {
                    RealmCatalogRepository.REALM_ID_SILVERMERE
                }
                runCatching {
                    characterService.createOrReroll(
                        sessionId = ctx.sessionId,
                        name = req.name,
                        raceId = req.raceId,
                        classId = req.classId,
                        lawful = req.lawful,
                        customStats = customStats,
                        appearance = appearance,
                        accountId = boundSession?.accountId,
                        firstName = req.firstName.takeIf { it.isNotBlank() },
                        lastName = req.lastName.takeIf { it.isNotBlank() },
                        realmId = targetRealmId,
                    )
                }
            }

            selectedResult.fold(
                onSuccess = { selected ->
                    if (boundSession != null && selected.persistedPlayerId != null) {
                        val enterResult = accountService.enterRealm(
                            sessionToken = boundSession.sessionToken,
                            accountId = boundSession.accountId,
                            playerId = selected.persistedPlayerId!!,
                        )
                        if (enterResult.isFailure) {
                            val errResp = authLoginResponse {
                                success = false
                                errorMessage = enterResult.exceptionOrNull()?.message
                                    ?: "Another character on this account is already logged into the realm."
                            }
                            ctx.reply(
                                eventEnvelope {
                                    type = EVENT_AUTH_ERROR
                                    payload = errResp.toByteString()
                                    timestampEpochMs = System.currentTimeMillis()
                                    correlationId = env.correlationId
                                    scope = "session:${ctx.sessionId}"
                                },
                            )
                            return@registerHandler
                        }
                    }
                    reconnectedFromSessionId?.let { oldSessionId ->
                        onCharacterReconnected?.invoke(oldSessionId, ctx.sessionId, selected)
                    }
                    characterService.publishState(selected)
                },
                onFailure = { error ->
                    val errorResponse = authLoginResponse {
                        success = false
                        errorMessage = error.message ?: "Character selection failed."
                    }
                    ctx.reply(
                        eventEnvelope {
                            type = EVENT_AUTH_ERROR
                            payload = errorResponse.toByteString()
                            timestampEpochMs = System.currentTimeMillis()
                            correlationId = env.correlationId
                            scope = "session:${ctx.sessionId}"
                        },
                    )
                },
            )
        }

        messageBus.registerHandler(EVENT_AUTH_LEAVE_REALM) { ctx, env ->
            val player = characterService.getCharacter(ctx.sessionId)
            if (player != null && realmLogoutService != null) {
                // Initiate the 10-second kneel-to-exit countdown (enforcing the 30-second combat cooldown).
                // EVENT_AUTH_LEAVE_REALM_RESPONSE is emitted once the 10-second countdown completes.
                realmLogoutService.requestLogout(player)
                return@registerHandler
            }
            completeLogoutForSession(ctx.sessionId, correlationId = env.correlationId)
        }

        messageBus.registerHandler(EVENT_AUTH_CATALOG) { ctx, env ->
            val catalogProto = characterCreationCatalogResponse {
                races.addAll(
                    characterCatalog.allRaces().map { race ->
                        raceCatalogEntryProto {
                            id = race.id
                            name = race.name
                            minStats = primaryStatsProto {
                                strength = race.minStats.strength
                                intellect = race.minStats.intellect
                                willpower = race.minStats.willpower
                                agility = race.minStats.agility
                                health = race.minStats.health
                                charm = race.minStats.charm
                            }
                            maxStats = primaryStatsProto {
                                strength = race.maxStats.strength
                                intellect = race.maxStats.intellect
                                willpower = race.maxStats.willpower
                                agility = race.maxStats.agility
                                health = race.maxStats.health
                                charm = race.maxStats.charm
                            }
                            hpPerLevel = race.hpPerLevel
                            expTablePercent = race.expTablePercent
                            baseCp = race.baseCp
                            hasRaceStealth = race.hasRaceStealth
                            naturalAc = race.naturalAc
                            nightVision = race.nightVision
                        }
                    },
                )
                classes.addAll(
                    characterCatalog.allClasses().map { cls ->
                        classCatalogEntryProto {
                            id = cls.id
                            name = cls.name
                            minHits = cls.minHits
                            hitDelta = cls.hitDelta
                            expTablePercent = cls.expTablePercent
                            magerySchool = cls.magerySchool.name
                            mageryLevel = cls.mageryLevel
                            combatLevel = cls.combatLevel
                            hasClassStealth = cls.hasClassStealth
                            isMartialArtist = cls.isMartialArtist
                        }
                    },
                )
                val availableRealms = realmCatalog?.allRealms() ?: RealmCatalogRepository.INITIAL_REALMS
                realms.addAll(
                    availableRealms.map { realm ->
                        realmCatalogEntryProto {
                            id = realm.id
                            slug = realm.slug
                            name = realm.name
                            purpose = realm.purpose
                            description = realm.description
                            pvpMode = realm.ruleset.pvpMode.name
                            pvpLevelGap = realm.ruleset.pvpLevelGap
                            chatCensored = realm.ruleset.chatCensored
                            corpseRobbingEnabled = realm.ruleset.corpseRobbingEnabled
                            canBuyLives = realm.ruleset.canBuyLives
                            maxLives = realm.ruleset.maxLives
                        }
                    },
                )
            }
            ctx.reply(
                eventEnvelope {
                    type = EVENT_AUTH_CATALOG_RESPONSE
                    payload = catalogProto.toByteString()
                    timestampEpochMs = System.currentTimeMillis()
                    correlationId = env.correlationId
                    scope = "session:${ctx.sessionId}"
                },
            )
        }
    }

    /**
     * Completes a validated realm exit for [socketSessionId]: removes the character from live play,
     * releases the account's active realm character lock, and emits `auth.leave_realm_response`
     * with the refreshed character roster so the client transitions cleanly to Character Select.
     */
    suspend fun completeLogoutForSession(socketSessionId: String, correlationId: String = "") {
        characterService.removeSession(socketSessionId)
        val boundSession = socketToAccountSession[socketSessionId]
        val response = if (boundSession != null) {
            accountService.leaveRealm(boundSession.sessionToken)
            val chars = accountService.listCharacters(boundSession.accountId)
            authLoginResponse {
                success = true
                sessionToken = boundSession.sessionToken
                accountId = boundSession.accountId.toString()
                characters.addAll(
                    chars.map { c ->
                        accountCharacterSummaryProto {
                            playerId = c.playerId.toString()
                            fullName = c.fullName
                            raceId = c.raceId
                            classId = c.classId
                            level = c.level
                            mapId = c.mapId
                            roomId = c.roomId
                            realmId = c.realmId
                            realmName = c.realmName
                        }
                    },
                )
            }
        } else {
            authLoginResponse {
                success = true
            }
        }
        messageBus.publish(
            eventEnvelope {
                type = EVENT_AUTH_LEAVE_REALM_RESPONSE
                payload = response.toByteString()
                timestampEpochMs = System.currentTimeMillis()
                this.correlationId = correlationId
                scope = "session:$socketSessionId"
            },
        )
    }

    /**
     * Detaches the WebSocket mapping without releasing the DB realm character lock, used when a
     * client closes abruptly so the character stays live/linkdead in the realm until re-login or death.
     */
    fun detachSocketOnly(socketSessionId: String) {
        socketToAccountSession.remove(socketSessionId)
    }

    /**
     * Releases any bound account realm session when a WebSocket disconnects without a live persisted character.
     */
    fun clearSocketSession(socketSessionId: String) {
        socketToAccountSession.remove(socketSessionId)?.let { session ->
            accountService.leaveRealm(session.sessionToken)
        }
    }

    /**
     * Installs `/api/auth` REST endpoints onto the Ktor [Routing] tree.
     */
    fun installRoutes(routing: Routing) {
        routing.route("/api/auth") {
            post("/register") {
                val fields = parseFlatJsonObject(call.receiveText())
                val email = fields["email"].orEmpty()
                val password = fields["password"].orEmpty()
                val displayName = fields["displayName"]?.takeIf { it.isNotBlank() }
                val phoneNumber = fields["phoneNumber"]?.takeIf { it.isNotBlank() }

                accountService.registerAccount(email, password, displayName, phoneNumber).fold(
                    onSuccess = { account ->
                        val json = buildString {
                            append("{")
                            append("\"id\":\"${escapeJson(account.id.toString())}\",")
                            append("\"email\":\"${escapeJson(account.email)}\",")
                            append("\"displayName\":\"${escapeJson(account.displayName)}\",")
                            append("\"status\":\"${escapeJson(account.status)}\"")
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.Created)
                    },
                    onFailure = { error ->
                        val status = if (error is IllegalStateException) {
                            HttpStatusCode.Conflict
                        } else {
                            HttpStatusCode.BadRequest
                        }
                        call.respondJsonError(status, error.message ?: "Registration failed.")
                    },
                )
            }

            post("/login") {
                val fields = parseFlatJsonObject(call.receiveText())
                val email = fields["email"].orEmpty()
                val password = fields["password"].orEmpty()
                val totpCode = fields["totpCode"]?.takeIf { it.isNotBlank() }
                val phoneCode = fields["phoneCode"]?.takeIf { it.isNotBlank() }
                val ip = call.request.headers[HEADER_FORWARDED_FOR] ?: DEFAULT_CLIENT_IP

                accountService.login(email, password, totpCode, ip, phoneCode).fold(
                    onSuccess = { session ->
                        val json = buildString {
                            append("{")
                            append("\"sessionToken\":\"${escapeJson(session.sessionToken)}\",")
                            append("\"accountId\":\"${escapeJson(session.accountId.toString())}\"")
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        val message = error.message ?: "Authentication failed."
                        val status = when {
                            message == DefaultAccountService.TOTP_REQUIRED_MESSAGE -> HttpStatusCode.Forbidden
                            error is IllegalStateException -> HttpStatusCode.Forbidden
                            else -> HttpStatusCode.Unauthorized
                        }
                        call.respondJsonError(status, message)
                    },
                )
            }

            post("/2fa/setup") {
                val fields = parseFlatJsonObject(call.receiveText())
                val session = call.resolveSession(fields)
                if (session == null) {
                    call.respondJsonError(HttpStatusCode.Unauthorized, "Valid session token required.")
                    return@post
                }
                accountService.enableTwoFactor(session.accountId).fold(
                    onSuccess = { setup ->
                        val json = buildString {
                            append("{")
                            append("\"secret\":\"${escapeJson(setup.secret)}\",")
                            append("\"provisioningUri\":\"${escapeJson(setup.provisioningUri)}\"")
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        call.respondJsonError(HttpStatusCode.BadRequest, error.message ?: "2FA setup failed.")
                    },
                )
            }

            post("/2fa/verify") {
                val fields = parseFlatJsonObject(call.receiveText())
                val session = call.resolveSession(fields)
                if (session == null) {
                    call.respondJsonError(HttpStatusCode.Unauthorized, "Valid session token required.")
                    return@post
                }
                val code = fields["code"].orEmpty()
                accountService.verifyAndActivateTwoFactor(session.accountId, code).fold(
                    onSuccess = {
                        call.respondText("{\"totpEnabled\":true}", ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        call.respondJsonError(HttpStatusCode.BadRequest, error.message ?: "2FA verification failed.")
                    },
                )
            }

            post("/qr/create") {
                val challenge = qrLoginService.createQrChallenge()
                val json = buildString {
                    append("{")
                    append("\"token\":\"${escapeJson(challenge.token)}\",")
                    append("\"status\":\"${challenge.status.name}\",")
                    append("\"expiresAt\":\"${escapeJson(challenge.expiresAt.toString())}\"")
                    append("}")
                }
                call.respondText(json, ContentType.Application.Json, HttpStatusCode.Created)
            }

            post("/qr/approve") {
                val fields = parseFlatJsonObject(call.receiveText())
                val session = call.resolveSession(fields)
                if (session == null) {
                    call.respondJsonError(HttpStatusCode.Unauthorized, "Valid mobile session token required.")
                    return@post
                }
                val challengeToken = fields["token"].orEmpty()
                val ip = call.request.headers[HEADER_FORWARDED_FOR] ?: DEFAULT_CLIENT_IP
                qrLoginService.approveQrChallenge(challengeToken, session.accountId, ip).fold(
                    onSuccess = { approved ->
                        val json = buildString {
                            append("{")
                            append("\"token\":\"${escapeJson(approved.token)}\",")
                            append("\"status\":\"${approved.status.name}\"")
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        call.respondJsonError(HttpStatusCode.BadRequest, error.message ?: "QR approval failed.")
                    },
                )
            }

            get("/qr/status") {
                val challengeToken = call.request.queryParameters["token"].orEmpty()
                qrLoginService.pollQrChallenge(challengeToken).fold(
                    onSuccess = { challenge ->
                        val json = buildString {
                            append("{")
                            append("\"token\":\"${escapeJson(challenge.token)}\",")
                            append("\"status\":\"${challenge.status.name}\",")
                            append("\"expiresAt\":\"${escapeJson(challenge.expiresAt.toString())}\"")
                            challenge.session?.let { s ->
                                append(",\"sessionToken\":\"${escapeJson(s.sessionToken)}\"")
                                append(",\"accountId\":\"${escapeJson(s.accountId.toString())}\"")
                            }
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        call.respondJsonError(HttpStatusCode.NotFound, error.message ?: "QR challenge not found.")
                    },
                )
            }

            get("/characters") {
                val session = call.resolveSession(emptyMap())
                if (session == null) {
                    call.respondJsonError(HttpStatusCode.Unauthorized, "Valid session token required.")
                    return@get
                }
                val chars = accountService.listCharacters(session.accountId)
                val json = buildString {
                    append("{\"maxCharacters\":${AccountService.MAX_CHARACTERS_PER_ACCOUNT},\"characters\":[")
                    chars.forEachIndexed { idx, c ->
                        if (idx > 0) append(",")
                        append("{")
                        append("\"playerId\":\"${escapeJson(c.playerId.toString())}\",")
                        append("\"fullName\":\"${escapeJson(c.fullName)}\",")
                        append("\"raceId\":${c.raceId},")
                        append("\"classId\":${c.classId},")
                        append("\"level\":${c.level},")
                        append("\"mapId\":${c.mapId},")
                        append("\"roomId\":${c.roomId},")
                        append("\"realmId\":${c.realmId},")
                        append("\"realmName\":\"${escapeJson(c.realmName)}\"")
                        append("}")
                    }
                    append("]}")
                }
                call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
            }

            post("/enter-realm") {
                val fields = parseFlatJsonObject(call.receiveText())
                val session = call.resolveSession(fields)
                if (session == null) {
                    call.respondJsonError(HttpStatusCode.Unauthorized, "Valid session token required.")
                    return@post
                }
                val playerId = fields["playerId"]?.trim()?.let { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }
                if (playerId == null) {
                    call.respondJsonError(HttpStatusCode.BadRequest, "Valid UUID playerId is required.")
                    return@post
                }
                accountService.enterRealm(session.sessionToken, session.accountId, playerId).fold(
                    onSuccess = { updated ->
                        val json = buildString {
                            append("{")
                            append("\"sessionToken\":\"${escapeJson(updated.sessionToken)}\",")
                            append("\"accountId\":\"${escapeJson(updated.accountId.toString())}\",")
                            append("\"playerId\":${updated.playerId?.let { "\"${escapeJson(it.toString())}\"" } ?: "null"}")
                            append("}")
                        }
                        call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                    },
                    onFailure = { error ->
                        val status = if (error is IllegalStateException) {
                            HttpStatusCode.Conflict
                        } else {
                            HttpStatusCode.BadRequest
                        }
                        call.respondJsonError(status, error.message ?: "Unable to enter realm.")
                    },
                )
            }
        }
    }

    /**
     * Resolves an active [AccountSession] from the `Authorization: Bearer`, `X-Session-Token` header,
     * query parameter, or JSON body `sessionToken`.
     */
    private fun ApplicationCall.resolveSession(bodyFields: Map<String, String>): AccountSession? {
        val bearer = request.headers[HttpHeaders.Authorization]
            ?.takeIf { it.startsWith(BEARER_PREFIX, ignoreCase = true) }
            ?.substring(BEARER_PREFIX.length)
            ?.trim()
        val token = bearer
            ?: request.headers[HEADER_SESSION_TOKEN]?.trim()
            ?: request.queryParameters["sessionToken"]?.trim()
            ?: bodyFields["sessionToken"]?.trim()
            ?: return null
        if (token.isEmpty()) return null
        val session = accountService.findSession(token) ?: return null
        return session.takeIf { it.disconnectedAt == null }
    }

    private suspend fun ApplicationCall.respondJsonError(status: HttpStatusCode, message: String) {
        respondText(
            "{\"error\":\"${escapeJson(message)}\"}",
            ContentType.Application.Json,
            status,
        )
    }

    /**
     * Extracts flat string/numeric key-value pairs from a JSON object body without requiring external JSON libraries.
     */
    private fun parseFlatJsonObject(rawBody: String): Map<String, String> {
        if (rawBody.isBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (match in JSON_FIELD_REGEX.findAll(rawBody)) {
            val key = match.groupValues[1]
            val stringVal = match.groupValues[2]
            val literalVal = match.groupValues[3]
            result[key] = if (match.groups[2] != null) {
                stringVal.replace("\\\"", "\"").replace("\\\\", "\\")
            } else {
                literalVal.trim()
            }
        }
        return result
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")

    companion object {
        const val EVENT_AUTH_REGISTER = "auth.register"
        const val EVENT_AUTH_REGISTER_RESPONSE = "auth.register_response"
        const val EVENT_AUTH_LOGIN = "auth.login"
        const val EVENT_AUTH_RESUME_SESSION = "auth.resume_session"
        const val EVENT_AUTH_DEV_LOGIN = "auth.dev_login"
        const val EVENT_AUTH_LOGIN_RESPONSE = "auth.login_response"
        const val EVENT_AUTH_SELECT_CHARACTER = "auth.select_character"
        const val EVENT_AUTH_LEAVE_REALM = "auth.leave_realm"
        const val EVENT_AUTH_LEAVE_REALM_RESPONSE = "auth.leave_realm_response"
        const val EVENT_AUTH_CATALOG = "auth.catalog"
        const val EVENT_AUTH_CATALOG_RESPONSE = "auth.catalog_response"
        const val EVENT_AUTH_ERROR = "auth.error"

        private const val HEADER_SESSION_TOKEN = "X-Session-Token"
        private const val HEADER_FORWARDED_FOR = "X-Forwarded-For"
        private const val BEARER_PREFIX = "Bearer "
        private const val DEFAULT_CLIENT_IP = "127.0.0.1"

        private val JSON_FIELD_REGEX = Regex(
            "\"([^\"]+)\"\\s*:\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|([^,}\\s]+))",
        )
    }
}
