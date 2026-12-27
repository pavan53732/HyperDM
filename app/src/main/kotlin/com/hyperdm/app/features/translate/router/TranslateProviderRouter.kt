package com.hyperdm.app.features.translate.router

import com.hyperdm.browser.translate.PageTextBlock
import com.hyperdm.browser.translate.ProviderPrivacy
import com.hyperdm.browser.translate.TranslationChunker
import com.hyperdm.browser.translate.TranslationFailure
import com.hyperdm.browser.translate.TranslationFailureKind
import com.hyperdm.browser.translate.TranslationJob
import com.hyperdm.browser.translate.TranslationLanguages
import com.hyperdm.browser.translate.TranslationProvider
import com.hyperdm.browser.translate.TranslationProviderRegistry
import com.hyperdm.browser.translate.TranslationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * App-side translation provider router.
 *
 * Selects the active route from the providers wired by the app composer:
 * 1. On-device ML Kit when the router's [MlKitModelStatus] reports the target-language model
 *    available (page text never leaves the device);
 * 2. W14-06's external handoff provider when on-device is not usable and handoff is enabled
 *    (only the sanitized page URL leaves the app, and only after explicit user action);
 * 3. a typed [TranslateRoute.Disabled] state with a fixed reason otherwise.
 *
 * Translation execution reuses W14-06's [TranslationProviderRegistry] for validation,
 * per-provider timeouts, fallthrough order and typed failures. When the on-device route is
 * active the chain is `[MlKitTranslationProvider, ExternalHandoffProvider?]`, so a mid-flight
 * ML Kit failure falls through to a typed handoff offer; when the handoff route is active the
 * chain is `[ExternalHandoffProvider]` only, so page text is never handed to the on-device
 * provider at all.
 *
 * Privacy: the router never logs, never stores page text or raw URLs in state/results, and all
 * failure values come from W14-06's typed contract.
 *
 * Cancellation: every call propagates coroutine cancellation unchanged.
 */
class TranslateProviderRouter(
    private val config: TranslateRouterConfig = TranslateRouterConfig(),
    private val onDeviceProvider: TranslationProvider? = null,
    handoffProvider: TranslationProvider? = null,
    private val modelStatus: MlKitModelStatus? = null,
    private val providerTimeoutMs: Long = TranslationProviderRegistry.DEFAULT_PROVIDER_TIMEOUT_MS,
) {
    init {
        require(providerTimeoutMs > 0) { "providerTimeoutMs must be positive" }
        if (config.mlKitEnabled && onDeviceProvider != null) {
            require(onDeviceProvider.handlesPageText && onDeviceProvider.privacy == ProviderPrivacy.ON_DEVICE) {
                "On-device translation provider must handle page text on device"
            }
        }
        if (handoffProvider != null) {
            require(
                !handoffProvider.handlesPageText &&
                    handoffProvider.privacy == ProviderPrivacy.EXTERNAL_HANDOFF,
            ) {
                "Handoff provider must not handle page text"
            }
        }
    }

    /** On-device provider after applying the H6 [TranslateRouterConfig.mlKitEnabled] flag. */
    private val effectiveOnDevice: TranslationProvider? =
        onDeviceProvider?.takeIf { config.mlKitEnabled }

    /** Handoff provider after applying [TranslateRouterConfig.externalHandoffEnabled]. */
    private val effectiveHandoff: TranslationProvider? =
        handoffProvider?.takeIf { config.externalHandoffEnabled }

    private val onDeviceDescriptor: TranslateProviderDescriptor? = effectiveOnDevice?.let {
        TranslateProviderDescriptor(
            id = it.id,
            displayName = TranslateProviderLabels.ON_DEVICE,
            onDevice = true,
        )
    }

    private val handoffDescriptor: TranslateProviderDescriptor? = effectiveHandoff?.let {
        TranslateProviderDescriptor(
            id = it.id,
            displayName = TranslateProviderLabels.EXTERNAL_HANDOFF,
            onDevice = false,
        )
    }

    private val descriptors: List<TranslateProviderDescriptor> =
        listOfNotNull(onDeviceDescriptor, handoffDescriptor)

    private val descriptorsById: Map<String, TranslateProviderDescriptor> =
        descriptors.associateBy { it.id }

    /** Chain used while the on-device route is active: on-device first, handoff last. */
    private val onDeviceRegistry =
        TranslationProviderRegistry(listOfNotNull(effectiveOnDevice, effectiveHandoff))

    /** Chain used while only the handoff route is active; page text never reaches a provider. */
    private val handoffOnlyRegistry =
        TranslationProviderRegistry(listOfNotNull(effectiveHandoff))

    private val downloadLocks = ConcurrentHashMap<String, Mutex>()

    private val _state = MutableStateFlow(
        TranslateRouterState(
            targetLanguage = null,
            route = TranslateRoute.Disabled(TranslateUnavailableReason.AWAITING_LANGUAGE),
            providers = descriptors,
            modelAvailability = emptyMap(),
        ),
    )

    /** Observable router state for the translate bar. */
    val state: StateFlow<TranslateRouterState> = _state.asStateFlow()

    /** Enabled providers in fallback order (on-device first, external handoff last). */
    val providers: List<TranslateProviderDescriptor> get() = descriptors

    /** Provider descriptor for a provider id reported in a translation result. */
    fun descriptorFor(providerId: String): TranslateProviderDescriptor? = descriptorsById[providerId]

    /**
     * Resolves the route for [targetLanguage], refreshes on-device model availability and
     * publishes the result to [state]. Never throws except for coroutine cancellation.
     */
    suspend fun refreshRoute(targetLanguage: String): TranslateRoute {
        val normalized = TranslationLanguages.normalizeTarget(targetLanguage)
        val availability = if (normalized == null) {
            ModelAvailability.Unknown
        } else {
            queryAvailability(normalized)
        }
        val route = computeRoute(normalized, availability)
        _state.update { current ->
            val availabilityMap = if (normalized == null) {
                current.modelAvailability
            } else {
                current.modelAvailability + (normalized to availability)
            }
            current.copy(
                targetLanguage = normalized,
                route = route,
                providers = descriptors,
                modelAvailability = availabilityMap,
            )
        }
        return route
    }

    /**
     * Queries on-device model availability for [targetLanguage], caches it in [state] and
     * returns it. Never throws except for coroutine cancellation.
     */
    suspend fun modelAvailability(targetLanguage: String): ModelAvailability {
        val normalized = TranslationLanguages.normalizeTarget(targetLanguage)
            ?: return ModelAvailability.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED)
        val availability = queryAvailability(normalized)
        recordAvailability(normalized, availability)
        return availability
    }

    /**
     * Downloads the on-device model for [targetLanguage] when allowed and not already present.
     * Progress (0..100, or [ModelAvailability.Downloading.INDETERMINATE]) is published to
     * [state] and forwarded to [onProgress]. Never throws except for coroutine cancellation.
     */
    suspend fun ensureModel(
        targetLanguage: String,
        onProgress: ((Int) -> Unit)? = null,
    ): ModelDownloadOutcome {
        val normalized = TranslationLanguages.normalizeTarget(targetLanguage)
            ?: return ModelDownloadOutcome.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED)
        if (!config.mlKitEnabled || effectiveOnDevice == null) {
            return ModelDownloadOutcome.Unavailable(ModelUnavailableReason.MLKIT_DISABLED)
        }
        val status = modelStatus
            ?: return ModelDownloadOutcome.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE)
        if (normalized !in status.supportedLanguages) {
            recordAvailability(
                normalized,
                ModelAvailability.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED),
            )
            return ModelDownloadOutcome.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED)
        }
        if (!config.allowModelDownload) {
            return ModelDownloadOutcome.Unavailable(ModelUnavailableReason.DOWNLOAD_NOT_ALLOWED)
        }

        val lock = downloadLocks.computeIfAbsent(normalized) { Mutex() }
        return lock.withLock {
            val before = queryAvailability(normalized)
            when (before) {
                is ModelAvailability.Available -> {
                    recordAvailability(normalized, before)
                    return@withLock ModelDownloadOutcome.AlreadyAvailable
                }
                is ModelAvailability.Unavailable -> {
                    if (before.reason != ModelUnavailableReason.DOWNLOAD_FAILED) {
                        recordAvailability(normalized, before)
                        return@withLock ModelDownloadOutcome.Unavailable(before.reason)
                    }
                }
                else -> Unit
            }

            publishDownloading(normalized, 0, onProgress)
            val downloaded = try {
                status.download(normalized) { progress ->
                    val clamped = progress.coerceIn(ModelAvailability.Downloading.INDETERMINATE, 100)
                    recordAvailability(normalized, ModelAvailability.Downloading(clamped))
                    onProgress?.invoke(clamped)
                }
            } catch (cancel: CancellationException) {
                recordAvailability(normalized, ModelAvailability.NeedsDownload)
                throw cancel
            } catch (_: Throwable) {
                false
            }
            val after = if (downloaded) {
                queryAvailability(normalized)
            } else {
                ModelAvailability.Unavailable(ModelUnavailableReason.DOWNLOAD_FAILED)
            }
            recordAvailability(normalized, after)
            when (after) {
                is ModelAvailability.Available -> ModelDownloadOutcome.Downloaded
                is ModelAvailability.Unavailable ->
                    ModelDownloadOutcome.Unavailable(after.reason)
                else -> ModelDownloadOutcome.Unavailable(ModelUnavailableReason.DOWNLOAD_FAILED)
            }
        }
    }

    /**
     * Translates [text] using the active route for [targetLanguage].
     *
     * With the on-device route active the text is sent only to the on-device provider, with
     * fallthrough to a typed handoff offer when the provider fails and handoff is enabled. With
     * the handoff route active the text is never passed to any provider; only a sanitized
     * handoff URL is produced. [pageUrl] is handed only to the external handoff provider.
     */
    suspend fun translate(
        text: String,
        sourceLanguage: String,
        targetLanguage: String,
        pageUrl: String? = null,
    ): RouterTranslateResult = translateTexts(listOf(text), sourceLanguage, targetLanguage, pageUrl)

    /** Batch variant of [translate]; page text is only sent to the on-device provider. */
    suspend fun translateTexts(
        texts: List<String>,
        sourceLanguage: String,
        targetLanguage: String,
        pageUrl: String? = null,
    ): RouterTranslateResult {
        val normalizedTarget = TranslationLanguages.normalizeTarget(targetLanguage)
            ?: return RouterTranslateResult.Unavailable(
                TranslateUnavailableReason.INVALID_LANGUAGE,
                ModelAvailability.Unknown,
            )
        val availability = queryAvailability(normalizedTarget)
        recordAvailability(normalizedTarget, availability)
        return when (val route = computeRoute(normalizedTarget, availability)) {
            is TranslateRoute.Disabled ->
                RouterTranslateResult.Unavailable(route.reason, availability)
            is TranslateRoute.OnDevice ->
                execute(onDeviceRegistry, sourceLanguage, targetLanguage, texts, pageUrl)
            is TranslateRoute.ExternalHandoff ->
                execute(handoffOnlyRegistry, sourceLanguage, targetLanguage, texts, pageUrl)
        }
    }

    /**
     * Translates extracted page [blocks] using W14-06's [TranslationChunker] plan (split long
     * blocks, batch requests, reassemble whitespace-preserving parts). All batches use the
     * route resolved at call time so the route cannot flap mid-page.
     */
    suspend fun translateBlocks(
        blocks: List<PageTextBlock>,
        sourceLanguage: String,
        targetLanguage: String,
        pageUrl: String? = null,
    ): RouterBlocksResult {
        if (blocks.isEmpty()) {
            return RouterBlocksResult.Failed(
                failure = TranslationFailure(kind = TranslationFailureKind.EMPTY_PAGE),
                attemptedProviders = emptyList(),
            )
        }
        val normalizedTarget = TranslationLanguages.normalizeTarget(targetLanguage)
            ?: return RouterBlocksResult.Unavailable(
                TranslateUnavailableReason.INVALID_LANGUAGE,
                ModelAvailability.Unknown,
            )
        val availability = queryAvailability(normalizedTarget)
        recordAvailability(normalizedTarget, availability)
        val registry = when (val route = computeRoute(normalizedTarget, availability)) {
            is TranslateRoute.Disabled -> return RouterBlocksResult.Unavailable(route.reason, availability)
            is TranslateRoute.OnDevice -> onDeviceRegistry
            is TranslateRoute.ExternalHandoff -> handoffOnlyRegistry
        }

        val plan = TranslationChunker.plan(blocks)
        if (plan.blocks.isEmpty() || plan.batches.isEmpty()) {
            return RouterBlocksResult.Failed(
                failure = TranslationFailure(kind = TranslationFailureKind.EMPTY_PAGE),
                attemptedProviders = emptyList(),
            )
        }

        val translatedParts = HashMap<Pair<Int, Int>, String>()
        var providerDescriptor: TranslateProviderDescriptor? = null

        for (batch in plan.batches) {
            val result = execute(
                registry = registry,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                texts = batch.items.map { it.text },
                pageUrl = pageUrl,
            )
            when (result) {
                is RouterTranslateResult.Translated -> {
                    if (result.texts.size != batch.items.size) {
                        return RouterBlocksResult.Failed(
                            failure = TranslationFailure(
                                kind = TranslationFailureKind.PROVIDER_FAILED,
                                retryable = true,
                                providerId = result.provider.id,
                            ),
                            attemptedProviders = listOf(result.provider),
                        )
                    }
                    if (providerDescriptor == null) providerDescriptor = result.provider
                    batch.items.forEachIndexed { index, item ->
                        translatedParts[item.blockId to item.partIndex] = result.texts[index]
                    }
                }
                is RouterTranslateResult.HandoffRequired -> return RouterBlocksResult.HandoffRequired(
                    handoff = result.handoff,
                    provider = result.provider,
                    failureKind = result.failureKind,
                )
                is RouterTranslateResult.Unavailable -> return RouterBlocksResult.Unavailable(
                    reason = result.reason,
                    model = result.model,
                )
                is RouterTranslateResult.Failed -> return RouterBlocksResult.Failed(
                    failure = result.failure,
                    attemptedProviders = result.attemptedProviders,
                )
            }
        }

        val provider = providerDescriptor ?: return RouterBlocksResult.Failed(
            failure = TranslationFailure(
                kind = TranslationFailureKind.PROVIDER_FAILED,
                retryable = true,
            ),
            attemptedProviders = emptyList(),
        )
        val assembled = TranslationChunker.reassemble(plan, translatedParts)
            ?: return RouterBlocksResult.Failed(
                failure = TranslationFailure(
                    kind = TranslationFailureKind.PROVIDER_FAILED,
                    retryable = true,
                    providerId = provider.id,
                ),
                attemptedProviders = listOf(provider),
            )
        val translatedBlocks = ArrayList<PageTextBlock>(plan.blocks.size)
        for (blockParts in plan.blocks) {
            val text = assembled[blockParts.blockId] ?: continue
            translatedBlocks += PageTextBlock(blockParts.blockId, text)
        }
        return RouterBlocksResult.Translated(translatedBlocks, provider)
    }

    /** Releases provider and model-status resources; safe to call more than once. */
    fun close() {
        runCatching { effectiveOnDevice?.close() }
        runCatching { effectiveHandoff?.close() }
        runCatching { modelStatus?.close() }
    }

    private suspend fun execute(
        registry: TranslationProviderRegistry,
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
        pageUrl: String?,
    ): RouterTranslateResult {
        val result = try {
            registry.translate(
                TranslationJob(
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    texts = texts,
                    pageUrl = pageUrl,
                ),
                providerTimeoutMs = providerTimeoutMs,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            return RouterTranslateResult.Failed(
                failure = TranslationFailure(kind = TranslationFailureKind.PROVIDER_FAILED),
                attemptedProviders = emptyList(),
            )
        }
        return when (result) {
            is TranslationResult.Translated -> RouterTranslateResult.Translated(
                texts = result.texts,
                provider = descriptorById(result.providerId),
            )
            is TranslationResult.HandoffRequired -> RouterTranslateResult.HandoffRequired(
                handoff = result.handoff,
                provider = handoffDescriptor
                    ?: descriptorById(result.attemptedProviderIds.lastOrNull()),
                failureKind = result.lastFailure?.kind,
            )
            is TranslationResult.Failed -> RouterTranslateResult.Failed(
                failure = result.failure,
                attemptedProviders = result.attemptedProviderIds.mapNotNull { descriptorsById[it] },
            )
        }
    }

    private suspend fun queryAvailability(normalizedLanguage: String): ModelAvailability {
        if (!config.mlKitEnabled || effectiveOnDevice == null) {
            return ModelAvailability.Unavailable(ModelUnavailableReason.MLKIT_DISABLED)
        }
        val status = modelStatus
            ?: return ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE)
        if (normalizedLanguage !in status.supportedLanguages) {
            return ModelAvailability.Unavailable(ModelUnavailableReason.LANGUAGE_NOT_SUPPORTED)
        }
        return try {
            status.availability(normalizedLanguage)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            ModelAvailability.Unavailable(ModelUnavailableReason.ENGINE_UNAVAILABLE)
        }
    }

    private fun computeRoute(
        normalizedTarget: String?,
        availability: ModelAvailability,
    ): TranslateRoute {
        if (normalizedTarget == null) {
            return TranslateRoute.Disabled(TranslateUnavailableReason.INVALID_LANGUAGE)
        }
        val onDevice = onDeviceDescriptor
        if (onDevice != null && availability is ModelAvailability.Available) {
            return TranslateRoute.OnDevice(onDevice, availability)
        }
        val handoff = handoffDescriptor
        if (handoff != null) {
            return TranslateRoute.ExternalHandoff(handoff, availability)
        }
        val reason = if (onDevice == null) {
            TranslateUnavailableReason.ROUTER_DISABLED
        } else {
            TranslateUnavailableReason.ON_DEVICE_UNAVAILABLE
        }
        return TranslateRoute.Disabled(reason)
    }

    private fun publishDownloading(
        language: String,
        progress: Int,
        onProgress: ((Int) -> Unit)?,
    ) {
        recordAvailability(language, ModelAvailability.Downloading(progress))
        onProgress?.invoke(progress)
    }

    private fun recordAvailability(language: String, availability: ModelAvailability) {
        _state.update { current ->
            val resolvedRoute = when (current.targetLanguage) {
                language, null -> computeRoute(language, availability)
                else -> current.route
            }
            current.copy(
                targetLanguage = current.targetLanguage ?: language,
                route = resolvedRoute,
                providers = descriptors,
                modelAvailability = current.modelAvailability + (language to availability),
            )
        }
    }

    private fun descriptorById(providerId: String?): TranslateProviderDescriptor {
        val id = providerId ?: ""
        descriptorsById[id]?.let { return it }
        val onDevice = id.isNotEmpty() && id == onDeviceProvider?.id
        return TranslateProviderDescriptor(
            id = id,
            displayName = if (onDevice) {
                TranslateProviderLabels.ON_DEVICE
            } else {
                TranslateProviderLabels.EXTERNAL_HANDOFF
            },
            onDevice = onDevice,
        )
    }
}
