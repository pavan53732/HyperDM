package com.hyperdm.app.features.linkgrabber

/**
 * Lightweight pure-JVM HTML link and metadata extractor for Link Grabber. Handles `<base href>`,
 * relative URL resolution, `srcset`, lazy-load `data-src`/`data-href`, anchor text, `<title>`,
 * OpenGraph media tags, and bare http(s) URLs embedded in scripts.
 */
object PageLinkExtractor {

    data class ExtractedPage(
        val title: String?,
        val baseUrl: String,
        val links: LinkedHashMap<String, String?>,
        val isHtml: Boolean,
    )

    private val TAG_RE = Regex("""<(base|a|area|link|img|source|video|audio|iframe|meta)\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val ATTR_RE = Regex(
        """([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""",
    )
    private val TITLE_RE = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ANCHOR_TEXT_RE = Regex(
        """<a\b([^>]*)>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SRCSET_CANDIDATE = Regex("""(?:^|,)\s*(\S+)""")

    fun isHtmlMime(mimeType: String?): Boolean {
        val m = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return m.isEmpty() || m == "text/html" || m == "application/xhtml+xml" || m == "text/plain"
    }

    fun extract(html: String, documentUrl: String, contentType: String? = "text/html"): ExtractedPage {
        val effectiveContentType = contentType?.substringBefore(';')?.trim()?.lowercase()
        val htmlLike = isHtmlMime(effectiveContentType) || html.trimStart().startsWith("<")
        if (!htmlLike) return ExtractedPage(null, documentUrl, linkedMapOf(), false)

        val cleanHtml = html
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")

        var baseUrl = documentUrl
        val title = TITLE_RE.find(cleanHtml)?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), "")
            ?.trim()?.take(300)?.takeIf { it.isNotEmpty() }

        val links = LinkedHashMap<String, String?>()
        val attrByTag = mutableListOf<Pair<String, Map<String, String>>>()
        for (match in TAG_RE.findAll(cleanHtml)) {
            val tag = match.groupValues[1].lowercase()
            val attrs = parseAttrs(match.groupValues[2])
            attrByTag += tag to attrs
            if (tag == "base") {
                val href = attrs["href"]?.let { LinkUrlParser.resolve(documentUrl, it) }
                if (href != null) baseUrl = href
            }
        }

        fun add(raw: String?, anchorText: String? = null) {
            val resolved = LinkUrlParser.resolve(baseUrl, raw?.trim()) ?: return
            if (resolved !in links || (links[resolved].isNullOrBlank() && !anchorText.isNullOrBlank())) {
                links[resolved] = cleanText(anchorText)?.take(200)?.takeIf { it.isNotEmpty() }
            }
        }

        for ((tag, attrs) in attrByTag) {
            when (tag) {
                "a", "area" -> add(attrs["href"])
                "link" -> add(attrs["href"])
                "img", "source", "video", "audio", "iframe" -> {
                    add(attrs["src"])
                    add(attrs["poster"])
                    add(attrs["data-src"])
                    add(attrs["data-href"])
                    add(attrs["data-video"])
                    add(attrs["data-url"])
                    attrs["srcset"]?.let { srcset ->
                        for (entry in srcset.split(',')) {
                            val candidate = entry.trim().split(Regex("\\s+")).firstOrNull()
                            add(candidate)
                        }
                    }
                }
                "meta" -> {
                    val prop = (attrs["property"] ?: attrs["name"]).orEmpty().lowercase()
                    if (prop.startsWith("og:video") || prop.startsWith("og:audio") || prop.startsWith("og:image") ||
                        prop == "og:url" || prop.startsWith("twitter:player:stream") || prop == "twitter:image"
                    ) {
                        add(attrs["content"])
                    }
                }
            }
        }

        // Anchor inner text to enrich filename/page-title labels.
        for (m in ANCHOR_TEXT_RE.findAll(cleanHtml)) {
            val href = parseAttrs(m.groupValues[1])["href"] ?: continue
            val resolved = LinkUrlParser.resolve(baseUrl, href) ?: continue
            val inner = cleanText(m.groupValues[2]).take(200)
            if (inner.isNotEmpty() && links[resolved].isNullOrBlank()) links[resolved] = inner
        }

        // Also pick up bare absolute URLs inside inline scripts (dynamic video/embed URLs).
        LinkUrlParser.extractLinks(cleanHtml).forEach { add(it) }

        return ExtractedPage(title, baseUrl, links, true)
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (m in ATTR_RE.findAll(raw)) {
            val key = m.groupValues[1].lowercase()
            val value = when {
                m.groups[2] != null -> m.groupValues[2]
                m.groups[3] != null -> m.groupValues[3]
                else -> m.groupValues[4]
            }
            map[key] = LinkUrlParser.decodeHtmlEntities(value)
        }
        return map
    }

    private fun cleanText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return LinkUrlParser.decodeHtmlEntities(raw.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
