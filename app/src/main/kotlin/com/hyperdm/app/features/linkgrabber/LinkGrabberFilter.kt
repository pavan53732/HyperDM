package com.hyperdm.app.features.linkgrabber

/**
 * Pure filter engine for Link Grabber lists. All matching is deterministic and JVM-testable.
 */
object LinkGrabberFilter {

    fun parseRuleLines(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun parseExtensionRules(text: String): Pair<Set<String>, Set<String>> {
        val include = LinkedHashSet<String>()
        val exclude = LinkedHashSet<String>()
        text.split(',', ' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }.forEach { raw ->
            if (raw.startsWith("!")) {
                val ext = raw.drop(1).trim().removePrefix(".").lowercase()
                if (ext.isNotEmpty()) exclude += ext
            } else {
                val ext = raw.removePrefix(".").lowercase()
                if (ext.isNotEmpty()) include += ext
            }
        }
        return include to exclude
    }

    /** A filter is valid only when ranges are ordered and regex (if enabled/non-blank) compiles. */
    fun isFilterValid(config: LinkGrabberConfig): Boolean {
        val sizeOk = (config.minSizeBytes == null || config.minSizeBytes >= 0) &&
            (config.maxSizeBytes == null || config.maxSizeBytes >= 0) &&
            (config.minSizeBytes == null || config.maxSizeBytes == null || config.minSizeBytes <= config.maxSizeBytes)
        val durationOk = (config.minDurationSeconds == null || config.minDurationSeconds >= 0) &&
            (config.maxDurationSeconds == null || config.maxDurationSeconds >= 0) &&
            (config.minDurationSeconds == null || config.maxDurationSeconds == null ||
                config.minDurationSeconds <= config.maxDurationSeconds)
        val regexOk = if (config.useRegex && config.regexQuery.isNotBlank()) {
            runCatching { Regex(config.regexQuery) }.isSuccess
        } else true
        return sizeOk && durationOk && regexOk
    }

    /**
     * Decides whether [link] passes all include, skip, filename, regex, extension, type, size,
     * time (duration), and existing-file rules.
     */
    fun matches(
        link: GrabbedLink,
        config: LinkGrabberConfig,
        existingFileNamesLower: Set<String> = emptySet(),
    ): Boolean {
        if (!isFilterValid(config)) return false

        // Include rules: when non-empty, at least one must match.
        val includeRules = parseRuleLines(config.includeRulesText)
        if (includeRules.isNotEmpty() && includeRules.none { matchesRule(link.url, link.fileName, it) }) {
            return false
        }

        // "Skip if url" (2.6.15): any matching rule excludes immediately.
        val skipRules = parseRuleLines(config.skipUrlRulesText)
        if (skipRules.any { matchesRule(link.url, link.fileName, it) }) return false

        // "Skip if file exists" (2.6.15).
        if (config.skipIfFileExists && link.fileName.lowercase() in existingFileNamesLower) return false

        // Type filter.
        if (config.kinds.isNotEmpty() && link.kind !in config.kinds) return false

        // Extension include/exclude with `!` negation (2.6.5).
        if (config.extensionRulesText.isNotBlank()) {
            val (includeExt, excludeExt) = parseExtensionRules(config.extensionRulesText)
            val ext = link.extension.lowercase()
            if (excludeExt.isNotEmpty() && ext in excludeExt) return false
            if (includeExt.isNotEmpty() && ext !in includeExt) return false
        }

        // Filename search: space-separated terms, all must match, `!term` must not match.
        val terms = config.fileNameQuery.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val lowerName = link.fileName.lowercase()
        for (term in terms) {
            if (term.startsWith("!") && term.length > 1) {
                if (lowerName.contains(term.drop(1).lowercase())) return false
            } else if (!lowerName.contains(term.lowercase())) {
                return false
            }
        }

        // Regex search (applies to filename and URL).
        if (config.useRegex && config.regexQuery.isNotBlank()) {
            val regex = Regex(config.regexQuery)
            if (!regex.containsMatchIn(link.fileName) && !regex.containsMatchIn(link.url)) return false
        }

        // Size filter (2.6.18). When a size bound is set, links without known size do not match.
        config.minSizeBytes?.let { min -> if (link.sizeBytes == null || link.sizeBytes < min) return false }
        config.maxSizeBytes?.let { max -> if (link.sizeBytes == null || link.sizeBytes > max) return false }

        // Minimum/maximum media time filter (2.6.18 / v15.6).
        config.minDurationSeconds?.let { min ->
            if (link.durationSeconds == null || link.durationSeconds < min) return false
        }
        config.maxDurationSeconds?.let { max ->
            if (link.durationSeconds == null || link.durationSeconds > max) return false
        }

        return true
    }

    fun apply(
        links: List<GrabbedLink>,
        config: LinkGrabberConfig,
        existingFileNames: Collection<String> = emptyList(),
    ): List<GrabbedLink> {
        val existingLower = existingFileNames.mapTo(HashSet()) { it.lowercase() }
        return links.filter { matches(it, config, existingLower) }
    }

    /** Newline-separated URLs for export (2.6.14). */
    fun exportLinks(links: List<GrabbedLink>): String =
        links.joinToString("\n") { it.url }

    /** Distinct discovered page URLs for "Export page links" (2.6.14 / v17.0). */
    fun exportPageLinks(links: List<GrabbedLink>, sourcePages: Collection<String> = emptyList()): String {
        val out = LinkedHashSet<String>()
        sourcePages.mapNotNullTo(out) { LinkUrlParser.normalize(it) }
        links.forEach { link ->
            if (link.kind == LinkKind.WEB_PAGE) out += link.url else link.sourcePageUrl?.let {
                LinkUrlParser.normalize(it)?.let(out::add)
            }
        }
        return out.joinToString("\n")
    }

    /** Plain substring (case-insensitive), `*` wildcard glob, or `/regex/` pattern. */
    fun matchesRule(url: String, fileName: String, rawRule: String): Boolean {
        val rule = rawRule.trim()
        if (rule.isEmpty()) return false
        val haystack = "$url $fileName"
        if (rule.length >= 2 && rule.startsWith('/') && rule.endsWith('/')) {
            return runCatching { Regex(rule.substring(1, rule.length - 1), RegexOption.IGNORE_CASE).containsMatchIn(haystack) }
                .getOrDefault(false)
        }
        if ('*' in rule) {
            val pattern = rule.split('*').joinToString(".*") { Regex.escape(it) }
            return Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(haystack)
        }
        return haystack.contains(rule, ignoreCase = true)
    }
}

/** Cloud link recognition for Google Drive and MEGA links pasted into Grabber (2.6.16). */
object CloudLinkParser {
    enum class Provider { GOOGLE_DRIVE, MEGA }
    enum class ResourceType { FILE, FOLDER }

    data class CloudLink(
        val provider: Provider,
        val type: ResourceType,
        val id: String,
        val decryptionKey: String? = null,
        val directDownloadUrl: String? = null,
        val originalUrl: String,
    )

    fun parse(rawUrl: String): CloudLink? {
        val url = LinkUrlParser.normalize(rawUrl) ?: rawUrl.trim()
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()

        if (host == "drive.google.com" || host.endsWith(".drive.google.com")) {
            val fileMatch = Regex("""^/file/d/([a-zA-Z0-9_-]+)""").find(path)
            if (fileMatch != null) {
                val id = fileMatch.groupValues[1]
                return CloudLink(
                    provider = Provider.GOOGLE_DRIVE,
                    type = ResourceType.FILE,
                    id = id,
                    directDownloadUrl = "https://drive.google.com/uc?export=download&id=$id",
                    originalUrl = url,
                )
            }
            val folderMatch = Regex("""^/drive/(?:u/\d+/)?folders/([a-zA-Z0-9_-]+)""").find(path)
            if (folderMatch != null) {
                return CloudLink(
                    provider = Provider.GOOGLE_DRIVE,
                    type = ResourceType.FOLDER,
                    id = folderMatch.groupValues[1],
                    originalUrl = url,
                )
            }
            if (path.startsWith("/open")) {
                val id = uri.query?.split('&')?.firstOrNull { it.startsWith("id=") }?.substringAfter("id=")
                if (!id.isNullOrBlank()) {
                    return CloudLink(
                        provider = Provider.GOOGLE_DRIVE,
                        type = ResourceType.FILE,
                        id = id,
                        directDownloadUrl = "https://drive.google.com/uc?export=download&id=$id",
                        originalUrl = url,
                    )
                }
            }
        }

        if (host == "mega.nz" || host.endsWith(".mega.nz") || host == "mega.io") {
            val filePath = Regex("""^/(?:file|embed)/([a-zA-Z0-9_-]{6,})""").find(path)
            val folderPath = Regex("""^/folder/([a-zA-Z0-9_-]{6,})""").find(path)
            val legacy = path == "/#!" || path.startsWith("/#!")
            val frag = uri.rawFragment.orEmpty()
            if (filePath != null) {
                return CloudLink(
                    provider = Provider.MEGA,
                    type = ResourceType.FILE,
                    id = filePath.groupValues[1],
                    decryptionKey = frag.takeIf { it.isNotBlank() },
                    originalUrl = url,
                )
            }
            if (folderPath != null) {
                return CloudLink(
                    provider = Provider.MEGA,
                    type = ResourceType.FOLDER,
                    id = folderPath.groupValues[1],
                    decryptionKey = frag.takeIf { it.isNotBlank() },
                    originalUrl = url,
                )
            }
            if (legacy) {
                val tokens = frag.removePrefix("!").split('!')
                val id = tokens.getOrNull(0).orEmpty()
                val key = tokens.getOrNull(1)
                val isFolder = key.orEmpty().startsWith("F") || path.contains("folder")
                if (id.isNotEmpty()) {
                    return CloudLink(
                        provider = Provider.MEGA,
                        type = if (isFolder) ResourceType.FOLDER else ResourceType.FILE,
                        id = id,
                        decryptionKey = key,
                        originalUrl = url,
                    )
                }
            }
        }
        return null
    }
}
