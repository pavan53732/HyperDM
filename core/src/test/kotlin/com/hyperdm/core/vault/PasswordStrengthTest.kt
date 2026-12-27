package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import kotlin.math.log2
import org.junit.Assert.assertThrows
import org.junit.Test

class PasswordStrengthTest {

    @Test
    fun `strong mixed password passes default policy`() {
        val result = PasswordStrength.validate("Abcdef1!")
        assertThat(result.isValid).isTrue()
        assertThat(result.issues).isEmpty()
        assertThat(result.characterClassCount).isEqualTo(4)
        // 8 chars over lowercase 26 + uppercase 26 + digits 10 + symbols 32 = 94.
        assertThat(result.entropyBits).isWithin(1e-9).of(8.0 * log2(94.0))
        assertThat(result.strength).isEqualTo(PasswordStrengthLevel.FAIR)
        assertThat(result.toString()).doesNotContain("Abcdef1!")
    }

    @Test
    fun `missing required classes are reported individually`() {
        val lowerOnly = PasswordStrength.validate("abcdefgh")
        assertThat(lowerOnly.isValid).isFalse()
        assertThat(lowerOnly.issues).containsExactly(
            PasswordIssue.MISSING_UPPERCASE,
            PasswordIssue.MISSING_DIGIT,
            PasswordIssue.MISSING_SYMBOL,
        )
        assertThat(lowerOnly.characterClassCount).isEqualTo(1)
        assertThat(lowerOnly.strength).isEqualTo(PasswordStrengthLevel.WEAK)

        assertThat(PasswordStrength.validate("ABCDEF1!").issues)
            .containsExactly(PasswordIssue.MISSING_LOWERCASE)
        assertThat(PasswordStrength.validate("Abcdefg!").issues)
            .containsExactly(PasswordIssue.MISSING_DIGIT)
        assertThat(PasswordStrength.validate("Abcdefg1").issues)
            .containsExactly(PasswordIssue.MISSING_SYMBOL)
        // Whitespace does not satisfy the symbol requirement.
        assertThat(PasswordStrength.validate("Abcdef1 ").issues)
            .containsExactly(PasswordIssue.MISSING_SYMBOL)
    }

    @Test
    fun `length bounds are enforced`() {
        val short = PasswordStrength.validate("Ab1!")
        assertThat(short.isValid).isFalse()
        assertThat(short.issues).containsExactly(PasswordIssue.TOO_SHORT)
        assertThat(short.strength).isEqualTo(PasswordStrengthLevel.VERY_WEAK)

        val strictMax = PasswordPolicy(minLength = 4, maxLength = 10)
        val long = PasswordStrength.validate("Abcdefg1!xy", strictMax)
        assertThat(long.isValid).isFalse()
        assertThat(long.issues).containsExactly(PasswordIssue.TOO_LONG)
    }

    @Test
    fun `empty password reports all issues with zero entropy`() {
        val result = PasswordStrength.validate("")
        assertThat(result.isValid).isFalse()
        assertThat(result.issues).containsExactly(
            PasswordIssue.TOO_SHORT,
            PasswordIssue.MISSING_LOWERCASE,
            PasswordIssue.MISSING_UPPERCASE,
            PasswordIssue.MISSING_DIGIT,
            PasswordIssue.MISSING_SYMBOL,
        )
        assertThat(result.characterClassCount).isEqualTo(0)
        assertThat(result.entropyBits).isEqualTo(0.0)
        assertThat(result.strength).isEqualTo(PasswordStrengthLevel.VERY_WEAK)
    }

    @Test
    fun `custom policy can relax class requirements`() {
        val policy = PasswordPolicy(
            minLength = 6,
            requireUppercase = false,
            requireDigit = false,
            requireSymbol = false,
        )
        val result = PasswordStrength.validate("abcdefgh", policy)
        assertThat(result.isValid).isTrue()
        assertThat(result.issues).isEmpty()
        assertThat(result.characterClassCount).isEqualTo(1)
    }

    @Test
    fun `invalid policies are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { PasswordPolicy(minLength = 0) }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordPolicy(minLength = 10, maxLength = 9)
        }
    }

    @Test
    fun `strength buckets map entropy thresholds`() {
        assertThat(PasswordStrength.levelForEntropy(0.0)).isEqualTo(PasswordStrengthLevel.VERY_WEAK)
        assertThat(PasswordStrength.levelForEntropy(27.99)).isEqualTo(PasswordStrengthLevel.VERY_WEAK)
        assertThat(PasswordStrength.levelForEntropy(28.0)).isEqualTo(PasswordStrengthLevel.WEAK)
        assertThat(PasswordStrength.levelForEntropy(39.99)).isEqualTo(PasswordStrengthLevel.WEAK)
        assertThat(PasswordStrength.levelForEntropy(40.0)).isEqualTo(PasswordStrengthLevel.FAIR)
        assertThat(PasswordStrength.levelForEntropy(59.99)).isEqualTo(PasswordStrengthLevel.FAIR)
        assertThat(PasswordStrength.levelForEntropy(60.0)).isEqualTo(PasswordStrengthLevel.GOOD)
        assertThat(PasswordStrength.levelForEntropy(79.99)).isEqualTo(PasswordStrengthLevel.GOOD)
        assertThat(PasswordStrength.levelForEntropy(80.0)).isEqualTo(PasswordStrengthLevel.STRONG)
    }

    @Test
    fun `validation result never contains the password`() {
        val secret = "UltraSecret!123"
        val result = PasswordStrength.validate(secret)
        assertThat(result.isValid).isTrue()
        assertThat(result.toString()).doesNotContain(secret)
        assertThat(result.strength).isEqualTo(PasswordStrengthLevel.STRONG)
    }

    @Test
    fun `generated passwords satisfy the default policy`() {
        val config = PasswordGeneratorConfig()
        val generated = PasswordGenerator.generate(config)
        val result = PasswordStrength.validate(generated.value)
        assertThat(result.isValid).isTrue()
        assertThat(result.issues).isEmpty()
        assertThat(result.strength).isEqualTo(PasswordStrengthLevel.STRONG)

        val shortGenerated = PasswordGenerator.generate(PasswordGeneratorConfig(length = 8))
        val shortResult = PasswordStrength.validate(shortGenerated.value)
        assertThat(shortResult.isValid).isTrue()
    }
}
