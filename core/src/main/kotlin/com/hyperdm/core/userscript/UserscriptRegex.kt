package com.hyperdm.core.userscript

import java.util.ArrayDeque
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Why a user-supplied regex was rejected by [UserscriptRegex.compile]. */
enum class UserscriptRegexIssue {
    EMPTY,
    TOO_LONG,
    INVALID_FLAGS,
    UNSAFE_BACKREFERENCE,
    UNSAFE_NESTED_QUANTIFIER,
    UNSAFE_QUANTIFIER_BOUND,
    UNSAFE_NESTING,
    SYNTAX,
}

/** Result of compiling a user-supplied regular expression. */
sealed interface UserscriptRegexResult {
    data class Valid(val regex: UserscriptRegex) : UserscriptRegexResult
    data class Invalid(val issue: UserscriptRegexIssue, val detail: String) : UserscriptRegexResult
}

/**
 * A compiled, screened regular expression from an `@include` / `@exclude` rule.
 *
 * Greasemonkey-style `/regex/flags` rules are untrusted input. [compile] rejects patterns that are
 * syntactically invalid, oversized, or structurally prone to catastrophic backtracking (nested
 * quantifiers over a group that itself contains a quantifier, quantified overlapping/quantified
 * alternation branches, backreferences, oversized repetition bounds, excessive group nesting). As
 * defence in depth, every match attempt also runs under a wall-clock budget checked from the input
 * [CharSequence] itself, so a pattern that slips through screening cannot block the caller
 * indefinitely.
 *
 * Supported flags: `i` (case-insensitive), `m` (multiline), `s` (dot matches newline).
 */
class UserscriptRegex private constructor(
    val source: String,
    /** Canonical flag string in `ims` order. */
    val flags: String,
    private val pattern: Pattern,
    private val budgetNanos: Long,
) {
    /** True when the regex matches anywhere in [input] (JavaScript `RegExp.test` semantics). */
    fun containsMatch(input: CharSequence): Boolean = runMatch(input, entire = false)

    /** True when the regex matches the whole [input]. */
    fun matchesEntire(input: CharSequence): Boolean = runMatch(input, entire = true)

    private fun runMatch(input: CharSequence, entire: Boolean): Boolean {
        if (budgetNanos <= 0L) return false
        return try {
            val matcher = pattern.matcher(BudgetedCharSequence(input, budgetNanos))
            if (entire) matcher.matches() else matcher.find()
        } catch (_: RegexBudgetExceeded) {
            false
        }
    }

    private class BudgetedCharSequence(
        private val inner: CharSequence,
        private val budgetNanos: Long,
    ) : CharSequence {
        private var accesses = 0
        private var deadlineNanos = 0L

        override val length: Int
            get() = inner.length

        override fun get(index: Int): Char {
            val count = accesses++
            if (count == 0) {
                // Start the wall-clock budget on the first character read so matcher setup and
                // first-use class loading cannot consume the matching budget.
                deadlineNanos = System.nanoTime() + budgetNanos
            } else if ((count and 0x3FF) == 0) {
                if (System.nanoTime() >= deadlineNanos) throw RegexBudgetExceeded()
            }
            return inner[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            inner.subSequence(startIndex, endIndex)

        override fun toString(): String = inner.toString()
    }

    private class RegexBudgetExceeded : RuntimeException(null, null, false, false)

    companion object {
        private const val ALLOWED_FLAGS = "ims"

        fun compile(
            source: String,
            flags: String = "",
            budgetNanos: Long = UserscriptLimits.REGEX_MATCH_BUDGET_NANOS,
        ): UserscriptRegexResult {
            if (source.isEmpty()) {
                return UserscriptRegexResult.Invalid(UserscriptRegexIssue.EMPTY, "Regular expression is empty")
            }
            if (source.length > UserscriptLimits.MAX_REGEX_LENGTH) {
                return UserscriptRegexResult.Invalid(
                    UserscriptRegexIssue.TOO_LONG,
                    "Regular expression exceeds ${UserscriptLimits.MAX_REGEX_LENGTH} characters",
                )
            }
            if (flags.length > ALLOWED_FLAGS.length || flags.any { it !in ALLOWED_FLAGS }) {
                return UserscriptRegexResult.Invalid(
                    UserscriptRegexIssue.INVALID_FLAGS,
                    "Only the i, m and s regex flags are supported",
                )
            }
            val canonicalFlags = ALLOWED_FLAGS.filter { it in flags }

            val screeningIssue = screen(source)
            if (screeningIssue != null) {
                return UserscriptRegexResult.Invalid(screeningIssue, detailFor(screeningIssue))
            }

            var patternFlags = 0
            if ('i' in canonicalFlags) patternFlags = patternFlags or Pattern.CASE_INSENSITIVE
            if ('m' in canonicalFlags) patternFlags = patternFlags or Pattern.MULTILINE
            if ('s' in canonicalFlags) patternFlags = patternFlags or Pattern.DOTALL

            val compiled = try {
                Pattern.compile(source, patternFlags)
            } catch (_: PatternSyntaxException) {
                return UserscriptRegexResult.Invalid(UserscriptRegexIssue.SYNTAX, "Regular expression syntax is invalid")
            } catch (_: StackOverflowError) {
                return UserscriptRegexResult.Invalid(UserscriptRegexIssue.UNSAFE_NESTING, "Regular expression nesting is too deep")
            }
            return UserscriptRegexResult.Valid(UserscriptRegex(source, canonicalFlags, compiled, budgetNanos))
        }

        private fun detailFor(issue: UserscriptRegexIssue): String = when (issue) {
            UserscriptRegexIssue.UNSAFE_BACKREFERENCE -> "Backreferences are not allowed in userscript patterns"
            UserscriptRegexIssue.UNSAFE_NESTED_QUANTIFIER ->
                "Nested quantifiers or quantified alternation can cause catastrophic backtracking"

            UserscriptRegexIssue.UNSAFE_QUANTIFIER_BOUND ->
                "Repetition counts above ${UserscriptLimits.MAX_QUANTIFIER_BOUND} are not allowed"

            UserscriptRegexIssue.UNSAFE_NESTING ->
                "Regular expressions may nest at most ${UserscriptLimits.MAX_REGEX_GROUP_DEPTH} groups"

            else -> "Regular expression is not allowed"
        }

        private sealed interface Atom {
            data object Simple : Atom
            data class Group(val complex: Boolean) : Atom
        }

        private class BranchState {
            var firstChar: Char? = null
            var hasQuantifier: Boolean = false
        }

        private class GroupState {
            var hasQuantifier: Boolean = false
            var firstCharOfGroup: Char? = null
            private val finishedBranches = ArrayList<BranchState>()
            var current: BranchState = BranchState()

            fun noteAtom(first: Char?) {
                if (first == null) return
                if (current.firstChar == null) current.firstChar = first
                if (firstCharOfGroup == null) firstCharOfGroup = first
            }

            fun addQuantifier() {
                hasQuantifier = true
                current.hasQuantifier = true
            }

            fun endBranch() {
                finishedBranches.add(current)
                current = BranchState()
            }

            fun finish(): List<BranchState> {
                finishedBranches.add(current)
                current = BranchState()
                return finishedBranches
            }
        }

        private data class BraceQuantifier(val endExclusive: Int, val min: Int, val max: Int?)

        /**
         * Conservative static screening for exponential-backtracking shapes. Returns the first
         * unsafe construct found, or `null` when the pattern is acceptable. Syntax errors that slip
         * through are reported by [Pattern.compile].
         */
        private fun screen(source: String): UserscriptRegexIssue? {
            val groups = ArrayDeque<GroupState>()
            var lastAtom: Atom? = null
            var justQuantified = false
            var i = 0
            val n = source.length

            fun noteSimple(first: Char?) {
                groups.peekLast()?.noteAtom(first)
            }

            fun applyQuantifier(atom: Atom?): UserscriptRegexIssue? {
                if (atom is Atom.Group && atom.complex) {
                    return UserscriptRegexIssue.UNSAFE_NESTED_QUANTIFIER
                }
                if (atom != null) {
                    groups.peekLast()?.addQuantifier()
                    justQuantified = true
                } else {
                    justQuantified = false
                }
                lastAtom = null
                return null
            }

            while (i < n) {
                when (val c = source[i]) {
                    '\\' -> {
                        if (i + 1 >= n) {
                            i++
                            noteSimple('\\')
                            lastAtom = Atom.Simple
                            justQuantified = false
                            continue
                        }
                        val next = source[i + 1]
                        if (next in '1'..'9') return UserscriptRegexIssue.UNSAFE_BACKREFERENCE
                        if (next == 'k' && i + 2 < n && source[i + 2] == '<') {
                            return UserscriptRegexIssue.UNSAFE_BACKREFERENCE
                        }
                        if (next == 'Q') {
                            val end = source.indexOf("\\E", i + 2)
                            i = if (end >= 0) end + 2 else n
                            noteSimple('\\')
                            lastAtom = Atom.Simple
                            justQuantified = false
                            continue
                        }
                        noteSimple('\\')
                        i += 2
                        lastAtom = Atom.Simple
                        justQuantified = false
                    }

                    '[' -> {
                        var j = i + 1
                        if (j < n && source[j] == '^') j++
                        if (j < n && source[j] == ']') j++
                        while (j < n) {
                            val cj = source[j]
                            if (cj == '\\') {
                                j += 2
                                continue
                            }
                            if (cj == ']') break
                            j++
                        }
                        i = if (j < n) j + 1 else n
                        noteSimple('[')
                        lastAtom = Atom.Simple
                        justQuantified = false
                    }

                    '(' -> {
                        i++
                        var zeroWidthFlagGroup = false
                        var zeroWidthComment = false
                        if (i < n && source[i] == '?') {
                            i++
                            if (i < n) {
                                when (val d = source[i]) {
                                    ':', '=', '!', '>' -> i++
                                    '<' -> {
                                        if (i + 1 < n && (source[i + 1] == '=' || source[i + 1] == '!')) {
                                            i += 2
                                        } else {
                                            val close = source.indexOf('>', i + 1)
                                            i = if (close < 0) n else close + 1
                                        }
                                    }

                                    '#' -> {
                                        val close = source.indexOf(')', i + 1)
                                        i = if (close < 0) n else close + 1
                                        zeroWidthComment = true
                                    }

                                    else -> {
                                        if (d in 'a'..'z' || d in 'A'..'Z' || d == '-') {
                                            var j = i
                                            while (j < n && (source[j] in 'a'..'z' || source[j] in 'A'..'Z' || source[j] == '-')) {
                                                j++
                                            }
                                            if (j < n && source[j] == ':') {
                                                i = j + 1
                                            } else if (j < n && source[j] == ')') {
                                                i = j + 1
                                                zeroWidthFlagGroup = true
                                            } else {
                                                i = j
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (zeroWidthComment) {
                            lastAtom = Atom.Simple
                            justQuantified = false
                            continue
                        }
                        if (zeroWidthFlagGroup) {
                            noteSimple('(')
                            lastAtom = Atom.Simple
                            justQuantified = false
                            continue
                        }
                        if (groups.size >= UserscriptLimits.MAX_REGEX_GROUP_DEPTH) {
                            return UserscriptRegexIssue.UNSAFE_NESTING
                        }
                        groups.addLast(GroupState())
                        lastAtom = null
                        justQuantified = false
                    }

                    ')' -> {
                        val frame = groups.pollLast()
                        if (frame != null) {
                            val branches = frame.finish()
                            val alternationRisk = branches.size > 1 &&
                                (branches.any { it.hasQuantifier } || hasSharedFirstChar(branches))
                            val complex = frame.hasQuantifier || alternationRisk
                            val parent = groups.peekLast()
                            if (parent != null) {
                                parent.noteAtom(frame.firstCharOfGroup ?: '(')
                                if (complex) {
                                    parent.hasQuantifier = true
                                    parent.current.hasQuantifier = true
                                }
                            }
                            lastAtom = Atom.Group(complex)
                        } else {
                            lastAtom = Atom.Simple
                        }
                        justQuantified = false
                        i++
                    }

                    '|' -> {
                        groups.peekLast()?.endBranch()
                        lastAtom = null
                        justQuantified = false
                        i++
                    }

                    '*', '+', '?' -> {
                        if (justQuantified && (c == '?' || c == '+')) {
                            justQuantified = false
                            i++
                            continue
                        }
                        applyQuantifier(lastAtom)?.let { return it }
                        i++
                    }

                    '{' -> {
                        val quantifier = parseBraceQuantifier(source, i)
                        if (quantifier != null) {
                            if (quantifier.min > UserscriptLimits.MAX_QUANTIFIER_BOUND ||
                                (quantifier.max != null && quantifier.max > UserscriptLimits.MAX_QUANTIFIER_BOUND)
                            ) {
                                return UserscriptRegexIssue.UNSAFE_QUANTIFIER_BOUND
                            }
                            applyQuantifier(lastAtom)?.let { return it }
                            i = quantifier.endExclusive
                        } else {
                            noteSimple('{')
                            lastAtom = Atom.Simple
                            justQuantified = false
                            i++
                        }
                    }

                    else -> {
                        noteSimple(c)
                        lastAtom = Atom.Simple
                        justQuantified = false
                        i++
                    }
                }
            }
            return null
        }

        private fun hasSharedFirstChar(branches: List<BranchState>): Boolean {
            val seen = HashSet<Char>()
            for (branch in branches) {
                val first = branch.firstChar ?: continue
                if (!seen.add(first)) return true
            }
            return false
        }

        private fun parseBraceQuantifier(source: String, start: Int): BraceQuantifier? {
            var i = start + 1
            val minStart = i
            while (i < source.length && source[i] in '0'..'9') i++
            if (i == minStart) return null
            val min = source.substring(minStart, i).toIntOrNull() ?: return null
            var max: Int? = min
            if (i < source.length && source[i] == ',') {
                i++
                val maxStart = i
                while (i < source.length && source[i] in '0'..'9') i++
                max = if (i == maxStart) {
                    null
                } else {
                    source.substring(maxStart, i).toIntOrNull() ?: return null
                }
            }
            if (i >= source.length || source[i] != '}') return null
            return BraceQuantifier(endExclusive = i + 1, min = min, max = max)
        }
    }
}
