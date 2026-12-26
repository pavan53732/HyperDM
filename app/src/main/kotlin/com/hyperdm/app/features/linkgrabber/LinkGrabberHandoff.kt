package com.hyperdm.app.features.linkgrabber

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

object PendingLinkGrabberLaunch {
    private val _request = MutableStateFlow<GrabberLaunchRequest?>(null)
    val request: StateFlow<GrabberLaunchRequest?> = _request.asStateFlow()

    fun set(request: GrabberLaunchRequest?) {
        _request.value = request
    }

    fun consume(): GrabberLaunchRequest? = _request.value.also { _request.value = null }
}

/** Batch download request produced by Grabber "Download selected" for the Downloads queue. */
data class GrabberDownloadBatch(
    val urls: List<String>,
    val openEditor: Boolean,
    val fileNamePrefix: String = "",
    val fileNameSuffix: String = "",
)

object PendingGrabberDownloadBatch {
    private val _batch = MutableStateFlow<GrabberDownloadBatch?>(null)
    val batch: StateFlow<GrabberDownloadBatch?> = _batch.asStateFlow()

    fun set(batch: GrabberDownloadBatch?) {
        _batch.value = batch
    }

    fun consume(): GrabberDownloadBatch? = _batch.value.also { _batch.value = null }
}
