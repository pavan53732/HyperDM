package com.hyperdm.app.features.downloadeditor

import java.net.URI

data class LinkBatch(val links: List<String>, val rejectedCount: Int, val truncated: Boolean)

/** Parses one link per nonblank token, expands bounded numeric ranges, and preserves URL characters. */
class MultiLinkBatchParser(private val maxLinks: Int = 1_000) {
    init { require(maxLinks > 0) }

    fun parse(text: String): LinkBatch {
        val accepted = linkedSetOf<String>()
        var rejected = 0
        var truncated = false
        for (line in text.lineSequence()) {
            var inRejectedRun = false
            for (token in line.split(WHITESPACE)) {
                if (token.isBlank()) continue
                val expanded = expand(token)
                if (expanded.isEmpty()) {
                    if (!inRejectedRun) rejected++
                    inRejectedRun = true
                    continue
                }
                for (link in expanded) {
                    if (accepted.size >= maxLinks) {
                        truncated = true
                        break
                    }
                    if (validHttpUrl(link)) {
                        accepted += link
                        inRejectedRun = false
                    } else if (!inRejectedRun) {
                        rejected++
                        inRejectedRun = true
                    }
                }
                if (truncated) return LinkBatch(accepted.toList(), rejected, truncated)
            }
        }
        return LinkBatch(accepted.toList(), rejected, truncated)
    }

    private val range = Regex("\\[(\\d+)-(\\d+)]")

    private fun expand(token: String): List<String> {
        val match = range.find(token) ?: return listOf(token)
        val start = match.groupValues[1].toIntOrNull() ?: return emptyList()
        val end = match.groupValues[2].toIntOrNull() ?: return emptyList()
        if (end < start || end - start >= MAX_RANGE_SPAN) return emptyList()
        val width = match.groupValues[1].length
        return (start..end).map { value ->
            token.replaceRange(match.range, value.toString().padStart(width, '0'))
        }
    }

    private fun validHttpUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    companion object {
        private val WHITESPACE = Regex("\\s+")
        private const val MAX_RANGE_SPAN = 1_000
        fun parse(text: String): LinkBatch = MultiLinkBatchParser().parse(text)
    }
}
