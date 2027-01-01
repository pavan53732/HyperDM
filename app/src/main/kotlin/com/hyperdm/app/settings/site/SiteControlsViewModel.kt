package com.hyperdm.app.settings.site

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.manage.SavedPopupException
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.RelaxationRecord
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

// --------------------------------------------------------------------- pure model
//
// Everything in this section is plain Kotlin (no Compose or Android types), so the JVM
// unit tests exercise it directly. The composables consume the model.

/** One site with saved overrides, formatted for display. */
data class SiteOverrideRow(
    /** Raw site key used for callbacks; never rendered. */
    val siteKey: String,
    val siteLabel: String,
    val networkFilteringEnabled: Boolean,
    val cosmeticRulesEnabled: Boolean,
    val overlayNeutralizationEnabled: Boolean,
    val relaxed: Boolean,
    val levelLabel: UiText,
    val toggleSummary: UiText,
)

/** Active temporary relaxation for the current tab. */
data class RelaxationRow(
    val siteKey: String,
    val siteLabel: String,
    val remainingLabel: UiText,
)

/** One saved popup exception, formatted for display. */
data class ExceptionRow(
    /** Raw source site key used for revoke callbacks; never rendered. */
    val sourceSite: String,
    /** Raw exact destination origin used for revoke callbacks; never rendered. */
    val destinationOrigin: String,
    val sourceLabel: String,
    val destinationLabel: String,
    val label: UiText,
)

/** Display-ready state of the site controls screen. */
data class SiteControlsModel(
    val overrides: List<SiteOverrideRow> = emptyList(),
    val relaxation: RelaxationRow? = null,
    val exceptions: List<ExceptionRow> = emptyList(),
) {
    val overrideCount: Int get() = overrides.size
    val exceptionCount: Int get() = exceptions.size
    val isEmpty: Boolean get() = overrides.isEmpty() && exceptions.isEmpty() && relaxation == null
}

/**
 * Reduces an arbitrary URL, origin, or host to its host: drops the scheme, credentials,
 * port, path, query, and fragment. Defensive guarantee that the screen never renders a full
 * URL or credential material.
 */
fun redactedHost(raw: String): String {
    var value = raw.trim()
    if (value.isEmpty()) return ""
    val scheme = value.indexOf("://")
    if (scheme >= 0) value = value.substring(scheme + 3)
    value = value.substringBefore('/').substringBefore('?').substringBefore('#')
    value = value.substringAfterLast('@')
    value = if (value.startsWith("[")) {
        val end = value.indexOf(']')
        if (end > 0) value.substring(0, end + 1) else value
    } else {
        value.substringBefore(':')
    }
    return value.ifBlank { "" }
}

/** Short summary of the three per-site protection toggles. */
fun toggleSummary(network: Boolean, cosmetic: Boolean, overlay: Boolean): UiText {
    val on = buildList {
        if (network) add(UiText.of(R.string.site_toggle_network_filtering))
        if (cosmetic) add(UiText.of(R.string.site_toggle_cosmetic_rules))
        if (overlay) add(UiText.of(R.string.site_toggle_overlay_neutralization))
    }
    return when (on.size) {
        3 -> UiText.of(R.string.site_toggle_all_on)
        0 -> UiText.of(R.string.site_toggle_all_off)
        1 -> UiText.of(R.string.site_toggle_on_one, on[0])
        else -> UiText.of(R.string.site_toggle_on_two, on[0], on[1])
    }
}

/**
 * Remaining lifetime of a temporary relaxation. A non-positive expiry means the record lasts
 * "until you leave the site"; a sub-second remainder rounds up so an active record never shows
 * "0m 0s".
 */
fun relaxationRemainingLabel(expiresAtEpochMs: Long, nowMs: Long): UiText {
    if (expiresAtEpochMs <= 0L) return UiText.of(R.string.protection_until_leave)
    val remainingMs = expiresAtEpochMs - nowMs
    if (remainingMs <= 0L) return UiText.of(R.string.protection_expired)
    val totalSeconds = (remainingMs + 999L) / 1000L
    return UiText.of(
        R.string.protection_expires_in,
        totalSeconds / 60,
        totalSeconds % 60,
    )
}

/** A displayable host, or the localized "unknown site" placeholder. */
private fun hostText(raw: String): Any =
    redactedHost(raw).ifBlank { UiText.of(R.string.site_unknown_site) }

/** The architecture's saved-exception wording, with hosts only. */
fun popupExceptionLabel(sourceSite: String, destinationOrigin: String): UiText =
    UiText.of(
        R.string.site_popup_exception_label,
        hostText(destinationOrigin),
        hostText(sourceSite),
    )

/** Builds the screen model from store snapshots, the active relaxation, and [nowMs]. */
fun siteControlsModel(
    overrides: List<SiteControlState>,
    exceptions: List<SavedPopupException>,
    relaxation: RelaxationRecord?,
    nowMs: Long,
): SiteControlsModel = SiteControlsModel(
    overrides = overrides.map { state ->
        SiteOverrideRow(
            siteKey = state.site.value,
            siteLabel = redactedHost(state.site.value),
            networkFilteringEnabled = state.networkFilteringEnabled,
            cosmeticRulesEnabled = state.cosmeticRulesEnabled,
            overlayNeutralizationEnabled = state.overlayNeutralizationEnabled,
            relaxed = state.relaxed,
            levelLabel = UiText.of(
                if (state.relaxed) R.string.protection_level_relaxed
                else R.string.protection_level_standard,
            ),
            toggleSummary = toggleSummary(
                network = state.networkFilteringEnabled,
                cosmetic = state.cosmeticRulesEnabled,
                overlay = state.overlayNeutralizationEnabled,
            ),
        )
    },
    relaxation = relaxation?.let { record ->
        RelaxationRow(
            siteKey = record.site.value,
            siteLabel = redactedHost(record.site.value),
            remainingLabel = relaxationRemainingLabel(record.expiresAtEpochMs, nowMs),
        )
    },
    exceptions = exceptions.map { exception ->
        ExceptionRow(
            sourceSite = exception.sourceSite.value,
            destinationOrigin = exception.destinationOrigin,
            sourceLabel = redactedHost(exception.sourceSite.value),
            destinationLabel = redactedHost(exception.destinationOrigin),
            label = popupExceptionLabel(exception.sourceSite.value, exception.destinationOrigin),
        )
    },
)

// ----------------------------------------------------------------------- view model

/**
 * State adapter for the site controls screen over the shared [SiteControlStore].
 *
 * [protection] is the active tab's controller; when wired, its temporary relaxation is shown
 * with a live countdown and Undo. The store is Room-backed, so overrides and saved exceptions
 * survive process death.
 */
class SiteControlsViewModel(
    private val store: SiteControlStore,
    private val protection: TabProtectionController? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val _ui = MutableStateFlow(SiteControlsModel())
    val ui: StateFlow<SiteControlsModel> = _ui.asStateFlow()

    private var ticker: Job? = null

    init {
        refresh()
        protection?.let { controller ->
            viewModelScope.launch { controller.state.collect { refresh() } }
        }
    }

    fun refresh() {
        updateModel()
        syncTicker()
    }

    fun setNetworkFiltering(site: String, enabled: Boolean) =
        mutate { store.setNetworkFiltering(SiteKey(site), enabled) }

    fun setCosmeticRules(site: String, enabled: Boolean) =
        mutate { store.setCosmeticRules(SiteKey(site), enabled) }

    fun setOverlayNeutralization(site: String, enabled: Boolean) =
        mutate { store.setOverlayNeutralization(SiteKey(site), enabled) }

    /**
     * Persists a site's Standard/Relaxed protection level and applies it to the bound tab.
     *
     * The store is Room-backed, so the write runs on IO; the tab controller is main-thread
     * confined, so its relaxation is applied back on Main.
     */
    fun setProtectionLevel(site: String, relaxed: Boolean) {
        val key = SiteKey(site)
        val level = if (relaxed) ProtectionLevel.RELAXED else ProtectionLevel.STANDARD
        viewModelScope.launch(Dispatchers.IO) {
            store.setProtectionLevel(key, level)
            withContext(Dispatchers.Main) {
                when (level) {
                    ProtectionLevel.RELAXED -> protection?.relaxForSite(key)
                    ProtectionLevel.STANDARD -> protection?.undoRelaxation()
                }
                refresh()
            }
        }
    }

    /**
     * Runs a store mutation (which may write to Room) off the main thread, then refreshes the
     * screen state on it.
     *
     * [block] is a suspend lambda so callers can use the store's non-blocking `*Suspend`
     * persistence variants instead of parking an IO thread on a blocking call.
     */
    private fun mutate(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            block()
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    fun undoRelaxation() {
        protection?.undoRelaxation(clock())
        refresh()
    }

    fun revokeException(sourceSite: String, destinationOrigin: String) =
        mutate { store.revokePopupException(SiteKey(sourceSite), destinationOrigin) }

    private fun updateModel() {
        val now = clock()
        _ui.value = siteControlsModel(
            overrides = store.snapshotAll(),
            exceptions = store.savedPopupExceptions(),
            relaxation = protection?.snapshot(now)?.relaxation,
            nowMs = now,
        )
    }

    /** Keeps a one-second countdown running only while a relaxation has an expiry. */
    private fun syncTicker() {
        val controller = protection ?: return
        val relaxation = controller.snapshot(clock()).relaxation
        val needsTick = relaxation != null && relaxation.expiresAtEpochMs > 0L
        if (!needsTick) {
            ticker?.cancel()
            ticker = null
            return
        }
        if (ticker?.isActive == true) return
        ticker = viewModelScope.launch {
            while (true) {
                delay(TICK_MS)
                updateModel()
                val current = controller.snapshot(clock()).relaxation
                if (current == null || current.expiresAtEpochMs <= clock()) break
            }
        }
    }

    companion object {
        private const val TICK_MS = 1_000L

        /** Factory for the lead's navigation graph; [store] should be the shared instance. */
        fun factory(
            store: SiteControlStore,
            protection: TabProtectionController? = null,
            clock: () -> Long = System::currentTimeMillis,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { SiteControlsViewModel(store, protection, clock) }
        }
    }
}
