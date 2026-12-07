package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import com.hyperdm.storage.media.DestinationSelector.MediaStoreCollection
import com.hyperdm.storage.media.DestinationSelector.ResolvedDestination
import com.hyperdm.storage.media.DestinationSelector.SafGrant
import com.hyperdm.storage.media.DestinationSelector.UserDestinationChoice
import org.junit.Test

class DestinationSelectorTest {

    private val safUri = "content://com.android.externalstorage.documents/tree/primary%3ADownloads"

    @Test
    fun `api 29 and higher default to the MediaStore Downloads collection`() {
        for (api in listOf(29, 30, 34, 36)) {
            val resolved = DestinationSelector.resolve(api, UserDestinationChoice.DEFAULT_DOWNLOADS, null)
            assertThat(resolved).isEqualTo(
                ResolvedDestination.MediaStoreDownloads(MediaStoreCollection.DOWNLOADS),
            )
        }
    }

    @Test
    fun `api 26 through 28 default to app-private storage`() {
        for (api in listOf(26, 27, 28)) {
            val resolved = DestinationSelector.resolve(api, UserDestinationChoice.DEFAULT_DOWNLOADS, null)
            assertThat(resolved).isEqualTo(ResolvedDestination.AppPrivate)
        }
    }

    @Test
    fun `a granted SAF folder replaces any default`() {
        for (api in listOf(26, 29, 36)) {
            val resolved = DestinationSelector.resolve(api, UserDestinationChoice.USER_SELECTED_FOLDER, SafGrant(safUri))
            assertThat(resolved).isEqualTo(ResolvedDestination.SafTree(safUri))
        }
    }

    @Test
    fun `choosing a folder without a grant falls back to the api default`() {
        assertThat(DestinationSelector.resolve(36, UserDestinationChoice.USER_SELECTED_FOLDER, null))
            .isEqualTo(ResolvedDestination.MediaStoreDownloads(MediaStoreCollection.DOWNLOADS))
        assertThat(DestinationSelector.resolve(28, UserDestinationChoice.USER_SELECTED_FOLDER, null))
            .isEqualTo(ResolvedDestination.AppPrivate)
    }

    @Test
    fun `folder prompt is only needed when chosen and not granted`() {
        assertThat(DestinationSelector.shouldPromptForFolder(36, UserDestinationChoice.USER_SELECTED_FOLDER, null)).isTrue()
        assertThat(DestinationSelector.shouldPromptForFolder(36, UserDestinationChoice.USER_SELECTED_FOLDER, SafGrant(safUri))).isFalse()
        assertThat(DestinationSelector.shouldPromptForFolder(36, UserDestinationChoice.DEFAULT_DOWNLOADS, null)).isFalse()
    }

    @Test
    fun `MediaStore availability boundary is api 29`() {
        assertThat(DestinationSelector.mediaStoreAvailable(28)).isFalse()
        assertThat(DestinationSelector.mediaStoreAvailable(29)).isTrue()
    }
}
