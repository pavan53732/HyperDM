package com.hyperdm.app.features.linkgrabber

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

data class FetchedResource(
    val requestedUrl: String,
    val finalUrl: String,
    val contentType: String?,
    val contentDisposition: String?,
    val contentLength: Long?,
    val lastModifiedEpochMs: Long?,
    val statusCode: Int,
    val bodyText: String?,
) {
    val isHtml: Boolean
        get() {
            val ct = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (ct.isNotEmpty()) return ct == "text/html" || ct == "application/xhtml+xml" || ct == "text/plain"
            return bodyText?.trimStart()?.startsWith("<") == true
        }
}

fun interface GrabberPageFetcher {
    suspend fun fetch(url: String, maxBytes: Long, probeOnly: Boolean): FetchedResource?
}

/** Shared-HttpClient-backed fetcher with scoped credentials and coroutine-cancellable sockets. */
class HttpClientGrabberFetcher(private val httpClient: HttpClient) : GrabberPageFetcher {

    override suspend fun fetch(url: String, maxBytes: Long, probeOnly: Boolean): FetchedResource? {
        val clean = LinkUrlParser.normalize(url) ?: return null
        return try {
            httpClient.withTransferResponse(
                ctx = RequestContext(url = clean),
                offset = 0,
                rangeLength = if (probeOnly) 1L else null,
            ) { response ->
                val body = response.body
                val ct = response.header("Content-Type")?.lowercase().orEmpty()
                val text = if (!probeOnly && body != null && maxBytes > 0 &&
                    (ct.contains("html") || ct.contains("xml") || ct.startsWith("text/") || ct.isEmpty())
                ) {
                    val limit = maxBytes.coerceAtMost(MAX_PAGE_BYTES)
                    val bytes = readLimited(body.byteStream(), limit)
                    String(bytes, charsetFor(response.header("Content-Type")))
                } else null
                val headers = response.headers.toMap()
                FetchedResource(
                    requestedUrl = clean,
                    finalUrl = response.request.url.toString(),
                    contentType = response.header("Content-Type"),
                    contentDisposition = response.header("Content-Disposition"),
                    contentLength = parseContentRangeTotal(response.header("Content-Range"))
                        ?: body?.contentLength()?.takeIf { it >= 0 }
                        ?: response.header("Content-Length")?.toLongOrNull(),
                    lastModifiedEpochMs = headers.entries.firstOrNull {
                        it.key.equals("Last-Modified", ignoreCase = true)
                    }?.value?.let(::parseHttpDate),
                    statusCode = response.code,
                    bodyText = text,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (total < max) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), max - total).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun charsetFor(contentType: String?): Charset {
        val label = contentType?.split(';')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')?.trim()?.trim('"')
        return runCatching { if (label.isNullOrBlank()) StandardCharsets.UTF_8 else Charset.forName(label) }
            .getOrDefault(StandardCharsets.UTF_8)
    }

    companion object {
        const val MAX_PAGE_BYTES: Long = 3L * 1024L * 1024L

        fun parseContentRangeTotal(value: String?): Long? {
            if (value.isNullOrBlank()) return null
            return value.substringAfter('/', "").trim().toLongOrNull()?.takeIf { it >= 0 }
        }

        fun parseHttpDate(value: String): Long? = runCatching {
            val formats = listOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
            )
            for (f in formats) {
                val sdf = java.text.SimpleDateFormat(f, java.util.Locale.US)
                sdf.isLenient = false
                val d = runCatching { sdf.parse(value) }.getOrNull()
                if (d != null) return@runCatching d.time
            }
            null
        }.getOrNull()
    }
}

/**
 * Coroutine Link Grabber scanner with recursion depth and thread cap, cancellation, dedup, and
 * metadata probing.
 *
 * The [Semaphore] permit is held ONLY around individual network `fetch` calls (never across page
 * parsing or child coroutines) so nested page→probe scheduling can never starve itself.
 */
class LinkGrabberEngine(
    private val fetcher: GrabberPageFetcher,
    private val maxPagesPerScan: Int = DEFAULT_MAX_PAGES,
    private val maxPagesPerLevel: Int = DEFAULT_LEVEL_PAGES,
) {

    data class Progress(
        val pagesScanned: Int = 0,
        val pagesQueued: Int = 0,
        val currentDepth: Int = 0,
        val linksFound: Int = 0,
        val activeFetches: Int = 0,
    )

    suspend fun scan(
        seedUrls: List<String>,
        config: LinkGrabberConfig,
        existingFileNames: Collection<String> = emptyList(),
        onBatch: (List<GrabbedLink>, Collection<String> /*new page links*/) -> Unit,
        onProgress: (Progress) -> Unit = {},
    ) = coroutineScope {
        val maxDepth = config.sanitizedDepth
        val semaphore = Semaphore(config.sanitizedThreadCount)
        val visitedPages = ConcurrentHashMap.newKeySet<String>()
        val emittedLinks = ConcurrentHashMap.newKeySet<String>()
        val knownPageLinks = ConcurrentHashMap.newKeySet<String>()
        val activeFetches = AtomicInteger(0)
        val pagesScanned = AtomicInteger(0)

        suspend fun boundedFetch(url: String, maxBytes: Long, probeOnly: Boolean): FetchedResource? {
            coroutineContext.ensureActive()
            activeFetches.incrementAndGet()
            return try {
                semaphore.withPermit { fetcher.fetch(url, maxBytes, probeOnly) }
            } finally {
                activeFetches.decrementAndGet()
            }
        }

        fun emitProgress(depth: Int, queued: Int) {
            onProgress(
                Progress(
                    pagesScanned = pagesScanned.get(),
                    pagesQueued = queued,
                    currentDepth = depth,
                    linksFound = emittedLinks.size,
                    activeFetches = activeFetches.get(),
                ),
            )
        }

        val seeds = LinkedHashSet<String>()
        val immediate = ArrayList<GrabbedLink>()
        for (raw in seedUrls) {
            coroutineContext.ensureActive()
            val cloud = CloudLinkParser.parse(raw)
            if (cloud != null && cloud.provider == CloudLinkParser.Provider.GOOGLE_DRIVE &&
                cloud.type == CloudLinkParser.ResourceType.FILE && cloud.directDownloadUrl != null
            ) {
                if (emittedLinks.add(cloud.directDownloadUrl)) {
                    immediate += GrabbedLink(
                        url = cloud.directDownloadUrl,
                        fileName = "drive_${cloud.id}",
                        kind = LinkKind.OTHER,
                        sourcePageUrl = cloud.originalUrl,
                        depth = 0,
                    )
                }
            }
            LinkUrlParser.normalize(raw)?.let { seeds += it }
        }
        if (immediate.isNotEmpty()) onBatch(immediate, emptyList())

        var frontier = seeds.take(maxPagesPerScan).toList()
        var depth = 0
        val existingLower = existingFileNames.map { it.lowercase() }.toSet()

        while (frontier.isNotEmpty() && depth <= maxDepth) {
            coroutineContext.ensureActive()
            val levelUrls = frontier.filter { visitedPages.add(it) }.take(maxPagesPerLevel)
            if (levelUrls.isEmpty()) break

            val nextFrontier = Collections.synchronizedList(mutableListOf<String>())
            val pageLinksBatch = Collections.synchronizedList(mutableListOf<String>())

            coroutineScope {
                levelUrls.map { pageUrl ->
                    async {
                        coroutineContext.ensureActive()
                        val page = boundedFetch(pageUrl, MAX_PAGE_BYTES, probeOnly = false)
                        pagesScanned.incrementAndGet()
                        emitProgress(depth, frontier.size)
                        try {
                            if (page != null && page.bodyText != null && page.isHtml) {
                                val extracted = PageLinkExtractor.extract(page.bodyText, page.finalUrl, page.contentType)
                                val candidates = extracted.links.entries.toList()
                                val foundBatch = Collections.synchronizedList(mutableListOf<GrabbedLink>())

                                candidates.chunked(24).forEach { chunk ->
                                    chunk.map { (candidateUrl, anchorText) ->
                                        async {
                                            val found = buildLink(
                                                candidateUrl = candidateUrl,
                                                anchorText = anchorText,
                                                sourceUrl = extracted.baseUrl,
                                                pageTitle = extracted.title,
                                                depth = depth,
                                                config = config,
                                                existingLower = existingLower,
                                                ::boundedFetch,
                                            )
                                            if (found != null && emittedLinks.add(found.url)) {
                                                foundBatch += found
                                            }
                                        }
                                    }.awaitAll()
                                }
                                if (foundBatch.isNotEmpty()) onBatch(foundBatch.toList(), emptyList())

                                for ((candidateUrl, _) in extracted.links) {
                                    val ext = GrabbedLink.extractExtension(candidateUrl)
                                    val kind = LinkKindClassifier.fromExtensionOrMime(ext)
                                    if (kind == LinkKind.WEB_PAGE || kind == LinkKind.OTHER) {
                                        if (knownPageLinks.add(candidateUrl)) pageLinksBatch += candidateUrl
                                        val pageCandidate = GrabbedLink(
                                            url = candidateUrl,
                                            fileName = LinkFileNameResolver.fromUrl(candidateUrl),
                                            kind = LinkKind.WEB_PAGE,
                                            sourcePageUrl = extracted.baseUrl,
                                            pageTitle = extracted.title,
                                            depth = depth,
                                        )
                                        if (config.followWebPages && depth < maxDepth &&
                                            nextFrontier.size < maxPagesPerLevel &&
                                            LinkGrabberFilter.matches(pageCandidate, config, existingLower)
                                        ) {
                                            nextFrontier += candidateUrl
                                        }
                                    }
                                }
                            } else if (page != null) {
                                val found = metadataToLink(pageUrl, page, depth)
                                if (emittedLinks.add(found.url)) onBatch(listOf(found), emptyList())
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } finally {
                            emitProgress(depth, nextFrontier.size)
                        }
                    }
                }.awaitAll()
            }
            if (pageLinksBatch.isNotEmpty()) onBatch(emptyList(), pageLinksBatch.toList())

            depth++
            frontier = nextFrontier.distinct()
        }
    }

    private suspend fun buildLink(
        candidateUrl: String,
        anchorText: String?,
        sourceUrl: String,
        pageTitle: String?,
        depth: Int,
        config: LinkGrabberConfig,
        existingLower: Set<String>,
        fetch: suspend (String, Long, Boolean) -> FetchedResource?,
    ): GrabbedLink? {
        coroutineContext.ensureActive()
        val ext = GrabbedLink.extractExtension(candidateUrl)
        val preliminaryKind = LinkKindClassifier.fromExtensionOrMime(ext)
        val skipProbeExtensions = ext == "html" || ext == "htm" || ext == "php" || ext == "aspx" || ext == "jsp"

        val probe = if (config.probeRemoteFiles && !skipProbeExtensions) {
            fetch(candidateUrl, 0L, true)
        } else null

        val finalKind = if (preliminaryKind != LinkKind.OTHER) preliminaryKind else {
            LinkKindClassifier.fromExtensionOrMime(ext, probe?.contentType)
        }

        if (probe != null && probe.isHtml && probe.statusCode in 200..299 && finalKind == LinkKind.OTHER) {
            val pageLink = GrabbedLink(
                url = candidateUrl,
                fileName = anchorText?.takeIf { it.isNotBlank() } ?: LinkFileNameResolver.fromUrl(candidateUrl),
                kind = LinkKind.WEB_PAGE,
                mimeType = probe.contentType,
                sourcePageUrl = sourceUrl,
                pageTitle = pageTitle,
                anchorText = anchorText,
                depth = depth,
                lastModifiedEpochMs = probe.lastModifiedEpochMs,
            )
            return if (LinkGrabberFilter.matches(pageLink, config, existingLower)) pageLink else null
        }

        val link = GrabbedLink(
            url = candidateUrl,
            fileName = LinkFileNameResolver.best(candidateUrl, probe?.contentDisposition),
            kind = finalKind,
            sizeBytes = probe?.contentLength,
            mimeType = probe?.contentType,
            sourcePageUrl = sourceUrl,
            pageTitle = pageTitle,
            anchorText = anchorText,
            depth = depth,
            lastModifiedEpochMs = probe?.lastModifiedEpochMs,
        )
        return if (LinkGrabberFilter.matches(link, config, existingLower)) link else null
    }

    private fun metadataToLink(url: String, res: FetchedResource, depth: Int): GrabbedLink {
        val kind = LinkKindClassifier.fromExtensionOrMime(
            GrabbedLink.extractExtension(LinkFileNameResolver.fromUrl(url)),
            res.contentType,
        )
        return GrabbedLink(
            url = res.finalUrl,
            fileName = LinkFileNameResolver.best(res.finalUrl, res.contentDisposition),
            kind = if (kind == LinkKind.OTHER && res.isHtml) LinkKind.WEB_PAGE else kind,
            sizeBytes = res.contentLength,
            mimeType = res.contentType,
            depth = depth,
            lastModifiedEpochMs = res.lastModifiedEpochMs,
        )
    }

    companion object {
        const val DEFAULT_MAX_PAGES = 200
        const val DEFAULT_LEVEL_PAGES = 80
        const val MAX_PAGE_BYTES: Long = HttpClientGrabberFetcher.MAX_PAGE_BYTES
    }
}
