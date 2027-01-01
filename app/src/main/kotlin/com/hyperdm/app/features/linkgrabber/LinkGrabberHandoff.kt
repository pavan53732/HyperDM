package com.hyperdm.app.features.linkgrabber

import com.hyperdm.app.di.PendingGrabberDownloadBatchHolder
import com.hyperdm.app.di.PendingLinkGrabberLaunchHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * Browser → Link Grabber launch payload (2.6.17: launching from the browser shows captured links
 * from the selected tabs immediately, plus seeds their page URLs for optional re-scan).
 */
data class GrabberLaunchRequest(
    val tabUrls: List<String> = emptyList(),
    val capturedLinks: List<GrabbedLink> = emptyList(),
    val autoStartScan: Boolean = false,
) {
    companion object {
        /** Builds a launch request from selected tabs' page URLs and per-tab captured link URLs. */
        fun fromTabs(
            tabs: List<Triple<String, String?, List<String>>>,
            autoStartScan: Boolean = false,
        ): GrabberLaunchRequest {
            val urls = tabs.mapNotNull { LinkUrlParser.normalize(it.first) }.distinct()
            val grabbed = LinkedHashMap<String, GrabbedLink>()
            for ((pageUrl, title, links) in tabs) {
                for (raw in links) {
                    val clean = LinkUrlParser.normalize(raw) ?: continue
                    if (grabbed.containsKey(clean)) continue
                    val kind = LinkKindClassifier.fromExtensionOrMime(GrabbedLink.extractExtension(clean))
                    grabbed[clean] = GrabbedLink(
                        url = clean,
                        fileName = LinkFileNameResolver.fromUrl(clean),
                        kind = kind,
                        pageTitle = title,
                        sourcePageUrl = LinkUrlParser.normalize(pageUrl) ?: pageUrl,
                    )
                }
            }
            return GrabberLaunchRequest(urls, grabbed.values.toList(), autoStartScan)
        }
    }
}

/**
 * State now lives in [PendingLinkGrabberLaunchHolder]; this object is a source-compatible facade
 * kept for existing call sites.
 */
object PendingLinkGrabberLaunch {

    @Volatile
    internal var holder: PendingLinkGrabberLaunchHolder = PendingLinkGrabberLaunchHolder()

    val request: StateFlow<GrabberLaunchRequest?> get() = holder.request

    fun set(request: GrabberLaunchRequest?) = holder.set(request)

    fun consume(): GrabberLaunchRequest? = holder.consume()

    internal fun resetForTest() {
        holder = PendingLinkGrabberLaunchHolder()
    }
}

/** Batch download request produced by Grabber "Download selected" for the Downloads queue. */
data class GrabberDownloadBatch(
    val urls: List<String>,
    val openEditor: Boolean,
    val fileNamePrefix: String = "",
    val fileNameSuffix: String = "",
)

/**
 * State now lives in [PendingGrabberDownloadBatchHolder]; this object is a source-compatible
 * facade kept for existing call sites.
 */
object PendingGrabberDownloadBatch {

    @Volatile
    internal var holder: PendingGrabberDownloadBatchHolder = PendingGrabberDownloadBatchHolder()

    val batch: StateFlow<GrabberDownloadBatch?> get() = holder.batch

    fun set(batch: GrabberDownloadBatch?) = holder.set(batch)

    fun consume(): GrabberDownloadBatch? = holder.consume()

    internal fun resetForTest() {
        holder = PendingGrabberDownloadBatchHolder()
    }
}
