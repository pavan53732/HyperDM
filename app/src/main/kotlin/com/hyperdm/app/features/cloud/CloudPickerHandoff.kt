package com.hyperdm.app.features.cloud

import com.hyperdm.app.di.PendingCloudLinkHolder
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTransferTarget
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory holder for the classified cloud link that opened the Cloud Picker (2.11.6).
 *
 * [CloudLink] is not Parcelable and carries a sensitive normalized URL/share key, so it never
 * travels in a navigation route argument or saved state: the picker route is fixed and reads the
 * holder. The holder is cleared on confirm and on back.
 *
 * State now lives in [PendingCloudLinkHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingCloudLink {

    @Volatile
    internal var holder: PendingCloudLinkHolder = PendingCloudLinkHolder()

    val link: StateFlow<CloudLink?> get() = holder.link

    fun set(link: CloudLink?) = holder.set(link)

    fun clear() = holder.clear()

    internal fun resetForTest() {
        holder = PendingCloudLinkHolder()
    }
}

/** Outcome of turning a picker confirmation into download-queue targets. */
sealed interface CloudSubmission {
    /** Target URLs that can be handed to the download queue without any bearer credential. */
    data class Enqueued(val urls: List<String>) : CloudSubmission

    /** Resolver-typed failure; the caller shows the honest [CloudError] message. */
    data class Failed(val error: CloudError) : CloudSubmission

    /** No public-URL target: bearer-auth (Drive), unsupported provider, or a folder sub-selection. */
    data object NotSupported : CloudSubmission
}

/**
 * Resolves the picker's confirmed selection into queue-ready download URLs.
 *
 * Only single-file selections whose resolver yields a direct public URL are enqueued. Folder
 * sub-selections need per-item planning (`resolveSelection`) that the download queue cannot carry
 * yet (it would lose relative paths), and bearer-auth targets (Google Drive) are refused until the
 * download engine can attach the stored token — both return [CloudSubmission.NotSupported] so the
 * UI stays honest. URLs are sensitive and are never logged.
 */
suspend fun submitCloudSelection(
    dependencies: CloudPickerDependencies,
    selection: CloudPickerSelection,
): CloudSubmission {
    if (!selection.isSingleFile) return CloudSubmission.NotSupported
    val resolver = dependencies.resolverFor(selection.provider) ?: return CloudSubmission.NotSupported
    return when (val plan = resolver.resolve(selection.link, resolver.authState())) {
        is CloudResult.Failure -> CloudSubmission.Failed(plan.error)
        is CloudResult.Success -> {
            val targets: List<CloudTransferTarget> = plan.value.targets
            if (targets.isEmpty() || targets.any { it.requiresBearerAuth }) {
                CloudSubmission.NotSupported
            } else {
                CloudSubmission.Enqueued(targets.map { it.url })
            }
        }
    }
}
