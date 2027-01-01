package com.hyperdm.media.filter

/** Resource class used by block rules. Cosmetic hiding never declares a network block. */
enum class ResourceType { OTHER, DOCUMENT, POPUP, IMAGE, SCRIPT, VIDEO, HIDE_ELEMENT }

/** Navigation categories are kept separate; domain-only subresource rules never gate navigation. */
enum class FilterRuleCategory { POPUP, DOCUMENT, SUBRESOURCE }

/** A compiled rule. ADBLOCK_PLUS options are additive to the original navigation contract. */
data class FilterRule(
    val category: FilterRuleCategory,
    val hostPattern: String,
    val pathPattern: String? = null,
    val source: String? = null,
    val exception: Boolean = false,
    val sourceName: String = "Synthetic",
    val requestType: ResourceType = ResourceType.OTHER,
    val thirdPartyOnly: Boolean = false,
    val domains: List<String> = emptyList(),
    val isHostsEntry: Boolean = false,
) {
    val action: FilterAction get() = if (exception) FilterAction.ALLOW else FilterAction.BLOCK
}

enum class FilterAction { BLOCK, ALLOW }
