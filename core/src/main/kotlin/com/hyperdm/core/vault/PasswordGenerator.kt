package com.hyperdm.core.vault

import java.security.SecureRandom
import java.util.Locale
import kotlin.math.log2

/**
 * Injectable entropy source for [PasswordGenerator]. Production code uses
 * [SecureRandomSource]; tests inject a seeded `java.util.Random` adapter for deterministic
 * output. Implementations must return a uniformly distributed value in `[0, bound)`.
 */
fun interface VaultRandomSource {
    fun nextInt(bound: Int): Int
}

/** Default [VaultRandomSource] backed by a lazily created [SecureRandom]. Never logs values. */
object SecureRandomSource : VaultRandomSource {
    private val random by lazy { SecureRandom() }

    override fun nextInt(bound: Int): Int {
        require(bound > 0) { "Random bound must be positive." }
        return random.nextInt(bound)
    }
}

/**
 * Strong password generator settings (catalog 2.13.2).
 *
 * When ambiguity exclusion is enabled, visually confusing characters (`I l 1 O 0 o |`) are
 * removed from every selected class. [symbols] must be non-empty and contain only non-alphanumeric,
 * non-whitespace characters so the selected character classes remain disjoint and the entropy
 * estimate stays exact.
 */
data class PasswordGeneratorConfig(
    val length: Int = DEFAULT_LENGTH,
    val includeLowercase: Boolean = true,
    val includeUppercase: Boolean = true,
    val includeDigits: Boolean = true,
    val includeSymbols: Boolean = true,
    val excludeAmbiguous: Boolean = false,
    val symbols: String = DEFAULT_SYMBOLS,
) {
    init {
        require(length in MIN_LENGTH..MAX_LENGTH) {
            "Password length must be between $MIN_LENGTH and $MAX_LENGTH."
        }
        val selectedClasses = listOf(
            includeLowercase,
            includeUppercase,
            includeDigits,
            includeSymbols,
        ).count { it }
        require(selectedClasses > 0) { "Select at least one character class." }
        require(length >= selectedClasses) {
            "Password length must be at least the number of selected character classes."
        }
        if (includeSymbols) {
            require(symbols.isNotEmpty() && symbols.none { it.isWhitespace() }) {
                "Symbols must be non-empty and contain no whitespace."
            }
            require(symbols.none { it.isLetterOrDigit() }) {
                "Symbols must not contain letters or digits."
            }
        }
    }

    companion object {
        const val MIN_LENGTH = 8
        const val MAX_LENGTH = 128
        const val DEFAULT_LENGTH = 20
        const val DEFAULT_SYMBOLS = "!@#\$%^&*()-_=+[]{};:,.?"
        const val AMBIGUOUS_CHARACTERS = "Il1O0o|"
        internal const val LOWERCASE = "abcdefghijklmnopqrstuvwxyz"
        internal const val UPPERCASE = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        internal const val DIGITS = "0123456789"
    }
}

/**
 * Generated password plus its estimate. The [value] is a secret: `toString()` is redacted so
 * logging or crash-reporting the object never reveals the password.
 */
class GeneratedPassword internal constructor(
    val value: String,
    val config: PasswordGeneratorConfig,
    val entropyBits: Double,
) {
    val length: Int get() = value.length

    override fun toString(): String =
        "GeneratedPassword(length=$length, entropyBits=${String.format(Locale.ROOT, "%.1f", entropyBits)})"
}

/**
 * Cryptographically secure password generator. Guarantees at least one character from every
 * selected class, fills the remaining positions from the combined pool, then shuffles with an
 * unbiased Fisher-Yates pass. Generated passwords are never logged by this code.
 */
object PasswordGenerator {

    /**
     * Effective character pool for each selected class after ambiguity filtering. Throws
     * [IllegalArgumentException] when a selected class becomes empty (for example a custom
     * symbol set made only of ambiguous characters).
     */
    fun characterClasses(config: PasswordGeneratorConfig): List<String> {
        val pools = ArrayList<String>(4)
        if (config.includeLowercase) pools += effectiveClass(PasswordGeneratorConfig.LOWERCASE, config)
        if (config.includeUppercase) pools += effectiveClass(PasswordGeneratorConfig.UPPERCASE, config)
        if (config.includeDigits) pools += effectiveClass(PasswordGeneratorConfig.DIGITS, config)
        if (config.includeSymbols) pools += effectiveClass(config.symbols, config)
        pools.forEach { pool ->
            require(pool.isNotEmpty()) {
                "Selected character classes have no usable characters after ambiguity exclusion."
            }
        }
        return pools
    }

    /** Combined effective character pool across all selected classes. */
    fun combinedPool(config: PasswordGeneratorConfig): String =
        characterClasses(config).joinToString("")

    /**
     * Estimated search-space entropy in bits: `length * log2(effectivePoolSize)`. This is the
     * standard upper-bound estimate for independent uniform selection; the class-guarantee
     * constraint makes the exact entropy marginally lower. It is an estimate, not a guarantee.
     */
    fun entropyBits(config: PasswordGeneratorConfig): Double {
        val poolSize = combinedPool(config).length
        return config.length * log2(poolSize.toDouble())
    }

    /**
     * Generates a password for [config] using [randomSource]. The result satisfies:
     *  - exact [PasswordGeneratorConfig.length],
     *  - only characters from the selected (ambiguity-filtered) pools,
     *  - at least one character from every selected class,
     *  - no whitespace and no characters outside the pool.
     */
    fun generate(
        config: PasswordGeneratorConfig = PasswordGeneratorConfig(),
        randomSource: VaultRandomSource = SecureRandomSource,
    ): GeneratedPassword {
        val classes = characterClasses(config)
        val combined = classes.joinToString("")
        val chars = CharArray(config.length)
        var position = 0
        for (classPool in classes) {
            chars[position++] = classPool[randomIndex(randomSource, classPool.length)]
        }
        while (position < chars.size) {
            chars[position++] = combined[randomIndex(randomSource, combined.length)]
        }
        // Unbiased Fisher-Yates shuffle using rejection-free nextInt(bound).
        for (index in chars.indices.reversed()) {
            val swapWith = randomIndex(randomSource, index + 1)
            val held = chars[index]
            chars[index] = chars[swapWith]
            chars[swapWith] = held
        }
        return GeneratedPassword(String(chars), config, entropyBits(config))
    }

    private fun effectiveClass(raw: String, config: PasswordGeneratorConfig): String {
        val unique = LinkedHashSet<Char>(raw.length)
        raw.forEach { char ->
            if (!config.excludeAmbiguous || char !in PasswordGeneratorConfig.AMBIGUOUS_CHARACTERS) {
                unique.add(char)
            }
        }
        return unique.joinToString("")
    }

    private fun randomIndex(randomSource: VaultRandomSource, bound: Int): Int {
        val value = randomSource.nextInt(bound)
        check(value in 0 until bound) {
            "Random source returned a value outside [0, $bound)."
        }
        return value
    }
}
