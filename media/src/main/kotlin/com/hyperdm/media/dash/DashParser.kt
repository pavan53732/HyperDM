package com.hyperdm.media.dash

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import kotlin.math.roundToLong

/**
 * Pure, DOM-based DASH MPD parser. It produces a syntactic model only; authorization is applied
 * separately by [DashAnalyzer]. Relative references are resolved against the effective `BaseURL`
 * chain ending at the MPD's own URI. Malformed content is rejected with a typed
 * [DashRejectedException]. The parser hardens against XXE: DOCTYPE declarations, external
 * entities, and external schemas are all forbidden.
 */
object DashParser {

    /** Parses an MPD. [uri] is the absolute URI the text was fetched from. */
    fun parse(text: String, uri: String? = null): DashMpd {
        val root = parseXml(text) ?: throw reject(DashRejectionReason.NOT_MPD, "content is not well-formed XML")
        if (!isMpd(root)) throw reject(DashRejectionReason.NOT_MPD, "root element is not MPD")

        val type = attr(root, "type")
        val mediaPresentationDurationMs = attr(root, "mediaPresentationDuration")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "mediaPresentationDuration is not a supported ISO-8601 duration")
        }
        val minBufferTimeMs = attr(root, "minBufferTime")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "minBufferTime is not a supported ISO-8601 duration")
        }
        val mpdBase = baseUrl(root)

        val periods = children(root, "Period").map { period(it, uri, mpdBase) }
        if (periods.isEmpty()) throw reject(DashRejectionReason.EMPTY_MPD, "no Period elements")
        return DashMpd(uri, type, mediaPresentationDurationMs, minBufferTimeMs, periods)
    }

    // ------------------------------------------------------------------ document walk

    private fun period(node: Element, mpdUri: String?, mpdBase: String?): DashPeriod {
        val id = attr(node, "id")
        val startMs = attr(node, "start")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "Period start is not a supported duration")
        }
        val durationMs = attr(node, "duration")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "Period duration is not a supported duration")
        }
        val base = resolveChain(mpdUri, listOf(mpdBase, baseUrl(node)))
        val periodTemplate = children(node, "SegmentTemplate").firstOrNull()?.let { template(it) }
        val adaptationSets = children(node, "AdaptationSet").map {
            adaptationSet(it, mpdUri, base, periodTemplate)
        }
        return DashPeriod(id, startMs, durationMs, base, adaptationSets)
    }

    private fun adaptationSet(
        node: Element,
        mpdUri: String?,
        periodBase: String?,
        periodTemplate: DashSegmentInfo.Template?,
    ): DashAdaptationSet {
        val base = resolveChain(periodBase, listOf(baseUrl(node)))
        val ownInfo = segmentInfo(node) ?: periodTemplate
        val representations = children(node, "Representation").map {
            representation(
                it,
                base,
                ownInfo,
                attr(node, "codecs"),
                attr(node, "mimeType"),
                contentProtection(node),
            )
        }
        return DashAdaptationSet(
            id = attr(node, "id"),
            contentType = attr(node, "contentType")?.lowercase(),
            mimeType = attr(node, "mimeType"),
            codecs = attr(node, "codecs"),
            lang = attr(node, "lang"),
            baseUrl = base,
            contentProtection = contentProtection(node),
            segmentInfo = ownInfo,
            representations = representations,
        )
    }

    private fun representation(
        node: Element,
        asBase: String?,
        inheritedInfo: DashSegmentInfo?,
        asCodecs: String?,
        asMimeType: String?,
        asContentProtection: List<String>,
    ): DashRepresentation {
        val bandwidth = attr(node, "bandwidth")?.toLongOrNull()
            ?: throw reject(DashRejectionReason.MALFORMED, "bandwidth must be an integer")
        if (bandwidth < 0L) throw reject(DashRejectionReason.MALFORMED, "bandwidth must be non-negative")
        return DashRepresentation(
            id = attr(node, "id"),
            bandwidth = bandwidth,
            width = intAttr(node, "width"),
            height = intAttr(node, "height"),
            frameRate = doubleAttr(node, "frameRate"),
            codecs = attr(node, "codecs") ?: asCodecs,
            mimeType = attr(node, "mimeType") ?: asMimeType,
            baseUrl = resolveChain(asBase, listOf(baseUrl(node))),
            segmentInfo = segmentInfo(node) ?: inheritedInfo,
            contentProtection = asContentProtection + contentProtection(node),
        )
    }

    // ------------------------------------------------------------------ segment sources

    private fun segmentInfo(node: Element): DashSegmentInfo? {
        children(node, "SegmentList").firstOrNull()?.let { return segmentList(it) }
        children(node, "SegmentTemplate").firstOrNull()?.let { return template(it) }
        return null
    }

    private fun segmentList(node: Element): DashSegmentInfo.SegmentList {
        if (children(node, "SegmentTimeline").isNotEmpty()) {
            throw reject(DashRejectionReason.MALFORMED, "SegmentList with SegmentTimeline is not supported")
        }
        val initialization = children(node, "Initialization").firstOrNull()?.let {
            val sourceUrl = attr(it, "sourceURL")
                ?: throw reject(DashRejectionReason.MALFORMED, "Initialization is missing sourceURL")
            DashInitSegment(sourceUrl, rangeAttr(it, "range"))
        }
        val segments = children(node, "SegmentURL").map {
            val media = attr(it, "media")
                ?: throw reject(DashRejectionReason.MALFORMED, "SegmentURL is missing media")
            DashSegmentRef(media, rangeAttr(it, "mediaRange"))
        }
        return DashSegmentInfo.SegmentList(initialization, segments)
    }

    private fun template(node: Element): DashSegmentInfo.Template {
        val media = attr(node, "media")
            ?: throw reject(DashRejectionReason.MALFORMED, "SegmentTemplate is missing media")
        val startNumber = longAttr(node, "startNumber") ?: 1L
        if (startNumber < 0L) {
            throw reject(DashRejectionReason.MALFORMED, "startNumber must be non-negative")
        }
        val durationMs = attr(node, "duration")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "SegmentTemplate duration is not a supported duration")
        }
        val timeline = children(node, "SegmentTimeline").firstOrNull()?.let { timeline(it) }
        val presentationTimeOffsetMs = attr(node, "presentationTimeOffset")?.let {
            isoDurationToMs(it) ?: throw reject(DashRejectionReason.MALFORMED, "presentationTimeOffset is not a supported duration")
        } ?: 0L
        return DashSegmentInfo.Template(
            initializationTemplate = attr(node, "initialization"),
            mediaTemplate = media,
            startNumber = startNumber,
            durationMs = durationMs,
            timeline = timeline,
            presentationTimeOffsetMs = presentationTimeOffsetMs,
        )
    }

    private fun timeline(node: Element): List<DashTimelineEntry> {
        var runningStart: Long? = null
        return children(node, "S").map { entry ->
            val t = attr(entry, "t")?.let {
                it.toLongOrNull()
                    ?: throw reject(DashRejectionReason.MALFORMED, "timeline t is not a supported duration")
            }
            val d = attr(entry, "d")?.let {
                it.toLongOrNull()
                    ?: throw reject(DashRejectionReason.MALFORMED, "timeline d is not a supported duration")
            } ?: throw reject(DashRejectionReason.MALFORMED, "timeline entry is missing d")
            if (d <= 0L) throw reject(DashRejectionReason.MALFORMED, "timeline d must be positive")
            val r = longAttr(entry, "r") ?: 0L
            if (r < -1L) throw reject(DashRejectionReason.MALFORMED, "timeline r must be >= -1")
            val start = t ?: runningStart
                ?: throw reject(DashRejectionReason.MALFORMED, "the first timeline entry must declare t")
            runningStart = start + d * (r + 1L)
            DashTimelineEntry(start, d, r.toInt())
        }
    }

    // ------------------------------------------------------------------ base URL/URI helpers

    /**
     * Resolves [parts] in order against [base] (the MPD's own URI). Each non-null part is
     * resolved against the accumulated result, so an absolute part restarts the chain. Returns
     * the final effective base, or null when nothing is resolvable.
     */
    private fun resolveChain(base: String?, parts: List<String?>): String? {
        var acc = base
        for (part in parts) {
            if (part == null) continue
            acc = resolve(acc, part, "BaseURL")
        }
        return acc
    }

    /**
     * Resolves [ref] against [base]. Absolute HTTP(S) references pass through unchanged,
     * including their query strings and fragments. A null base requires absolute references.
     */
    private fun resolve(base: String?, ref: String, what: String): String {
        if (ref.isEmpty()) throw reject(DashRejectionReason.MALFORMED, "$what is empty")
        if (ref.startsWith("?")) {
            return (base ?: throw reject(DashRejectionReason.MALFORMED, "$what is relative but the MPD URI is unknown"))
                .substringBefore('?') + ref
        }
        if (ref.startsWith("#")) {
            return (base ?: throw reject(DashRejectionReason.MALFORMED, "$what is relative but the MPD URI is unknown"))
                .substringBefore('#') + ref
        }
        val parsed = try {
            URI(ref)
        } catch (_: URISyntaxException) {
            throw reject(DashRejectionReason.MALFORMED, "$what is not a valid URI")
        }
        if (parsed.isAbsolute) return ref
        val baseUri = base?.let {
            try {
                URI(it)
            } catch (_: URISyntaxException) {
                throw reject(DashRejectionReason.MALFORMED, "the base URI is invalid")
            }
        } ?: throw reject(DashRejectionReason.MALFORMED, "$what is relative but the MPD URI is unknown")
        val resolved = try {
            baseUri.resolve(parsed)
        } catch (_: IllegalArgumentException) {
            throw reject(DashRejectionReason.MALFORMED, "$what cannot be resolved")
        }
        return resolved.toString()
    }

    // ------------------------------------------------------------------ XML plumbing

    private fun parseXml(text: String): Element? {
        val builder = newSecureBuilder() ?: return null
        return try {
            builder.parse(InputSource(StringReader(text.removePrefix("\uFEFF")))).documentElement
        } catch (_: SAXException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun newSecureBuilder(): DocumentBuilder? = try {
        val factory = DocumentBuilderFactory.newInstance()
        // Hardening: forbid DOCTYPEs, external entities, and external schemas.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        factory.newDocumentBuilder()
    } catch (_: ParserConfigurationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun isMpd(node: Element): Boolean {
        val tag = node.tagName
        return tag == "MPD" || tag.endsWith(":MPD")
    }

    private fun children(node: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        val nodes = node.childNodes
        for (i in 0 until nodes.length) {
            val child = nodes.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val el = child as Element
                if (el.tagName == name || el.tagName.endsWith(":$name")) out += el
            }
        }
        return out
    }

    private fun baseUrl(node: Element): String? =
        children(node, "BaseURL").firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun contentProtection(node: Element): List<String> =
        children(node, "ContentProtection").mapNotNull { attr(it, "schemeIdUri") }

    private fun attr(node: Element, name: String): String? =
        node.getAttribute(name).takeIf { it.isNotEmpty() }?.trim()

    private fun longAttr(node: Element, name: String): Long? =
        attr(node, name)?.let { s ->
            s.toLongOrNull() ?: throw reject(DashRejectionReason.MALFORMED, "$name must be an integer")
        }

    private fun intAttr(node: Element, name: String): Int? =
        attr(node, name)?.let { s ->
            s.toIntOrNull() ?: throw reject(DashRejectionReason.MALFORMED, "$name must be an integer")
        }

    private fun doubleAttr(node: Element, name: String): Double? =
        attr(node, name)?.let { s ->
            s.toDoubleOrNull() ?: throw reject(DashRejectionReason.MALFORMED, "$name must be a number")
        }

    /** Parses a `START-END` range attribute into [DashByteRange]. */
    private fun rangeAttr(node: Element, name: String): DashByteRange? {
        val raw = attr(node, name) ?: return null
        val parts = raw.split('-')
        if (parts.size != 2) {
            throw reject(DashRejectionReason.MALFORMED, "$name must be START-END")
        }
        val start = parts[0].trim().toLongOrNull()
            ?: throw reject(DashRejectionReason.MALFORMED, "$name start must be an integer")
        val end = parts[1].trim().toLongOrNull()
            ?: throw reject(DashRejectionReason.MALFORMED, "$name end must be an integer")
        if (start < 0L || end < start) {
            throw reject(DashRejectionReason.MALFORMED, "$name range is invalid")
        }
        return DashByteRange(start, end - start + 1L)
    }

    /**
     * Parses an ISO-8601 duration (`P[nD]T[nH][nM][nS]`) into milliseconds. Returns null when
     * the string is not a duration or uses units (years/months) that cannot be converted to a
     * fixed number of milliseconds.
     */
    private fun isoDurationToMs(raw: String): Long? {
        val s = raw.trim()
        if (!s.startsWith("P")) return null
        var i = 1
        var inTime = false
        var sawComponent = false
        var seconds = 0.0
        while (i < s.length) {
            if (s[i] == 'T') {
                inTime = true
                i++
                continue
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i == start) return null
            val number = s.substring(start, i).toDoubleOrNull() ?: return null
            if (i >= s.length) return null
            when (s[i]) {
                'Y' -> {
                    // Years have no fixed millisecond length; treat as unknown.
                    return null
                }
                'D' -> if (!inTime) {
                    seconds += number * 86400.0
                    sawComponent = true
                } else return null
                'H' -> if (inTime) {
                    seconds += number * 3600.0
                    sawComponent = true
                } else return null
                'M' -> if (inTime) {
                    seconds += number * 60.0
                    sawComponent = true
                } else return null
                'S' -> if (inTime) {
                    seconds += number
                    sawComponent = true
                } else return null
                else -> return null
            }
            i++
        }
        if (!sawComponent) return null
        return (seconds * 1000.0).roundToLong()
    }

    private fun reject(reason: DashRejectionReason, detail: String) = DashRejectedException(reason, detail)
}
