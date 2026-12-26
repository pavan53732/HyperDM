package com.hyperdm.core.network

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Download-layer accounting attached to a transfer call tree; stores no URLs or request data. */
interface NetworkByteObserver {
    suspend fun beforeNetworkRequest()

    /** Called immediately after socket bytes are read, before parsing or decryption. */
    suspend fun onNetworkBytesRead(count: Long)
}

class NetworkByteContext(
    val observer: NetworkByteObserver,
) : AbstractCoroutineContextElement(NetworkByteContext) {
    companion object Key : CoroutineContext.Key<NetworkByteContext>
}

internal suspend fun currentNetworkByteObserver(): NetworkByteObserver? =
    currentCoroutineContext()[NetworkByteContext]?.observer
