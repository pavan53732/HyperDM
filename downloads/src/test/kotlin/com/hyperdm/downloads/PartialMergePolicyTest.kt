package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Strict boundary coverage for [PartialMergePolicy.shouldAllow]. */
class PartialMergePolicyTest {

    @Test
    fun `exactly 95 percent is not enough`() {
        assertThat(PartialMergePolicy.shouldAllow(100, 95, optionEnabled = true)).isFalse()
        assertThat(PartialMergePolicy.shouldAllow(100, 95, forceMerge = true)).isFalse()
    }

    @Test
    fun `at most 25 missing parts are allowed above 95 percent`() {
        assertThat(PartialMergePolicy.shouldAllow(100, 96, optionEnabled = true)).isTrue()
        // 25 missing parts, still > 95% complete.
        assertThat(PartialMergePolicy.shouldAllow(626, 601, optionEnabled = true)).isTrue()
    }

    @Test
    fun `26 missing parts are rejected`() {
        assertThat(PartialMergePolicy.shouldAllow(126, 100, optionEnabled = true)).isFalse()
        assertThat(PartialMergePolicy.shouldAllow(100, 74, optionEnabled = true)).isFalse()
    }

    @Test
    fun `incomplete merge needs optionEnabled or forceMerge`() {
        assertThat(PartialMergePolicy.shouldAllow(100, 96)).isFalse()
        assertThat(PartialMergePolicy.shouldAllow(100, 96, forceMerge = true)).isTrue()
        assertThat(PartialMergePolicy.shouldAllow(100, 96, optionEnabled = true, forceMerge = true)).isTrue()
    }
}
