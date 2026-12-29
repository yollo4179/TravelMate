package com.ssafy.travelmate.util.events

import com.ssafy.travelmate.base.SessionExpiry
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

object GlobalEventBus {
    private val expiryEvents = Channel<SessionExpiry>(Channel.BUFFERED)
    val sessionExpiredEvent = expiryEvents.receiveAsFlow()

    fun emitSessionExpired(reason: SessionExpiry) {
        expiryEvents.trySend(reason)
    }
}
