package com.hyperdm.app.settings

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import org.junit.Test

/**
 * Plain JUnit tests for the pure settings hub model. No Compose or Android classes
 * are loaded.
 */
class SettingsHubModelTest {

    @Test
    fun `items follow the group display order`() {
        val groups = settingsItems().map { it.group }

        assertThat(groups).containsExactly(
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.BROWSING,
            SettingsGroups.DOWNLOADS,
            SettingsGroups.DOWNLOADS,
            SettingsGroups.DOWNLOADS,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.GENERAL,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
        ).inOrder()
    }

    @Test
    fun `every row id is unique`() {
        val ids = settingsItems().map { it.id }

        assertThat(ids).containsNoDuplicates()
        assertThat(ids).hasSize(26)
    }

    @Test
    fun `every row has title and subtitle resources`() {
        for (item in settingsItems()) {
            assertThat(item.title.res).isNotEqualTo(0)
            assertThat(item.subtitle.res).isNotEqualTo(0)
        }
    }

    @Test
    fun `version subtitle follows the supplied label`() {
        val version = settingsItems(versionLabel = "HyperDM 1.2.3")
            .first { it.id == SettingsItemIds.VERSION }

        assertThat(version.subtitle)
            .isEqualTo(UiText.of(R.string.settings_version_subtitle, "HyperDM 1.2.3"))
        assertThat(version.group).isEqualTo(SettingsGroups.ABOUT)
    }

    @Test
    fun `default version label is HyperDM`() {
        val version = settingsItems().first { it.id == SettingsItemIds.VERSION }

        assertThat(version.subtitle)
            .isEqualTo(UiText.of(R.string.settings_version_subtitle, "HyperDM"))
    }

    @Test
    fun `groupItems keeps group and item order`() {
        val grouped = groupItems(settingsItems())

        assertThat(grouped.keys)
            .containsExactly(
                SettingsGroups.BROWSING,
                SettingsGroups.DOWNLOADS,
                SettingsGroups.GENERAL,
                SettingsGroups.ABOUT,
            )
            .inOrder()
        assertThat(grouped.getValue(SettingsGroups.BROWSING).map { it.id })
            .containsExactly(
                SettingsItemIds.AI_RANKING,
                SettingsItemIds.SITE_PROTECTION,
                SettingsItemIds.SEARCH_ENGINE,
                SettingsItemIds.BROWSER_SETTINGS,
                SettingsItemIds.MEDIA_DETECTION,
                SettingsItemIds.PRIVACY,
                SettingsItemIds.FILTERS,
                SettingsItemIds.USERSCRIPTS,
            )
            .inOrder()
        assertThat(grouped.getValue(SettingsGroups.GENERAL).map { it.id })
            .containsExactly(
                SettingsItemIds.THEMES,
                SettingsItemIds.HIDDEN_MESSAGES,
                SettingsItemIds.ANDROID_INTEGRATION,
                SettingsItemIds.CUSTOM_INTENT_HELP,
                SettingsItemIds.LINK_GRABBER,
                SettingsItemIds.HOMEPAGE,
                SettingsItemIds.SAVED_PAGES,
                SettingsItemIds.BACKUP,
                SettingsItemIds.VAULT,
            )
            .inOrder()
        assertThat(grouped.getValue(SettingsGroups.ABOUT).map { it.id })
            .containsExactly(
                SettingsItemIds.VERSION,
                SettingsItemIds.CHANGELOG,
                SettingsItemIds.PRIVACY_POLICY,
                SettingsItemIds.LINK_DIRECTORY,
                SettingsItemIds.LIMITATIONS,
                SettingsItemIds.OPEN_SOURCE,
            )
            .inOrder()
    }

    @Test
    fun `groupItems merges non-adjacent rows of the same group`() {
        val g1 = UiText.of(R.string.settings_group_browsing)
        val g2 = UiText.of(R.string.settings_group_downloads)
        val items = listOf(
            SettingsItem(id = "a", title = UiText.of(R.string.app_name), subtitle = g1, group = g1),
            SettingsItem(id = "b", title = UiText.of(R.string.app_name), subtitle = g2, group = g2),
            SettingsItem(id = "c", title = UiText.of(R.string.app_name), subtitle = g1, group = g1),
        )

        val grouped = groupItems(items)

        assertThat(grouped.keys).containsExactly(g1, g2).inOrder()
        assertThat(grouped.getValue(g1).map { it.id }).containsExactly("a", "c").inOrder()
    }

    @Test
    fun `groupItems of an empty list is empty`() {
        assertThat(groupItems(emptyList())).isEmpty()
    }
}
