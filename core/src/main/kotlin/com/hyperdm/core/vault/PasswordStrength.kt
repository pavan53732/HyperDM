package com.hyperdm.core.vault

import kotlin.math.log2

/**
 * Validation rules for saved or imported vault passwords (catalog 2.13.2).
 * [minLength] must be positive; [maxLength] must be at least [minLength].
 */
data class PasswordPolicy(
    val minLength: Int = 8,
    val maxLength: Int = 1024,
    val requireLowercase: Boolean = true,
    val requireUppercase: Boolean = true,
    val requireDigit: Boolean = true,
    val requireSymbol: Boolean = true,
) {
    init {
        require(minLength >= 1) { "minLength must be positive." }
        require(maxLength >= minLength) { "maxLength must not be less than minLength." }
    }
}

/** Reasons a password fails [PasswordPolicy]. */
enum class PasswordIssue {
    TOO_SHORT,
    TOO_LONG,
    MISSING_LOWERCASE,
    MISSING_UPPERCASE,
    MISSING_DIGIT,
    MISSING_SYMBOL,
}

/** Coarse strength bucket derived from the character-class entropy estimate. */
enum class PasswordStrengthLevel {
    VERY_WEAK,
    WEAK,
    FAIR,
    GOOD,
    STRONG,
}

/**
 * Password validation outcome. Deliberately does not retain the password itself, so its
 * generated `toString()` is safe to log.
 */
data class PasswordValidationResult(
    val isValid: Boolean,
    val issues: Set<PasswordIssue>,
    val characterClassCount: Int,
    val entropyBits: Double,
    val strength: PasswordStrengthLevel,
)

/**
 * Heuristic password validation and strength estimation.
 *
 * The entropy figure is a lower-bound-style estimate based only on length and the character
 * classes present (lowercase 26, uppercase 26, digits 10, punctuation 32, whitespace 1). It does
 * not use a dictionary, breach corpus or pattern model, so it cannot detect common phrases,
 * keyboard walks or reused passwords. Documented here as an honest limitation.
 */
object PasswordStrength {

    private const val LOWERCASE_ALPHABET = 26
    private const val UPPERCASE_ALPHABET = 26
    private const val DIGIT_ALPHABET = 10
    private const val SYMBOL_ALPHABET = 32
    private const val WHITESPACE_ALPHABET = 1

    /** Buckets entropy in bits: <28 VERY_WEAK, <40 WEAK, <60 FAIR, <80 GOOD, otherwise STRONG. */
    fun levelForEntropy(entropyBits: Double): PasswordStrengthLevel = when {
        entropyBits < 28.0 -> PasswordStrengthLevel.VERY_WEAK
        entropyBits < 40.0 -> PasswordStrengthLevel.WEAK
        entropyBits < 60.0 -> PasswordStrengthLevel.FAIR
        entropyBits < 80.0 -> PasswordStrengthLevel.GOOD
        else -> PasswordStrengthLevel.STRONG
    }

    /** Validates [password] against [policy] and estimates its strength. Never logs the input. */
    fun validate(
        password: String,
        policy: PasswordPolicy = PasswordPolicy(),
    ): PasswordValidationResult {
        val issues = LinkedHashSet<PasswordIssue>()
        if (password.length < policy.minLength) issues += PasswordIssue.TOO_SHORT
        if (password.length > policy.maxLength) issues += PasswordIssue.TOO_LONG

        val hasLower = password.any { it.isLowerCase() }
        val hasUpper = password.any { it.isUpperCase() }
        val hasDigit = password.any { it.isDigit() }
        val hasSymbol = password.any { !it.isLetterOrDigit() && !it.isWhitespace() }
        val hasWhitespace = password.any { it.isWhitespace() }

        if (policy.requireLowercase && !hasLower) issues += PasswordIssue.MISSING_LOWERCASE
        if (policy.requireUppercase && !hasUpper) issues += PasswordIssue.MISSING_UPPERCASE
        if (policy.requireDigit && !hasDigit) issues += PasswordIssue.MISSING_DIGIT
        if (policy.requireSymbol && !hasSymbol) issues += PasswordIssue.MISSING_SYMBOL

        val classCount = listOf(hasLower, hasUpper, hasDigit, hasSymbol).count { it }
        val alphabetSize = buildList {
            if (hasLower) add(LOWERCASE_ALPHABET)
            if (hasUpper) add(UPPERCASE_ALPHABET)
            if (hasDigit) add(DIGIT_ALPHABET)
            if (hasSymbol) add(SYMBOL_ALPHABET)
            if (hasWhitespace) add(WHITESPACE_ALPHABET)
        }.sum()
        val entropyBits = if (password.isEmpty() || alphabetSize == 0) {
            0.0
        } else {
            password.length * log2(alphabetSize.toDouble())
        }

        return PasswordValidationResult(
            isValid = issues.isEmpty(),
            issues = issues.toSet(),
            characterClassCount = classCount,
            entropyBits = entropyBits,
            strength = levelForEntropy(entropyBits),
        )
    }
}
