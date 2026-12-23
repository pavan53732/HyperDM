package com.hyperdm.media.detection

import java.net.URI

class SnifferSkipRules(settings: DetectionSettings) {

    private val skipExtensions: Set<String>
    private val allowExtensions: Set<String>
    private val skipContentTypes: List<String>
    private val allowContentTypes: List<String>

    init {
        val extensions = settings.skipExtensions.map(::normalizeExtensionEntry).filter { it.isNotEmpty() }
        skipExtensions = extensions.filterNot { it.startsWith("!") }.toSet()
        allowExtensions = extensions.filter { it.startsWith("!") }.map { it.substring(1) }.map(::normalizeExtensionEntry).toSet()
        val types = settings.skipContentTypes.map(::normalizeContentTypeEntry).filter { it.isNotEmpty() }
        skipContentTypes = types.filterNot { it.startsWith("!") }
        allowContentTypes = types.filter { it.startsWith("!") }.map { it.substring(1) }
    }

    fun shouldSkip(url: String, contentType: String?): Boolean {
        val extension = extensionOf(url)
        if (extension != null && extension in allowExtensions) return false
        if (extension != null && extension in skipExtensions) return true
        val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (type.isEmpty()) return false
        if (allowContentTypes.any { matchesContentType(type, it) }) return false
        return skipContentTypes.any { matchesContentType(type, it) }
    }

    companion object {
        fun extensionOf(url: String): String? {
            val withoutFragment = url.substringBefore('#')
            val withoutQuery = withoutFragment.substringBefore('?')
            val path = runCatching { URI(withoutQuery).rawPath }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: withoutQuery
            val last = path.substringAfterLast('/')
            val dot = last.lastIndexOf('.')
            if (dot <= 0 || dot == last.length - 1) return null
            val ext = last.substring(dot + 1).lowercase()
            return ext.takeIf { it.length <= 8 && it.all(Char::isLetterOrDigit) }
        }

        internal fun matchesContentType(base: String, entry: String): Boolean {
            val p = entry.trim().lowercase()
            if (p.isEmpty() || p.startsWith("!")) return false
            if (p == "*/*" || p == "*") return true
            return when {
                p.endsWith("/*") -> base.startsWith(p.dropLast(1))
                p.endsWith("/") -> base.startsWith(p)
                else -> base == p
            }
        }
    }
}
