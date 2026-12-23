package com.hyperdm.downloads.sheet

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SheetTallyTest {

    @Test
    fun `no gap when every intercepted response became a row`() {
        val tally = SheetTally(intercepted = 3, downloadable = 3)

        assertThat(tally.hasGap).isFalse()
        assertThat(tally.reasons).isEmpty()
    }

    @Test
    fun `gap is reported when the page offered more than the sheet lists`() {
        val tally = SheetTally(intercepted = 381, segments = 374, downloadable = 7)

        assertThat(tally.hasGap).isTrue()
    }

    @Test
    fun `reasons are ordered largest first`() {
        val tally = SheetTally(
            intercepted = 100,
            segments = 5,
            nonMedia = 60,
            nonSuccess = 20,
            duplicates = 2,
            staleDocument = 1,
            downloadable = 7,
        )

        assertThat(tally.reasons.map { it.first }).containsExactly(
            SheetTallyReason.NON_MEDIA,
            SheetTallyReason.NON_SUCCESS,
            SheetTallyReason.SEGMENTS,
            SheetTallyReason.DUPLICATES,
            SheetTallyReason.STALE_DOCUMENT,
        ).inOrder()
        assertThat(tally.reasons.map { it.second }).containsExactly(60, 20, 5, 2, 1).inOrder()
    }

    @Test
    fun `zero-count reasons are never listed`() {
        val tally = SheetTally(intercepted = 8, segments = 7, downloadable = 1)

        assertThat(tally.reasons.map { it.first }).containsExactly(SheetTallyReason.SEGMENTS)
        assertThat(tally.reasons.single().second).isEqualTo(7)
    }

    @Test
    fun `equal counts keep the declaration order`() {
        val tally = SheetTally(intercepted = 4, segments = 2, nonMedia = 2, downloadable = 0)

        assertThat(tally.reasons.map { it.first }).containsExactly(
            SheetTallyReason.SEGMENTS,
            SheetTallyReason.NON_MEDIA,
        ).inOrder()
    }

    @Test
    fun `every reason present is listed exactly once`() {
        val tally = SheetTally(
            intercepted = 12,
            segments = 3,
            nonMedia = 3,
            nonSuccess = 2,
            duplicates = 2,
            staleDocument = 2,
            downloadable = 0,
        )

        assertThat(tally.reasons.map { it.first }).containsExactly(
            SheetTallyReason.SEGMENTS,
            SheetTallyReason.NON_MEDIA,
            SheetTallyReason.NON_SUCCESS,
            SheetTallyReason.DUPLICATES,
            SheetTallyReason.STALE_DOCUMENT,
        )
        assertThat(tally.reasons).hasSize(5)
    }

    @Test
    fun `empty tally has no gap and nothing to explain`() {
        assertThat(SheetTally.EMPTY.hasGap).isFalse()
        assertThat(SheetTally.EMPTY.reasons).isEmpty()
        assertThat(SheetTally.EMPTY.intercepted).isEqualTo(0)
        assertThat(SheetTally.EMPTY.downloadable).isEqualTo(0)
    }

    @Test
    fun `sheet state carries the tally through untouched`() {
        val tally = SheetTally(intercepted = 10, segments = 9, downloadable = 1)
        val state = DownloadSheetState(tally = tally)

        assertThat(state.tally).isEqualTo(tally)
        assertThat(DownloadSheetState.EMPTY.tally).isEqualTo(SheetTally.EMPTY)
    }
}
