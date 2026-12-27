package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import java.util.Random
import kotlin.math.log2
import org.junit.Assert.assertThrows
import org.junit.Test

class PasswordGeneratorTest {

    private fun seededSource(seed: Long): VaultRandomSource {
        val random = Random(seed)
        return VaultRandomSource { bound -> random.nextInt(bound) }
    }

    @Test
    fun `same seed produces identical passwords and metadata`() {
        val config = PasswordGeneratorConfig()
        val first = PasswordGenerator.generate(config, seededSource(42L))
        val second = PasswordGenerator.generate(config, seededSource(42L))

        assertThat(first.value).isEqualTo(second.value)
        assertThat(first.entropyBits).isEqualTo(second.entropyBits)
        assertThat(first.length).isEqualTo(20)
        assertThat(first.value).hasLength(20)
    }

    @Test
    fun `different seeds produce different passwords`() {
        val config = PasswordGeneratorConfig()
        val first = PasswordGenerator.generate(config, seededSource(1L))
        val second = PasswordGenerator.generate(config, seededSource(2L))
        assertThat(first.value).isNotEqualTo(second.value)
    }

    @Test
    fun `default configuration guarantees at least one character from each selected class`() {
        val config = PasswordGeneratorConfig()
        val pool = PasswordGenerator.combinedPool(config)
        val generated = LinkedHashSet<String>()
        repeat(200) { index ->
            val password = PasswordGenerator.generate(config, seededSource(1000L + index)).value
            generated += password
            assertThat(password).hasLength(config.length)
            assertThat(password.any { it in PasswordGeneratorConfig.LOWERCASE }).isTrue()
            assertThat(password.any { it in PasswordGeneratorConfig.UPPERCASE }).isTrue()
            assertThat(password.any { it in PasswordGeneratorConfig.DIGITS }).isTrue()
            assertThat(password.any { it in config.symbols }).isTrue()
            assertThat(password.all { it in pool }).isTrue()
            assertThat(password.any { it.isWhitespace() }).isFalse()
        }
        // 20 characters over an 85-character pool: duplicate outputs across 200 draws are
        // practically impossible under a correctly sized random space.
        assertThat(generated).hasSize(200)
    }

    @Test
    fun `single class configuration uses only that class`() {
        val config = PasswordGeneratorConfig(
            length = 12,
            includeLowercase = false,
            includeUppercase = false,
            includeDigits = true,
            includeSymbols = false,
        )
        val generated = PasswordGenerator.generate(config, seededSource(7L))
        assertThat(generated.value).hasLength(12)
        assertThat(generated.value.all { it in PasswordGeneratorConfig.DIGITS }).isTrue()
    }

    @Test
    fun `ambiguity exclusion removes visually confusing characters from every class`() {
        val config = PasswordGeneratorConfig(
            length = 32,
            includeLowercase = true,
            includeUppercase = true,
            includeDigits = true,
            includeSymbols = true,
            excludeAmbiguous = true,
            symbols = "!|",
        )
        val classes = PasswordGenerator.characterClasses(config)
        assertThat(classes[0]).doesNotContain("l")
        assertThat(classes[0]).doesNotContain("o")
        assertThat(classes[0]).hasLength(24)
        assertThat(classes[1]).doesNotContain("I")
        assertThat(classes[1]).doesNotContain("O")
        assertThat(classes[1]).hasLength(24)
        assertThat(classes[2]).doesNotContain("0")
        assertThat(classes[2]).doesNotContain("1")
        assertThat(classes[2]).hasLength(8)
        assertThat(classes[3]).isEqualTo("!")

        repeat(100) { index ->
            val value = PasswordGenerator.generate(config, seededSource(500L + index)).value
            assertThat(value.any { it in PasswordGeneratorConfig.AMBIGUOUS_CHARACTERS }).isFalse()
            assertThat(value.any { it == '!' }).isTrue()
        }
    }

    @Test
    fun `custom symbols are honored and whitespace is never generated`() {
        val config = PasswordGeneratorConfig(
            length = 16,
            includeLowercase = false,
            includeUppercase = false,
            includeDigits = false,
            includeSymbols = true,
            symbols = "_-",
        )
        val value = PasswordGenerator.generate(config, seededSource(9L)).value
        assertThat(value).hasLength(16)
        assertThat(value.all { it == '_' || it == '-' }).isTrue()
    }

    @Test
    fun `entropy estimate follows length times log2 of the effective pool`() {
        val defaultConfig = PasswordGeneratorConfig()
        assertThat(PasswordGeneratorConfig.DEFAULT_SYMBOLS).hasLength(23)
        assertThat(PasswordGenerator.combinedPool(defaultConfig)).hasLength(85)
        assertThat(PasswordGenerator.entropyBits(defaultConfig))
            .isWithin(1e-9)
            .of(20.0 * log2(85.0))

        val unambiguous = PasswordGeneratorConfig(excludeAmbiguous = true)
        assertThat(PasswordGenerator.combinedPool(unambiguous)).hasLength(79)
        assertThat(PasswordGenerator.entropyBits(unambiguous))
            .isWithin(1e-9)
            .of(20.0 * log2(79.0))

        val symbolsOnly = PasswordGeneratorConfig(
            length = 10,
            includeLowercase = false,
            includeUppercase = false,
            includeDigits = false,
            includeSymbols = true,
        )
        assertThat(PasswordGenerator.entropyBits(symbolsOnly))
            .isWithin(1e-9)
            .of(10.0 * log2(23.0))

        val digitsUnambiguous = PasswordGeneratorConfig(
            length = 8,
            includeLowercase = false,
            includeUppercase = false,
            includeDigits = true,
            includeSymbols = false,
            excludeAmbiguous = true,
        )
        assertThat(PasswordGenerator.combinedPool(digitsUnambiguous)).isEqualTo("23456789")
        assertThat(PasswordGenerator.entropyBits(digitsUnambiguous))
            .isWithin(1e-9)
            .of(8.0 * log2(8.0))
    }

    @Test
    fun `generated password carries length and entropy metadata without exposing value in toString`() {
        val config = PasswordGeneratorConfig(length = 24)
        val generated = PasswordGenerator.generate(config, seededSource(123L))
        assertThat(generated.length).isEqualTo(24)
        assertThat(generated.config).isEqualTo(config)
        assertThat(generated.entropyBits).isWithin(1e-9).of(24.0 * log2(85.0))
        val text = generated.toString()
        assertThat(text).doesNotContain(generated.value)
        assertThat(text).contains("length=24")
        assertThat(text).contains("entropyBits=")
        assertThat(text).contains(String.format(Locale.ROOT, "%.1f", generated.entropyBits))
    }

    @Test
    fun `length limits are enforced`() {
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(length = PasswordGeneratorConfig.MIN_LENGTH - 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(length = PasswordGeneratorConfig.MAX_LENGTH + 1)
        }
        val min = PasswordGenerator.generate(PasswordGeneratorConfig(length = 8), seededSource(3L))
        assertThat(min.value).hasLength(8)
        val max = PasswordGenerator.generate(PasswordGeneratorConfig(length = 128), seededSource(4L))
        assertThat(max.value).hasLength(128)
    }

    @Test
    fun `configuration rejects missing classes and invalid symbol sets`() {
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(
                includeLowercase = false,
                includeUppercase = false,
                includeDigits = false,
                includeSymbols = false,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(includeSymbols = true, symbols = "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(includeSymbols = true, symbols = "! @")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(includeSymbols = true, symbols = "abc")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGeneratorConfig(includeSymbols = true, symbols = "!1")
        }
        // Blank symbols are irrelevant when the symbols class is not selected.
        val noSymbols = PasswordGeneratorConfig(
            includeSymbols = false,
            symbols = "",
        )
        val generated = PasswordGenerator.generate(noSymbols, seededSource(5L))
        assertThat(generated.value.any { it.isLetterOrDigit() }).isTrue()
    }

    @Test
    fun `selected class emptied by ambiguity exclusion is rejected`() {
        val config = PasswordGeneratorConfig(
            includeLowercase = false,
            includeUppercase = false,
            includeDigits = false,
            includeSymbols = true,
            excludeAmbiguous = true,
            symbols = "|",
        )
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGenerator.generate(config, seededSource(1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGenerator.entropyBits(config)
        }
    }

    @Test
    fun `random source returning out-of-range values is rejected`() {
        val config = PasswordGeneratorConfig()
        assertThrows(IllegalStateException::class.java) {
            PasswordGenerator.generate(config, VaultRandomSource { -1 })
        }
        assertThrows(IllegalStateException::class.java) {
            PasswordGenerator.generate(config, VaultRandomSource { bound -> bound })
        }
    }

    @Test
    fun `production secure random source produces distinct full-strength passwords`() {
        val config = PasswordGeneratorConfig(length = 20)
        val generated = List(50) { PasswordGenerator.generate(config).value }
        assertThat(generated.toSet()).hasSize(50)
        assertThat(generated.all { it.length == 20 }).isTrue()
        assertThat(generated.all { value ->
            value.any { it in PasswordGeneratorConfig.LOWERCASE } &&
                value.any { it in PasswordGeneratorConfig.UPPERCASE } &&
                value.any { it in PasswordGeneratorConfig.DIGITS } &&
                value.any { it in config.symbols }
        }).isTrue()
        assertThat(PasswordGenerator.generate(config).entropyBits)
            .isWithin(1e-9)
            .of(20.0 * log2(85.0))
    }
}
