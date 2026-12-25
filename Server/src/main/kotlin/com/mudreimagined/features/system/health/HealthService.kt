package com.mudreimagined.features.system.health

import com.mudreimagined.protocol.PongPayload
import com.mudreimagined.protocol.pongPayload

data class HealthStatus(
    val status: String,
    val serverTimeEpochMs: Long,
)

interface HealthService {
    fun getStatus(): HealthStatus
    fun createPong(clientTimeEpochMs: Long): PongPayload
}

class DefaultHealthService : HealthService {
    override fun getStatus(): HealthStatus {
        return HealthStatus(
            status = "ok",
            serverTimeEpochMs = System.currentTimeMillis(),
        )
    }

    override fun createPong(clientTimeEpochMs: Long): PongPayload {
        return pongPayload {
            this.clientTimeEpochMs = clientTimeEpochMs
            serverTimeEpochMs = System.currentTimeMillis()
        }
    }
}
