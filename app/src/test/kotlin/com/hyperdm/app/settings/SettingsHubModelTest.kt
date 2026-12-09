package com.hyperdm.app.settings

import com.google.common.truth.Truth.assertThat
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
            SettingsGroups.DOWNLOADS,
            SettingsGroups.ABOUT,
            SettingsGroups.ABOUT,
        ).inOrder()
    }

    @Test
    fun `every row id is unique`() {
        val ids = settingsItems().map { it.id }

        assertThat(ids).containsNoDuplicates()
        assertThat(ids).hasSize(5)
    }

    @Test
    fun `every row has a title and a non-empty subtitle`() {
        for (item in settingsItems()) {
            assertThat(item.title).isNotEmpty()
            assertThat(item.subtitle.trim()).isNotEmpty()
        }
    }

    @Test
    fun `version subtitle follows the supplied label`() {
        val version = settingsItems(versionLabel = "HyperDM 1.2.3")
            .first { it.id == SettingsItemIds.VERSION }

        assertThat(version.subtitle).isEqualTo("HyperDM 1.2.3")
        assertThat(version.group).isEqualTo(SettingsGroups.ABOUT)
    }

    @Test
    fun `default version label is HyperDM`() {
        val version = settingsItems().first { it.id == SettingsItemIds.VERSION }

        assertThat(version.subtitle).isEqualTo("HyperDM")
    }

    @Test
    fun `groupItems keeps group and item order`() {
        val grouped = groupItems(settingsItems())

        assertThat(grouped.keys)
            .containsExactly(SettingsGroups.BROWSING, SettingsGroups.DOWNLOADS, SettingsGroups.ABOUT)
            .inOrder()
        assertThat(grouped.getValue(SettingsGroups.BROWSING).map { it.id })
            .containsExactly(SettingsItemIds.AI_RANKING, SettingsItemIds.SITE_PROTECTION)
            .inOrder()
        assertThat(grouped.getValue(SettingsGroups.ABOUT).map { it.id })
            .containsExactly(SettingsItemIds.VERSION, SettingsItemIds.OPEN_SOURCE)
            .inOrder()
    }

    @Test
    fun `groupItems merges non-adjacent rows of the same group`() {
        val items = listOf(
            SettingsItem(id = "a", title = "A", subtitle = "a", group = "G1"),
            SettingsItem(id = "b", title = "B", subtitle = "b", group = "G2"),
            SettingsItem(id = "c", title = "C", subtitle = "c", group = "G1"),
        )

        val grouped = groupItems(items)

        assertThat(grouped.keys).containsExactly("G1", "G2").inOrder()
        assertThat(grouped.getValue("G1").map { it.id }).containsExactly("a", "c").inOrder()
    }

    @Test
    fun `groupItems of an empty list is empty`() {
        assertThat(groupItems(emptyList())).isEmpty()
    }
}
