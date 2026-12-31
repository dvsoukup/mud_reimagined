package com.mudreimagined.features.world.navigation

/**
 * Central policy determining which rooms are protected/safe rooms where combat cannot occur
 * and which players cannot enter while actively engaged in combat.
 *
 * Uses MajorMUD's `RoomAttributes.PROTECTED` (bit 0 of `content.rooms.attributes`),
 * matching `reference/mmudreborn_open`'s `RoomAttributes.Protected` and `RoomAccessGate`.
 */
object SafeRoomPolicy {

    /**
     * Returns `true` when [room] has the MajorMUD `Protected` attribute bit (`attributes & 1 != 0`).
     */
    fun isSafeRoom(room: RoomData?): Boolean = room?.isProtected == true

    /**
     * Convenience lookup resolving [roomId] through [worldRepository].
     */
    fun isSafeRoom(worldRepository: WorldRepository?, roomId: String): Boolean =
        isSafeRoom(worldRepository?.getRoom(roomId))
}
