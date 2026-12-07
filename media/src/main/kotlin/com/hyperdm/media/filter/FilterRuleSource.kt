package com.hyperdm.media.filter

/**
 * Loads filter rules for the engine. The synthetic ruleset ships in the repository for
 * tests and as the default guard profile; a real list (e.g. a pinned EasyList-compatible
 * snapshot) is loaded through an implementation of this interface at runtime and is never
 * bundled in the repository.
 */
interface FilterRuleSource {
    fun load(): List<FilterRule>
}

/** A source that parses a literal rule-list string (used for tests and inline profiles). */
class TextFilterRuleSource(private val text: String) : FilterRuleSource {
    override fun load(): List<FilterRule> = FilterRuleParser.parse(text)
}
