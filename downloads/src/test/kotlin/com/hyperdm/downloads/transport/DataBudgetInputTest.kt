package com.hyperdm.downloads.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DataBudgetInputTest {
    @Test
    fun `MiB entry is checked before multiplication and zero means unlimited`() {
        assertEquals(0L, DataBudgetInput.parseMebibytes(""))
        assertEquals(0L, DataBudgetInput.parseMebibytes("0"))
        assertEquals(1_048_576L, DataBudgetInput.parseMebibytes("1"))
        assertEquals(1_572_864L, DataBudgetInput.parseMebibytes("1.5"))
        assertEquals(Long.MAX_VALUE - 1_048_575L, DataBudgetInput.parseMebibytes("8796093022207"))
        listOf("-1", "words", "1,5", "8796093022208", "1e12", "9007199254740993").forEach {
            assertNull(it, DataBudgetInput.parseMebibytes(it))
        }
    }
}
