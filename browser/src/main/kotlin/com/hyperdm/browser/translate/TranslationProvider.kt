package com.hyperdm.browser.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Pluggable translation provider.
 *
 * Providers that process page text declare [handlesPageText] = true and receive page text only
 * through [translate]. Handoff providers declare [handlesPageText] = false and only receive
 * [HandoffRequest]. [cost] is restricted to [ProviderCost.FREE]; the registry rejects paid
 * providers so no paid API can be wired in by accident.
 */
interface TranslationProvider {
    val id: String
    val displayName: String
    val cost: ProviderCost
    val privacy: ProviderPrivacy
    val handlesPageText: Boolean

    /** True when the provider can detect the source language by itself (required for `auto` source). */
    val supportsAutoDetectSource: Boolean get() = false

    /** Cheap readiness check; must not download models or contact the network. */
    suspend fun availability(): ProviderAvailability

    /**
     * Optional setup for a request (for example downloading an on-device language model).
     * Default implementation is a no-op. Must not receive or expose page text.
     */
    suspend fun prepare(request: ProviderTranslationRequest): ProviderPrepareResult = ProviderPrepareResult.Ready

    /** Translates page text on device. Only called when [handlesPageText] is true. */
    suspend fun translate(request: ProviderTranslationRequest): ProviderOutcome =
        ProviderOutcome.Failed(translationFailure(TranslationFailureKind.HANDOFF_ONLY))

    /** Produces a sanitized external handoff. Only called when [handlesPageText] is false. */
    suspend fun handoff(request: HandoffRequest): ProviderOutcome =
        ProviderOutcome.Failed(translationFailure(TranslationFailureKind.HANDOFF_NOT_SUPPORTED))

    /** Releases provider resources. Default is a no-op. */
    fun close() = Unit
}

/** Work item for the provider chain. The raw page URL is only passed to handoff providers. */
data class TranslationJob(
    val sourceLanguage: String,
    val targetLanguage: String,
    val texts: List<String>,
    val pageUrl: String? = null,
)

/**
 * Ordered provider chain: on-device text providers first, external handoff providers last.
 *
 * Every provider call is bounded by a timeout. Provider failures, timeouts, unavailable engines,
 * unsupported languages, and malformed outputs fall through to the next provider. Cancellation
 * of the caller always propagates and is never converted into a fallback.
 */
class TranslationProviderRegistry(providers: List<TranslationProvider>) {
    private val ordered: List<TranslationProvider> = providers.toList()

    init {
        require(ordered.all { it.id.isNotBlank() }) { "Provider id must not be blank" }
        require(ordered.map { it.id }.toSet().size == ordered.size) { "Provider ids must be unique" }
        require(ordered.none { it.cost == ProviderCost.PAID }) { "Paid translation providers are not permitted" }
        require(ordered.all { it.handlesPageText != (it.privacy == ProviderPrivacy.EXTERNAL_HANDOFF) }) {
            "Handoff providers must not handle page text and text providers must be on-device"
        }
    }

    val providerIds: List<String> get() = ordered.map { it.id }

    val isEmpty: Boolean get() = ordered.isEmpty()

    /** True when any text provider can detect the source language for an `auto` request. */
    val supportsAutoDetectSource: Boolean
        get() = ordered.any { it.handlesPageText && it.supportsAutoDetectSource }

    fun providers(): List<TranslationProvider> = ordered

    fun close() {
        ordered.forEach { provider -> runCatching { provider.close() } }
    }

    suspend fun translate(
        job: TranslationJob,
        providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    ): TranslationResult {
        require(providerTimeoutMs > 0) { "providerTimeoutMs must be positive" }
        val source = TranslationLanguages.normalizeSource(job.sourceLanguage)
            ?: return TranslationResult.Failed(translationFailure(TranslationFailureKind.INVALID_REQUEST), emptyList())
        val target = TranslationLanguages.normalizeTarget(job.targetLanguage)
            ?: return TranslationResult.Failed(translationFailure(TranslationFailureKind.INVALID_REQUEST), emptyList())
        if (job.texts.isEmpty()) {
            return TranslationResult.Failed(translationFailure(TranslationFailureKind.EMPTY_PAGE), emptyList())
        }
        if (ordered.isEmpty()) {
            return TranslationResult.Failed(translationFailure(TranslationFailureKind.NO_PROVIDER_AVAILABLE), emptyList())
        }

        val request = ProviderTranslationRequest(source, target, job.texts)
        val handoffRequest = HandoffRequest(job.pageUrl, source, target)
        val attempted = ArrayList<String>()
        var lastFailure: TranslationFailure? = null

        for (provider in ordered.filter { it.handlesPageText }) {
            attempted += provider.id
            if (source == TranslationLanguages.AUTO && !provider.supportsAutoDetectSource) {
                if (lastFailure == null) {
                    lastFailure = TranslationFailure(
                        kind = TranslationFailureKind.SOURCE_LANGUAGE_REQUIRED,
                        providerId = provider.id,
                    )
                }
                continue
            }
            val availability = boundedAvailability(provider, providerTimeoutMs)
            if (availability is ProviderAvailability.Unavailable) {
                lastFailure = TranslationFailure(
                    kind = availability.reason.toFailureKind(),
                    providerId = provider.id,
                )
                continue
            }
            val outcome = bounded(providerTimeoutMs) {
                when (val prepared = provider.prepare(request)) {
                    ProviderPrepareResult.Ready -> provider.translate(request)
                    is ProviderPrepareResult.NotReady -> ProviderOutcome.Failed(
                        prepared.failure.copy(providerId = prepared.failure.providerId ?: provider.id),
                    )
                }
            }
            when (outcome) {
                is ProviderOutcome.Translated -> {
                    if (isValidTranslation(outcome.texts, request.texts)) {
                        return TranslationResult.Translated(outcome.texts, provider.id)
                    }
                    lastFailure = TranslationFailure(
                        kind = TranslationFailureKind.PROVIDER_FAILED,
                        retryable = true,
                        providerId = provider.id,
                    )
                }
                is ProviderOutcome.Handoff -> {
                    return TranslationResult.HandoffRequired(
                        handoff = outcome.handoff,
                        attemptedProviderIds = attempted.toList(),
                        lastFailure = lastFailure,
                    )
                }
                is ProviderOutcome.Failed -> {
                    lastFailure = outcome.failure.copy(providerId = outcome.failure.providerId ?: provider.id)
                }
            }
        }

        for (provider in ordered.filter { !it.handlesPageText }) {
            attempted += provider.id
            val availability = boundedAvailability(provider, providerTimeoutMs)
            if (availability is ProviderAvailability.Unavailable) {
                lastFailure = TranslationFailure(
                    kind = availability.reason.toFailureKind(),
                    providerId = provider.id,
                )
                continue
            }
            when (val outcome = bounded(providerTimeoutMs) { provider.handoff(handoffRequest) }) {
                is ProviderOutcome.Handoff -> {
                    return TranslationResult.HandoffRequired(
                        handoff = outcome.handoff,
                        attemptedProviderIds = attempted.toList(),
                        lastFailure = lastFailure,
                    )
                }
                is ProviderOutcome.Failed -> {
                    lastFailure = outcome.failure.copy(providerId = outcome.failure.providerId ?: provider.id)
                }
                is ProviderOutcome.Translated -> {
                    lastFailure = TranslationFailure(
                        kind = TranslationFailureKind.PROVIDER_FAILED,
                        providerId = provider.id,
                    )
                }
            }
        }

        return TranslationResult.Failed(
            failure = lastFailure ?: translationFailure(TranslationFailureKind.NO_PROVIDER_AVAILABLE),
            attemptedProviderIds = attempted.toList(),
        )
    }

    private suspend fun boundedAvailability(
        provider: TranslationProvider,
        timeoutMs: Long,
    ): ProviderAvailability = try {
        withTimeout(timeoutMs) { provider.availability() }
    } catch (timeout: TimeoutCancellationException) {
        ProviderAvailability.Unavailable(ProviderUnavailableReason.ENGINE_ERROR)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        ProviderAvailability.Unavailable(ProviderUnavailableReason.ENGINE_ERROR)
    }

    private suspend fun bounded(timeoutMs: Long, block: suspend () -> ProviderOutcome): ProviderOutcome = try {
        withTimeout(timeoutMs) { block() }
    } catch (timeout: TimeoutCancellationException) {
        ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PROVIDER_TIMEOUT, retryable = true))
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        ProviderOutcome.Failed(translationFailure(TranslationFailureKind.PROVIDER_FAILED, retryable = true))
    }

    private fun isValidTranslation(translated: List<String>, source: List<String>): Boolean {
        if (translated.size != source.size) return false
        for (index in source.indices) {
            if (source[index].isNotBlank() && translated[index].isBlank()) return false
        }
        return true
    }

    private fun ProviderUnavailableReason.toFailureKind(): TranslationFailureKind = when (this) {
        ProviderUnavailableReason.NOT_CONFIGURED -> TranslationFailureKind.ENGINE_UNAVAILABLE
        ProviderUnavailableReason.NOT_SUPPORTED -> TranslationFailureKind.ENGINE_UNAVAILABLE
        ProviderUnavailableReason.PERMISSION_DENIED -> TranslationFailureKind.ENGINE_UNAVAILABLE
        ProviderUnavailableReason.ENGINE_ERROR -> TranslationFailureKind.ENGINE_UNAVAILABLE
    }

    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 12_000L
    }
}

/** Builds the default provider chain: on-device ML Kit when an engine is bound, then handoff. */
object TranslateProviders {
    fun default(
        engine: OnDeviceTranslationEngine? = null,
        allowModelDownload: Boolean = true,
    ): TranslationProviderRegistry {
        val providers = ArrayList<TranslationProvider>(2)
        if (engine != null) providers += MlKitTranslationProvider(engine, allowModelDownload)
        providers += ExternalHandoffProvider()
        return TranslationProviderRegistry(providers)
    }
}
