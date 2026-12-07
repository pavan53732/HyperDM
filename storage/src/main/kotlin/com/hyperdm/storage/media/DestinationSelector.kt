package com.hyperdm.storage.media

/**
 * Destination selection rule, pure and JVM-testable.
 *
 * Captures the scoped-storage rules from the architecture:
 *  - API 29+ (Android 10+): MediaStore public collections are writable without permission,
 *    so the default is the Downloads collection; the user may instead pick a SAF folder.
 *  - API 26–28: there is no MediaStore.Downloads collection, so the default keeps finished
 *    files app-scoped until the user grants a SAF folder.
 *
 * Device-side wiring turns the [ResolvedDestination] into the matching adapter
 * ([MediaStoreDestination], [SafTreeDestination], or the legacy app-private publisher).
 */
object DestinationSelector {

    /** MediaStore collection the user can publish into. */
    enum class MediaStoreCollection { DOWNLOADS, VIDEOS }

    enum class UserDestinationChoice { DEFAULT_DOWNLOADS, USER_SELECTED_FOLDER }

    /** A user-granted SAF document tree. */
    data class SafGrant(val treeUri: String)

    sealed class ResolvedDestination {
        data class MediaStoreDownloads(val collection: MediaStoreCollection) : ResolvedDestination()
        data class SafTree(val treeUri: String) : ResolvedDestination()
        data object AppPrivate : ResolvedDestination()
    }

    /** API level at which MediaStore.Downloads exists (Android 10). */
    const val API_MEDIASTORE_DOWNLOADS = 29

    fun resolve(
        apiLevel: Int,
        choice: UserDestinationChoice,
        safGrant: SafGrant?,
    ): ResolvedDestination {
        if (choice == UserDestinationChoice.USER_SELECTED_FOLDER && safGrant != null) {
            return ResolvedDestination.SafTree(safGrant.treeUri)
        }
        return if (apiLevel >= API_MEDIASTORE_DOWNLOADS) {
            ResolvedDestination.MediaStoreDownloads(MediaStoreCollection.DOWNLOADS)
        } else {
            ResolvedDestination.AppPrivate
        }
    }

    /** True when the user should be shown the SAF folder picker before publishing. */
    fun shouldPromptForFolder(apiLevel: Int, choice: UserDestinationChoice, safGrant: SafGrant?): Boolean =
        choice == UserDestinationChoice.USER_SELECTED_FOLDER && safGrant == null

    /** True when [apiLevel] can use MediaStore public collections. */
    fun mediaStoreAvailable(apiLevel: Int): Boolean = apiLevel >= API_MEDIASTORE_DOWNLOADS
}
