package com.hyperdm.media.filter

/**
 * Creates [FilterEngineAdapter] instances. The default profile is the synthetic fixture
 * ruleset; production wiring should swap in a real [FilterRuleSource] once a list loader
 * exists (see FILTER_ENGINE_EVALUATION.md).
 */
object FilterEngineFactory {

    fun create(source: FilterRuleSource): FilterEngineAdapter = FilterEngineAdapter(source.load())

    fun create(rules: List<FilterRule>): FilterEngineAdapter = FilterEngineAdapter(rules)

    /** Default guard profile: the synthetic fixture ruleset (tests / no-op baseline). */
    fun createDefault(): FilterEngineAdapter = create(SyntheticFilterRules.rules)
}
