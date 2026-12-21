package com.hyperdm.app.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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
 * permissions, so revocation is detected by [clearIfPermissionRevoked] when the downloads
 * screen opens and, as a last line of defense, at publish time by
 * [com.hyperdm.storage.media.SafTreeDestination].
 */
@Singleton
class DownloadDestinationStore @Inject constructor(@ApplicationContext private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _treeUri = MutableStateFlow(prefs.getString(KEY_TREE_URI, null))
    val treeUri: StateFlow<String?> = _treeUri.asStateFlow()

    fun current(): String? = _treeUri.value

    /** Records [uri] as the destination, or clears back to the default when null. */
    fun setTreeUri(uri: String?) {
        prefs.edit().putString(KEY_TREE_URI, uri).apply()
        _treeUri.value = uri
    }

    /**
     * True when [uri] still holds a persisted read+write grant, the same check
     * [com.hyperdm.storage.media.SafTreeDestination.hasPermission] makes before publishing.
     * The grant lives in the system's persisted URI permissions and can be revoked by the
     * user (or the provider) at any time.
     */
    fun hasPersistedPermission(uri: String): Boolean {
        val tree = Uri.parse(uri)
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        }
    }

    /**
     * Drops a saved destination whose SAF grant no longer exists, so later downloads fall
     * back to the default MediaStore destination instead of failing into a dead folder.
     *
     * Returns true when a saved destination was cleared because its grant was revoked.
     */
    fun clearIfPermissionRevoked(): Boolean {
        val saved = _treeUri.value ?: return false
        if (hasPersistedPermission(saved)) return false
        setTreeUri(null)
        return true
    }

    /**
     * True when [uri] still holds a write grant and its tree document resolves.
     *
     * [hasPersistedPermission] alone is not enough: a provider can lose the folder (deleted,
     * or an unmounted card) while the persisted grant remains, and publication then fails.
     * Resolving the tree document is a read-only check, so this never creates anything.
     */
    fun isWritable(uri: String): Boolean {
        if (!hasPersistedPermission(uri)) return false
        val tree = Uri.parse(uri)
        val parent = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(
                tree,
                DocumentsContract.getTreeDocumentId(tree),
            )
        }.getOrNull() ?: return false
        return runCatching {
            context.contentResolver.query(
                parent,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null,
            )?.use { it.moveToFirst() } == true
        }.getOrDefault(false)
    }

    private companion object {
        const val PREFS_NAME = "download_destination"
        const val KEY_TREE_URI = "saf_tree_uri"
    }
}

/** A fixable problem with the chosen download destination, shown as a warning bar. */
enum class DestinationIssue {
    /** The saved SAF folder lost its persisted grant; the default destination is in use. */
    ACCESS_REVOKED,

    /** The saved folder still has a grant but cannot be resolved (deleted or unavailable). */
    NOT_WRITABLE,
}
