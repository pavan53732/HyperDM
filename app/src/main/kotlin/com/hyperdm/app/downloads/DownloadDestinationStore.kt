package com.hyperdm.app.downloads

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's chosen publication destination: null for the default (MediaStore Downloads on
 * API 29+, app-private otherwise), or a persisted SAF tree URI.
 *
 * Only the URI string is stored; the grant itself lives in the system's persisted URI
 * permissions, so revocation is detected at publish time by [com.hyperdm.storage.media.SafTreeDestination].
 */
@Singleton
class DownloadDestinationStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _treeUri = MutableStateFlow(prefs.getString(KEY_TREE_URI, null))
    val treeUri: StateFlow<String?> = _treeUri.asStateFlow()

    fun current(): String? = _treeUri.value

    /** Records [uri] as the destination, or clears back to the default when null. */
    fun setTreeUri(uri: String?) {
        prefs.edit().putString(KEY_TREE_URI, uri).apply()
        _treeUri.value = uri
    }

    private companion object {
        const val PREFS_NAME = "download_destination"
        const val KEY_TREE_URI = "saf_tree_uri"
    }
}
