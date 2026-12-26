package com.hyperdm.storage.bookmarks

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.manage.Bookmark
import org.junit.Test

class BookmarkTreeLogicTest {

    @Test
    fun folderNamesAllowSpecialCharactersButRejectSeparatorsAndControls() {
        assertThat(BookmarkTreeLogic.normalizeFolderName("  R&D (2026)! 'A+B'  ")).isEqualTo("R&D (2026)! 'A+B'")
        assertThat(BookmarkTreeLogic.normalizeFolderName("bad/name")).isEqualTo("badname")
        assertThat(BookmarkTreeLogic.normalizeFolderName("   ")).isNull()
    }

    @Test
    fun preventsMovingFolderIntoItselfOrDescendant() {
        val folders = listOf(
            BookmarkFolder("a", null, "A", 0),
            BookmarkFolder("b", "a", "B", 0),
            BookmarkFolder("c", "b", "C", 0),
        )
        assertThat(BookmarkTreeLogic.canMoveFolder(folders, "a", "a")).isFalse()
        assertThat(BookmarkTreeLogic.canMoveFolder(folders, "a", "c")).isFalse()
        assertThat(BookmarkTreeLogic.canMoveFolder(folders, "c", "a")).isTrue()
    }

    @Test
    fun descendantTraversalAndSortWork() {
        val folders = listOf(
            BookmarkFolder("p", null, "Parent", 0),
            BookmarkFolder("ch", "p", "Child", 0),
        )
        assertThat(BookmarkTreeLogic.descendantFolderIds(folders, "p")).containsExactly("p", "ch")
        val b1 = Bookmark("1", null, "beta", "a/…", 100L, "https://a/1")
        val b2 = Bookmark("2", null, "Alpha", "a/…", 200L, "https://a/2")
        assertThat(BookmarkTreeLogic.sortBookmarks(listOf(b1, b2), BookmarkSortMode.TITLE_ASC).map { it.id })
            .containsExactly("2", "1").inOrder()
    }
}
