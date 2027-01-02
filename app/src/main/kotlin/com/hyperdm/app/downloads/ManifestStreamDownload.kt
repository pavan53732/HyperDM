package com.hyperdm.app.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.hyperdm.downloads.EffectiveTransferOptions
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.CompletedCompanion
import com.hyperdm.downloads.DownloadFilename
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.MANIFEST_VARIANT_MARKER
import com.hyperdm.downloads.ManifestTransferOutcome
import com.hyperdm.downloads.PartialMergePolicy
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.TransferResult
import com.hyperdm.downloads.transfer.HttpSegmentFetcher
import com.hyperdm.downloads.transfer.ManifestPartDownloader
import com.hyperdm.downloads.transfer.ManifestPartRequest
import com.hyperdm.downloads.transfer.ManifestPartStore
import com.hyperdm.downloads.transfer.ManifestPlanIdentity
import com.hyperdm.downloads.transfer.RetryPolicy
import com.hyperdm.downloads.transfer.SegmentRequest
import com.hyperdm.downloads.transfer.manifestPlanSignature
import com.hyperdm.media.dash.DashAnalysisResult
import com.hyperdm.media.dash.DashAnalyzer
import com.hyperdm.media.dash.DashSourcePolicy
import com.hyperdm.media.dash.DashTransferPlan
import com.hyperdm.media.hls.HlsAnalysisResult
import com.hyperdm.media.hls.HlsAnalyzer
import com.hyperdm.media.hls.HlsSourcePolicy
import com.hyperdm.media.hls.HlsTransferPlan
import com.hyperdm.media.hls.HlsUnsupportedReason
import com.hyperdm.media.output.Aes128SegmentDecryptor
import com.hyperdm.media.output.AssemblyResult
import com.hyperdm.media.output.MediaMuxerAssembler
import com.hyperdm.media.output.StagedStream
import com.hyperdm.media.output.TrackKind
import kotlinx.coroutines.CancellationException
import java.io.File

/** Resolves, downloads, decrypts, resumes, and assembles a finite HLS/DASH presentation in `:app`. */
internal suspend fun assembleManifestStream(
    http: HttpClient,
    job: DownloadJob,
    target: String,
    onProgress: suspend (Long, Long) -> Unit,
    preferences: TransferPreferencesProvider? = null,
    globalSemaphore: kotlinx.coroutines.sync.Semaphore? = null,
): ManifestTransferOutcome? {
    val marker = Regex(MANIFEST_VARIANT_MARKER + "(\\d+)$")
    val match = marker.find(job.url)
    val manifestUrl = match?.let { job.url.removeRange(it.range) } ?: job.url
    val lowerPath = runCatching { java.net.URI(manifestUrl).path.lowercase() }.getOrDefault("")
    val isManifest = match != null || lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".mpd")
    if (!isManifest) return null
    val variantIndex = match?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val context = RequestContext(
        manifestUrl,
        job.headers,
        referrer = job.referrer,
        useProxy = preferences.effective(job).useProxy,
    )

    return try {
        val manualKey = parseManualHlsKey(job.url)
        val manifest = http.probe(context, maxBytes = MAX_MANIFEST_BYTES)
        if (manifest.code == 401 || manifest.code == 403 || manifest.code == 407) {
            return ManifestTransferOutcome.Failed(
                "The stream session expired. Reopen the page and detect the video again.",
                actionRequired = true,
            )
        }
        if (manifest.code !in 200..299) {
            return ManifestTransferOutcome.Failed("The stream could not be reached (HTTP ${manifest.code})", retryable = manifest.code >= 500)
        }
        val text = manifest.bytes?.toString(Charsets.UTF_8)
            ?: return ManifestTransferOutcome.Failed("The stream manifest was empty")
        val work = if (looksLikeDash(text)) {
            when (val parsed = dashWork(text, manifestUrl, variantIndex)) {
                is ManifestResolution.Ready -> parsed.work
                is ManifestResolution.Rejected -> return parsed.outcome
            }
        } else {
            when (
                val parsed = hlsWork(
                    masterOrMediaText = text,
                    manifestUrl = manifestUrl,
                    variantIndex = variantIndex,
                    http = http,
                    job = job,
                    useProxy = preferences.effective(job).useProxy,
                )
            ) {
                is ManifestResolution.Ready -> parsed.work
                is ManifestResolution.Rejected -> return parsed.outcome
            }
        }

        val targetFile = File(target)
        val store = ManifestPartStore(File(targetFile.parentFile, job.id + ".parts"), work.signature)
        val fetcher = HttpSegmentFetcher(http, job, preferences)
        val downloader = ManifestPartDownloader(fetcher, RetryPolicy(), globalSemaphore = globalSemaphore)
        val keyCache = mutableMapOf<String, ByteArray>()
        val keyCacheMutex = Mutex()
        val transfer = downloader.download(work.requests, store, onPartReady = { part, incoming ->
            val encryption = work.decryption[part.key] ?: return@download
            val key = manualKey?.key ?: keyCacheMutex.withLock {
                keyCache[encryption.keyUri] ?: run {
                    val response = http.probe(
                        RequestContext(
                            encryption.keyUri,
                            job.headers,
                            referrer = job.referrer,
                            useProxy = preferences.effective(job).useProxy,
                        ),
                        maxBytes = 16,
                    )
                    val keyBytes = response.bytes
                    if (response.code !in 200..299 || keyBytes == null || keyBytes.size != 16) {
                        throw java.io.IOException("Invalid AES-128 key response")
                    }
                    keyCache[encryption.keyUri] = keyBytes
                    keyBytes
                }
            }
            val decrypted = Aes128SegmentDecryptor.decrypt(
                incoming.readBytes(),
                key,
                manualKey?.ivHex ?: encryption.iv,
                encryption.mediaSequence,
            )
            incoming.writeBytes(decrypted)
        }, onProgress = onProgress)

        val missingMediaParts = work.mediaKeys.filterNot(store.completedKeys()::contains)
        val completeMediaParts = work.mediaKeys.size - missingMediaParts.size
        val mayAssemble = PartialMergePolicy.shouldAllow(
            totalParts = work.mediaKeys.size,
            completedParts = completeMediaParts,
            optionEnabled = preferences.effective(job).allowPartialMerge,
            forceMerge = preferences.effective(job).forceMerge,
        ) && work.haveRequiredParts(store)
        if (transfer !is TransferResult.Completed && !mayAssemble) {
            return when (transfer) {
                is TransferResult.ActionRequired -> ManifestTransferOutcome.Failed(transfer.reason, actionRequired = true)
                is TransferResult.Failed -> ManifestTransferOutcome.Failed(transfer.reason, retryable = transfer.retryable)
                else -> ManifestTransferOutcome.Failed("The media parts are incomplete", retryable = true)
            }
        }

        val staged = work.streams.map { stream ->
            StagedStream(
                kind = stream.kind,
                init = stream.initKey?.let { key -> store.file(key).takeIf { it.isFile } },
                segments = stream.partKeys.map { key -> store.file(key).takeIf { key !in missingMediaParts && it.isFile } },
            )
        }
        val assembler = MediaMuxerAssembler(http, referrer = job.referrer)
        val assembled = assembler.assembleStaged(
            staged,
            target,
            onProgress,
            mpegTsFallback = work.mpegTsFallback,
        )
        when (assembled) {
            is AssemblyResult.Completed -> {
                val companions = job.subtitles.mapIndexedNotNull { index, subtitle ->
                    val destination = File(storeFile(store, "subtitle-$index").path + ".download")
                    val outcome = fetcher.fetch(SegmentRequest(subtitle.url), destination)
                    if (!outcome.success || destination.length() <= 0L) {
                        // A missing optional sidecar must never discard the finished video.
                        destination.delete()
                        null
                    } else {
                        val extension = subtitle.fileName.substringAfterLast('.', "")
                            .lowercase().takeIf { it in setOf("srt", "vtt", "ass") }
                            ?: subtitle.url.substringAfterLast('.').substringBefore('?').lowercase()
                                .takeIf { it in setOf("srt", "vtt", "ass") }
                            ?: "vtt"
                        val base = DownloadFilename.splitNameExtension(job.fileName).first
                        val language = subtitle.language?.let { "." + DownloadFilename.sanitize(it, "subtitle") }.orEmpty()
                        CompletedCompanion(
                            destination.absolutePath,
                            DownloadFilename.sanitize("$base$language-${index + 1}.$extension"),
                        )
                    }
                }
                // The media is already assembled: report success and keep whatever sidecars
                // were fetched instead of failing the whole transfer over an optional subtitle.
                ManifestTransferOutcome.Completed(
                    assembled.outputFile,
                    companions,
                    hasGaps = missingMediaParts.isNotEmpty(),
                    fileExtension = if (assembled.outputFile.endsWith(".ts")) "ts" else "mp4",
                )
            }
            is AssemblyResult.Failed -> ManifestTransferOutcome.Failed(assembled.reason)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: javax.crypto.BadPaddingException) {
        ManifestTransferOutcome.Failed("The stream encryption key or IV was rejected")
    } catch (_: Exception) {
        ManifestTransferOutcome.Failed("The video could not be downloaded. Check the connection and retry.", retryable = true)
    }
}

private sealed interface ManifestResolution {
    data class Ready(val work: ManifestWork) : ManifestResolution
    data class Rejected(val outcome: ManifestTransferOutcome.Failed) : ManifestResolution
}

private data class ManifestWork(
    val requests: List<ManifestPartRequest>,
    val streams: List<ManifestStream>,
    val mediaKeys: List<String>,
    val decryption: Map<String, SegmentEncryption>,
    val mpegTsFallback: Boolean,
) {
    val signature: String = manifestPlanSignature(requests.map { part ->
        ManifestPlanIdentity(
            partKey = part.key,
            uri = part.request.uri,
            byteRange = "${part.request.byteRangeOffset ?: ""}:${part.request.byteRangeLength ?: ""}",
            encryption = decryption[part.key]?.let { "aes128:${it.keyUri}:${it.iv ?: ""}:${it.mediaSequence}" },
        )
    })

    fun haveRequiredParts(store: ManifestPartStore): Boolean = streams.all { stream ->
        (stream.initKey == null || store.file(stream.initKey).isFile) &&
            stream.partKeys.any { store.file(it).isFile }
    }
}

private data class ManifestStream(val kind: TrackKind, val initKey: String?, val partKeys: List<String>)
private data class SegmentEncryption(val keyUri: String, val iv: String?, val mediaSequence: Long)

private class WorkBuilder {
    val requests = mutableListOf<ManifestPartRequest>()
    val streams = mutableListOf<ManifestStream>()
    val mediaKeys = mutableListOf<String>()
    val decryption = mutableMapOf<String, SegmentEncryption>()

    fun addHls(plan: HlsTransferPlan, kind: TrackKind, prefix: String) {
        val initKey = plan.initSegment?.let { init ->
            val key = "$prefix-init"
            requests += ManifestPartRequest(
                key,
                SegmentRequest(init.uri, init.byteRange?.offset, init.byteRange?.length),
            )
            plan.initSegment?.key?.let { keyInfo ->
                val keyUri = keyInfo.uri
                if (keyInfo.method == "AES-128" && keyUri != null) {
                    // An encrypted MAP has no independent media sequence: RFC 8216 uses the active
                    // IV, or the sequence of the init's own segment (normally the first segment).
                    decryption[key] = SegmentEncryption(keyUri, keyInfo.iv, plan.mediaSequence)
                }
            }
            key
        }
        val partKeys = plan.segments.map { segment ->
            val key = "$prefix-${segment.index}"
            requests += ManifestPartRequest(
                key,
                SegmentRequest(segment.uri, segment.byteRange?.offset, segment.byteRange?.length),
            )
            mediaKeys += key
            segment.key?.let { keyInfo ->
                val keyUri = keyInfo.uri
                if (keyInfo.method == "AES-128" && keyUri != null) {
                    decryption[key] = SegmentEncryption(
                        keyUri,
                        keyInfo.iv,
                        plan.mediaSequence + segment.index,
                    )
                }
            }
            key
        }
        streams += ManifestStream(kind, initKey, partKeys)
    }
}

private suspend fun hlsWork(
    masterOrMediaText: String,
    manifestUrl: String,
    variantIndex: Int,
    http: HttpClient,
    job: DownloadJob,
    useProxy: Boolean,
): ManifestResolution {
    val hasVariants = masterOrMediaText.contains("#EXT-X-STREAM-INF")
    val policy = HlsSourcePolicy.sameOriginAs(manifestUrl)
    var audioGroup: String? = null
    val mediaText: String
    val mediaUri: String
    val mediaVariant: com.hyperdm.media.hls.HlsVariant?
    if (hasVariants) {
        val master = when (val analysis = HlsAnalyzer.analyzeMaster(masterOrMediaText, manifestUrl, policy)) {
            is HlsAnalysisResult.MasterReady -> analysis.master
            is HlsAnalysisResult.Unsupported -> return rejectedHls(analysis.reason)
            else -> return rejected("The stream manifest is not supported")
        }
        val variant = master.variants.getOrNull(variantIndex) ?: return rejected("The selected quality is unavailable")
        val fetched = http.probe(
            RequestContext(variant.uri, job.headers, referrer = job.referrer, useProxy = useProxy),
            maxBytes = MAX_MANIFEST_BYTES,
        )
        if (fetched.code !in 200..299) return rejected("The selected quality could not be reached", retryable = fetched.code >= 500)
        mediaText = fetched.bytes?.toString(Charsets.UTF_8) ?: return rejected("The selected playlist was empty")
        mediaUri = variant.uri
        mediaVariant = variant
        audioGroup = variant.audioGroup
        val builder = WorkBuilder()
        val analyzed = HlsAnalyzer.analyzeMedia(mediaText, mediaUri, policy, mediaVariant)
        when (analyzed) {
            is HlsAnalysisResult.PlanReady -> builder.addHls(analyzed.plan, TrackKind.VIDEO, "v")
            is HlsAnalysisResult.Unsupported -> return rejectedHls(analyzed.reason)
            else -> return rejected("The selected playlist could not be read")
        }
        val alternate = master.renditions.firstOrNull {
            it.type == "AUDIO" && it.groupId == audioGroup && it.uri != null && (it.isDefault || it.autoselect)
        } ?: master.renditions.firstOrNull { it.type == "AUDIO" && it.groupId == audioGroup && it.uri != null }
        val alternateUri = alternate?.uri
        if (alternateUri != null) {
            val alternateText = http.probe(
                RequestContext(alternateUri, job.headers, referrer = job.referrer, useProxy = useProxy),
                maxBytes = MAX_MANIFEST_BYTES,
            )
            if (alternateText.code !in 200..299) return rejected("The audio track could not be reached", retryable = alternateText.code >= 500)
            val alternateAnalysis = HlsAnalyzer.analyzeMedia(
                alternateText.bytes?.toString(Charsets.UTF_8) ?: return rejected("The audio playlist was empty"),
                alternateUri,
                policy,
            )
            when (alternateAnalysis) {
                is HlsAnalysisResult.PlanReady -> builder.addHls(alternateAnalysis.plan, TrackKind.AUDIO, "a")
                is HlsAnalysisResult.Unsupported -> return rejectedHls(alternateAnalysis.reason)
                else -> return rejected("The audio playlist could not be read")
            }
        }
        return ManifestResolution.Ready(
            ManifestWork(
                builder.requests,
                builder.streams,
                builder.mediaKeys,
                builder.decryption,
                mpegTsFallback = builder.requests.any { it.key == "v-init" }.not(),
            ),
        )
    }
    mediaText = masterOrMediaText
    mediaUri = manifestUrl
    mediaVariant = null
    val builder = WorkBuilder()
    when (val analyzed = HlsAnalyzer.analyzeMedia(mediaText, mediaUri, policy, mediaVariant)) {
        is HlsAnalysisResult.PlanReady -> builder.addHls(analyzed.plan, TrackKind.VIDEO, "v")
        is HlsAnalysisResult.Unsupported -> return rejectedHls(analyzed.reason)
        else -> return rejected("The selected playlist could not be read")
    }
    return ManifestResolution.Ready(
        ManifestWork(builder.requests, builder.streams, builder.mediaKeys, builder.decryption, mpegTsFallback = true),
    )
}

private fun dashWork(mpdText: String, mpdUri: String, variantIndex: Int): ManifestResolution {
    val policy = DashSourcePolicy.sameOriginAs(mpdUri)
    val mpd = when (val analysis = DashAnalyzer.analyzeMpd(mpdText, mpdUri, policy)) {
        is DashAnalysisResult.MpdReady -> analysis.mpd
        is DashAnalysisResult.Unsupported -> return when (analysis.reason) {
            com.hyperdm.media.dash.DashUnsupportedReason.LIVE -> rejected("Live or ongoing stream — download unavailable")
            com.hyperdm.media.dash.DashUnsupportedReason.DRM -> rejected("DRM-protected streams cannot be downloaded")
            else -> rejected("This DASH presentation is not supported")
        }
        else -> return rejected("The DASH manifest could not be read")
    }
    val selection = DashAnalyzer.selectionAt(mpd, variantIndex) ?: return rejected("The selected quality is unavailable")
    val plan = when (val built = DashAnalyzer.buildPlan(mpd, selection)) {
        is DashAnalysisResult.PlanReady -> built.plan
        is DashAnalysisResult.Unsupported -> return rejected("The selected DASH quality is not supported")
        else -> return rejected("The selected DASH quality could not be read")
    }
    val audioPlan = DashAnalyzer.firstAudioSelection(mpd)?.let { audio ->
        when (val result = DashAnalyzer.buildPlan(mpd, audio)) {
            is DashAnalysisResult.PlanReady -> result.plan
            else -> null
        }
    }
    return ManifestResolution.Ready(dashWorkFromPlan(plan, audioPlan))
}

private fun dashWorkFromPlan(video: DashTransferPlan, audio: DashTransferPlan?): ManifestWork {
    val requests = mutableListOf<ManifestPartRequest>()
    val streams = mutableListOf<ManifestStream>()
    val mediaKeys = mutableListOf<String>()
    fun add(plan: DashTransferPlan, kind: TrackKind, prefix: String) {
        val initKey = plan.initSegment?.let { init ->
            val key = "$prefix-init"
            requests += ManifestPartRequest(
                key,
                SegmentRequest(init.uri, init.range?.start, init.range?.length),
            )
            key
        }
        val keys = plan.segments.map { segment ->
            val key = "$prefix-${segment.index}"
            requests += ManifestPartRequest(
                key,
                SegmentRequest(segment.uri, segment.range?.start, segment.range?.length),
            )
            mediaKeys += key
            key
        }
        streams += ManifestStream(kind, initKey, keys)
    }
    add(video, TrackKind.VIDEO, "v")
    if (audio != null) add(audio, TrackKind.AUDIO, "a")
    return ManifestWork(
        requests,
        streams,
        mediaKeys,
        emptyMap(),
        mpegTsFallback = false,
    )
}

private fun rejectedHls(reason: HlsUnsupportedReason): ManifestResolution.Rejected = when (reason) {
    HlsUnsupportedReason.LIVE -> rejected("Live or ongoing stream — download unavailable")
    HlsUnsupportedReason.DRM -> rejected("DRM-protected streams cannot be downloaded")
    HlsUnsupportedReason.SAMPLE_AES_ENCRYPTED -> rejected("This encrypted HLS variant is not supported")
    HlsUnsupportedReason.AES128_ENCRYPTED -> rejected("The HLS encryption declaration is invalid")
}

private fun rejected(reason: String, retryable: Boolean = false) =
    ManifestResolution.Rejected(ManifestTransferOutcome.Failed(reason, retryable = retryable))

private fun storeFile(store: ManifestPartStore, key: String): File = store.file(key)

private fun looksLikeDash(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("<MPD", true) ||
        (trimmed.startsWith("<?xml", true) && text.contains("<MPD", true))
}

private const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024

private fun TransferPreferencesProvider?.effective(job: DownloadJob) = EffectiveTransferOptions.resolve(
    this?.current() ?: TransferPreferencesModel(),
    job.options,
)


internal data class ManualHlsKey(val key: ByteArray, val ivHex: String?)

internal fun parseManualHlsKey(url: String): ManualHlsKey? {
    val query = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return null
    val values = query.split('&').mapNotNull { field ->
        val name = field.substringBefore('=')
        val value = field.substringAfter('=', "")
        name to java.net.URLDecoder.decode(value, "UTF-8")
    }.toMap()
    val encodedKey = values["m3u8_key_base64"]
    val encodedIv = values["m3u8_iv_base64"]
    if (encodedKey == null && encodedIv == null) return null
    val key = java.util.Base64.getDecoder().decode((encodedKey ?: "").replace(' ', '+'))
    require(key.size == 16) { "Manual AES-128 key must be 16 bytes" }
    val iv = encodedIv?.let { encoded ->
        java.util.Base64.getDecoder().decode(encoded.replace(' ', '+') ).also { require(it.size == 16) }
    }
    return ManualHlsKey(key, iv?.joinToString("") { "%02x".format(it.toInt() and 0xff) })
}
