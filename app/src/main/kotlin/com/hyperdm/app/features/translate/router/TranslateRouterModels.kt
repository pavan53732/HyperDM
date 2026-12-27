package com.hyperdm.app.features.translate.router

import com.hyperdm.browser.translate.ExternalHandoff
import com.hyperdm.browser.translate.PageTextBlock
import com.hyperdm.browser.translate.TranslationFailure
import com.hyperdm.browser.translate.TranslationFailureKind

/**
 * Router configuration. The single H6 switch is [mlKitEnabled]: when Pavan's decision on the
 * ML Kit `datatransport` transitive dependency blocks on-device translation, constructing the
 * router with `mlKitEnabled = false` removes the ML Kit provider from the chain and selects the
 * external handoff route (or a typed disabled state when handoff is also off).
 */
data class TranslateRouterConfig(
    val mlKitEnabled: Boolean = H6_MLKIT_ENABLED,
    val externalHandoffEnabled: Boolean = true,
    val allowModelDownload: Boolean = true,
) {
    companion object {
        /** H6 flag: ML Kit on-device translation is allowed pending Pavan's final answer. */
        const val H6_MLKIT_ENABLED: Boolean = true
    }
}

/** Stable UI labels for the two provider kinds (translate bar maps or localizes by [TranslateProviderDescriptor.id]). */
object TranslateProviderLabels {
    const val ON_DEVICE: String = "On-device (ML Kit)"
    const val EXTERNAL_HANDOFF: String = "External handoff"
}

/** Provider identity exposed to the UI so the translate bar never owns the route decision. */
data class TranslateProviderDescriptor(
    val id: String,
    val displayName: String,
    val onDevice: Boolean,
)

/** Fixed, text-free reasons why the router cannot translate right now. */
enum class TranslateUnavailableReason {
    /** No target language has been resolved yet. */
    AWAITING_LANGUAGE,

    /** Every route is disabled by configuration or no provider is wired. */
    ROUTER_DISABLED,

    /** Target language is not a supported translation language. */
    INVALID_LANGUAGE,

    /** On-device ML Kit is not usable and the external handoff route is disabled. */
    ON_DEVICE_UNAVAILABLE,
}

/** Active translation route for a target language. */
sealed interface TranslateRoute {
    sealed interface Enabled : TranslateRoute {
        val provider: TranslateProviderDescriptor
        val model: ModelAvailability
    }

    /** On-device ML Kit: page text never leaves the device. */
    data class OnDevice(
        override val provider: TranslateProviderDescriptor,
        override val model: ModelAvailability,
    ) : Enabled

    /** External handoff: only the sanitized page URL and language pair leave the app. */
    data class ExternalHandoff(
        override val provider: TranslateProviderDescriptor,
        override val model: ModelAvailability,
    ) : Enabled

    /** No usable route; [reason] is fixed and carries no page data. */
    data class Disabled(val reason: TranslateUnavailableReason) : TranslateRoute
}

/** Router state observed by the translate bar. */
data class TranslateRouterState(
    val targetLanguage: String? = null,
    val route: TranslateRoute = TranslateRoute.Disabled(TranslateUnavailableReason.AWAITING_LANGUAGE),
    val providers: List<TranslateProviderDescriptor> = emptyList(),
    val modelAvailability: Map<String, ModelAvailability> = emptyMap(),
)

/** Typed result of a router translation call. Failures never carry page text or raw URLs. */
sealed interface RouterTranslateResult {
    data class Translated(
        val texts: List<String>,
        val provider: TranslateProviderDescriptor,
    ) : RouterTranslateResult

    /** Only the sanitized [handoff] may be opened, and only after an explicit user action. */
    data class HandoffRequired(
        val handoff: ExternalHandoff,
        val provider: TranslateProviderDescriptor,
        val failureKind: TranslationFailureKind?,
    ) : RouterTranslateResult

    data class Unavailable(
        val reason: TranslateUnavailableReason,
        val model: ModelAvailability = ModelAvailability.Unknown,
    ) : RouterTranslateResult

    data class Failed(
        val failure: TranslationFailure,
        val attemptedProviders: List<TranslateProviderDescriptor>,
    ) : RouterTranslateResult
}

/** Typed result of a chunked page-block translation. */
sealed interface RouterBlocksResult {
    data class Translated(
        val blocks: List<PageTextBlock>,
        val provider: TranslateProviderDescriptor,
    ) : RouterBlocksResult

    data class HandoffRequired(
        val handoff: ExternalHandoff,
        val provider: TranslateProviderDescriptor,
        val failureKind: TranslationFailureKind?,
    ) : RouterBlocksResult

    data class Unavailable(
        val reason: TranslateUnavailableReason,
        val model: ModelAvailability = ModelAvailability.Unknown,
    ) : RouterBlocksResult

    data class Failed(
        val failure: TranslationFailure,
        val attemptedProviders: List<TranslateProviderDescriptor>,
    ) : RouterBlocksResult
}
