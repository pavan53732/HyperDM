package com.hyperdm.downloads.transport

import kotlinx.coroutines.flow.Flow

/** Explicit opt-in for routing new eligible files. Only the boolean is persisted by an adapter. */
interface SystemDownloaderPreferences {
    val enabled: Flow<Boolean>
    suspend fun setEnabled(enabled: Boolean): Boolean
}
