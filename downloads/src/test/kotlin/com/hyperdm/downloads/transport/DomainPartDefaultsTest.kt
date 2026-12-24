package com.hyperdm.downloads.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DomainPartDefaultsTest {
    @Test
    fun `immutable defaults validate every entry and inherit by domain`() {
        val defaults = DomainPartDefaults(defaultParts = 4)
            .withDomain("Media.Example.", 32)
            .withDomain("cdn.example", 2)

        assertEquals(32, defaults.partsFor("media.example"))
        assertEquals(2, defaults.partsFor("cdn.example"))
        assertEquals(4, defaults.partsFor("other.example"))
        assertEquals(4, defaults.partsFor(null))
        assertEquals(4, defaults.withoutDomain("cdn.example").partsFor("cdn.example"))
        assertThrows(IllegalArgumentException::class.java) {
            DomainPartDefaults(defaultParts = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DomainPartDefaults(overrides = mapOf("cdn.example" to 33))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DomainPartDefaults(defaultParts = 4).withDomain("user:secret@example.test", 4)
        }
    }

    @Test
    fun `domain editor accepts valid unicode names but not network locations or path syntax`() {
        assertEquals("example.test", DomainPartDefaults.parseDomain(" EXAMPLE.test "))
        assertEquals("xn--bcher-kva.test", DomainPartDefaults.parseDomain("bücher.test"))
        listOf("", "https://example.test", "example.test/file", "example.test:8080", "-bad.test")
            .forEach { invalid ->
                assertNull("Invalid domain must return null: $invalid", DomainPartDefaults.parseDomain(invalid))
            }
    }
}
