package com.hyperdm.browser.search

/**
 * Extracts suggestion strings from the JSON payloads returned by engine auto-suggest endpoints.
 *
 * Supports the OpenSearch shape `["query", ["s1", "s2"]]`, a bare string array, and objects
 * with a known list field. Duplicates and blanks are dropped, order is preserved, and the
 * result is capped.
 */
object SearchSuggestParser {
    const val MAX_SUGGESTIONS = 8
    private const val MAX_SUGGESTION_LENGTH = 200

    private val LIST_FIELDS = listOf(
        "suggestions",
        "suggestion",
        "s",
        "results",
        "items",
        "phrases",
        "completions",
    )
    private val ITEM_FIELDS = listOf("phrase", "value", "text", "suggestion", "query", "title")

    fun parse(body: String?, limit: Int = MAX_SUGGESTIONS): List<String> {
        if (body.isNullOrBlank() || limit <= 0) return emptyList()
        val root = JsonLite.parse(body) ?: return emptyList()
        val raw = when (root) {
            is List<*> -> when {
                root.getOrNull(1) is List<*> -> root[1] as List<*>
                root.all { it is String } -> root
                else -> root.filterIsInstance<String>()
            }
            is Map<*, *> -> {
                var found: List<*>? = null
                for (field in LIST_FIELDS) {
                    val value = root[field]
                    if (value is List<*>) {
                        found = value
                        break
                    }
                }
                found ?: emptyList<Any?>()
            }
            else -> return emptyList()
        }

        val seen = LinkedHashSet<String>()
        for (item in raw) {
            val text = when (item) {
                is String -> item
                is Map<*, *> -> ITEM_FIELDS.firstNotNullOfOrNull { field -> item[field] as? String }
                else -> null
            }?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SUGGESTION_LENGTH } ?: continue
            if (seen.add(text) && seen.size >= limit) break
        }
        return seen.toList()
    }
}
