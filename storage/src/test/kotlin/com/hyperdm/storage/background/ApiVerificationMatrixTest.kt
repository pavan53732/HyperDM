package com.hyperdm.storage.background

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ApiVerificationMatrixTest {

    @Test
    fun `every supported api level has a matrix entry`() {
        assertThat(ApiVerificationMatrix.missingCoverage()).isEmpty()
    }

    @Test
    fun `every entry has a verification method`() {
        for (entry in ApiVerificationMatrix.entries) {
            assertThat(entry.verification).isNotEmpty()
            assertThat(entry.area).isNotEmpty()
        }
    }

    @Test
    fun `matrix contains both device and jvm rows`() {
        val deviceRows = ApiVerificationMatrix.entries.count { it.requiresDevice }
        val jvmRows = ApiVerificationMatrix.entries.count { !it.requiresDevice }
        assertThat(deviceRows).isGreaterThan(0)
        assertThat(jvmRows).isGreaterThan(0)
    }
}
