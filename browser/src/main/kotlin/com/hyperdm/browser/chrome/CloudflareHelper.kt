package com.hyperdm.browser.chrome

import java.net.URI

/** One structural hint that the page in front of the user is a Cloudflare check. */
enum class CloudflareSignal {
    /** Title says "Just a moment..." (managed challenge). */
    TITLE_JUST_A_MOMENT,

    /** Title says the browser is being checked before access. */
    TITLE_CHECKING_BROWSER,

    /** Title asks the visitor to verify they are human. */
    TITLE_VERIFY_HUMAN,

    /** Title is a Cloudflare block/attention page ("Attention Required", "Access denied ... Cloudflare"). */
    TITLE_CLOUDFLARE_BLOCK,

    /** URL host is challenges.cloudflare.com. */
    URL_CHALLENGE_HOST,

    /** URL path is a Cloudflare challenge-platform route. */
    URL_CHALLENGE_PLATFORM,

    /** URL carries a __cf_chl_ token. */
    URL_CF_CHL_TOKEN,
}

/** How the Cloudflare interstitial presents itself. */
enum class CloudflareChallengeKind {
    NONE,

    /** An interactive check ("Just a moment", verify you are human, challenge platform). */
    VERIFYING,

    /** A block/attention page ("Attention Required", "Access denied ... Cloudflare"). */
    BLOCKED,
}

/** Typed result of inspecting the supplied page title and URL. */
sealed interface CloudflareAssessment {
    data object NotDetected : CloudflareAssessment

    data class Detected(
        val kind: CloudflareChallengeKind,
        val signals: Set<CloudflareSignal>,
    ) : CloudflareAssessment
}

/**
 * The only two page facts the helper inspects: the title GeckoView reported and the tab URL.
 *
 * Neither is logged, stored, or echoed back in [CloudflareAssessment] or [CloudflareDecision]; a
 * test asserts no raw URL/title text leaks through those results.
 */
data class CloudflarePageInput(
    val title: String,
    val url: String,
)

/** Progress through the "Fix Cloudflare issue" back-off (2.1.24 waits 5–60 s, then reloads). */
data class CloudflareRetryState(
    /** Number of wait-then-reload cycles already scheduled. */
    val attempts: Int = 0,
    /** Total milliseconds already spent waiting. */
    val waitedMs: Long = 0L,
)

/**
 * Back-off bounds for the helper. Defaults stay inside the catalog's 5–60 second window: at most
 * four reloads after 5 s, 10 s, 20 s and a final capped 25 s (60 s total budget).
 */
data class CloudflareRetryPolicy(
    val baseDelayMs: Long = 5_000L,
    val maxDelayMs: Long = 60_000L,
    val totalBudgetMs: Long = 60_000L,
    val maxAttempts: Int = 4,
) {
    init {
        require(baseDelayMs > 0L) { "baseDelayMs must be positive" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs must be at least baseDelayMs" }
        require(totalBudgetMs >= baseDelayMs) { "totalBudgetMs must be at least baseDelayMs" }
        require(maxAttempts > 0) { "maxAttempts must be positive" }
    }
}

/** Action the browser UI should take. The helper never fetches or bypasses the challenge itself. */
enum class CloudflareAction {
    NONE,
    WAIT_THEN_RELOAD,
    STOP,
}

/** Why no reload was scheduled. */
enum class CloudflareStopReason {
    NOT_CLOUDFLARE,
    ATTEMPTS_EXHAUSTED,
    BUDGET_EXHAUSTED,
}

/** Typed decision for one attempt; contains no raw URL or title. */
sealed interface CloudflareDecision {
    val action: CloudflareAction

    data class NoAction(val reason: CloudflareStopReason) : CloudflareDecision {
        override val action: CloudflareAction get() = CloudflareAction.NONE
    }

    data class WaitThenReload(
        val delayMs: Long,
        val attempt: Int,
        val kind: CloudflareChallengeKind,
        val nextState: CloudflareRetryState,
    ) : CloudflareDecision {
        override val action: CloudflareAction get() = CloudflareAction.WAIT_THEN_RELOAD
    }

    data class Stop(
        val reason: CloudflareStopReason,
        val kind: CloudflareChallengeKind,
        val state: CloudflareRetryState,
    ) : CloudflareDecision {
        override val action: CloudflareAction get() = CloudflareAction.STOP
    }
}

/**
 * Pure decision logic for the "Fix Cloudflare issue" helper (2.1.24).
 *
 * It only recognises Cloudflare challenge/interstitial pages from the supplied title and URL and
 * chooses when to reload the page on the user's behalf after a bounded back-off. It never solves,
 * scripts around, spoofs headers for, or otherwise bypasses Cloudflare protection: the user still
 * completes any interactive check in the page, and the UI reloads at most within the 5–60 s
 * back-off window. Inputs are bounded, invisible formatting characters are ignored, and nothing
 * here logs or returns raw URLs, titles, or tokens.
 */
object CloudflareHelper {
    /** Title prefix inspected; longer titles are truncated before matching. */
    const val MAX_TITLE_INSPECT_LENGTH: Int = 512

    /** Longest URL inspected for structural challenge signals. */
    const val MAX_URL_INSPECT_LENGTH: Int = 4_096

    val DEFAULT_POLICY = CloudflareRetryPolicy()

    private const val CHALLENGE_HOST = "challenges.cloudflare.com"

    /** True when the supplied title/URL looks like a Cloudflare check or block page. */
    fun isCloudflareChallenge(input: CloudflarePageInput): Boolean =
        assess(input) is CloudflareAssessment.Detected

    /** Classifies the page from its title and URL without echoing either in the result. */
    fun assess(input: CloudflarePageInput): CloudflareAssessment {
        val signals = LinkedHashSet<CloudflareSignal>()
        signals += titleSignals(input.title)
        signals += urlSignals(input.url)
        if (signals.isEmpty()) return CloudflareAssessment.NotDetected
        val kind = if (CloudflareSignal.TITLE_CLOUDFLARE_BLOCK in signals) {
            CloudflareChallengeKind.BLOCKED
        } else {
            CloudflareChallengeKind.VERIFYING
        }
        return CloudflareAssessment.Detected(kind = kind, signals = signals.toSet())
    }

    /**
     * Chooses the next action for [input] given how far the back-off has progressed.
     *
     * Without a detected Cloudflare check the result is [CloudflareDecision.NoAction]. Otherwise it
     * schedules a reload after an exponentially growing delay (base, 2x, 4x, ... capped at
     * [CloudflareRetryPolicy.maxDelayMs] and at the remaining budget) until either
     * [CloudflareRetryPolicy.maxAttempts] reloads were scheduled or the total budget is spent; it
     * then returns [CloudflareDecision.Stop] so the UI asks the user to finish the check manually.
     */
    fun decide(
        input: CloudflarePageInput,
        state: CloudflareRetryState = CloudflareRetryState(),
        policy: CloudflareRetryPolicy = DEFAULT_POLICY,
    ): CloudflareDecision {
        val assessment = assess(input)
        if (assessment !is CloudflareAssessment.Detected) {
            return CloudflareDecision.NoAction(CloudflareStopReason.NOT_CLOUDFLARE)
        }
        if (state.attempts >= policy.maxAttempts) {
            return CloudflareDecision.Stop(
                reason = CloudflareStopReason.ATTEMPTS_EXHAUSTED,
                kind = assessment.kind,
                state = state,
            )
        }
        val remaining = policy.totalBudgetMs - state.waitedMs
        if (remaining < policy.baseDelayMs) {
            return CloudflareDecision.Stop(
                reason = CloudflareStopReason.BUDGET_EXHAUSTED,
                kind = assessment.kind,
                state = state,
            )
        }
        var delay = policy.baseDelayMs
        repeat(state.attempts) {
            delay = (delay * 2L).coerceAtMost(policy.maxDelayMs)
        }
        val cappedDelay = minOf(delay, policy.maxDelayMs, remaining)
        val nextState = CloudflareRetryState(
            attempts = state.attempts + 1,
            waitedMs = state.waitedMs + cappedDelay,
        )
        return CloudflareDecision.WaitThenReload(
            delayMs = cappedDelay,
            attempt = nextState.attempts,
            kind = assessment.kind,
            nextState = nextState,
        )
    }

    private fun titleSignals(rawTitle: String): Set<CloudflareSignal> {
        val title = normalizeTitle(rawTitle)
        if (title.isEmpty()) return emptySet()
        val signals = LinkedHashSet<CloudflareSignal>()
        if (title.contains("just a moment")) signals += CloudflareSignal.TITLE_JUST_A_MOMENT
        if (title.contains("checking your browser") ||
            title.contains("checking if the site connection is secure")
        ) {
            signals += CloudflareSignal.TITLE_CHECKING_BROWSER
        }
        if (title.contains("verify you are human") || title.contains("verify you are a human")) {
            signals += CloudflareSignal.TITLE_VERIFY_HUMAN
        }
        val blockTitle = title.contains("attention required") ||
            (title.contains("cloudflare") &&
                (title.contains("access denied") || title.contains("you have been blocked")))
        if (blockTitle) signals += CloudflareSignal.TITLE_CLOUDFLARE_BLOCK
        return signals
    }

    private fun urlSignals(rawUrl: String): Set<CloudflareSignal> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_INSPECT_LENGTH) return emptySet()
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return emptySet()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return emptySet()
        val signals = LinkedHashSet<CloudflareSignal>()
        val host = uri.host?.lowercase().orEmpty()
        if (host == CHALLENGE_HOST || host.endsWith(".$CHALLENGE_HOST")) {
            signals += CloudflareSignal.URL_CHALLENGE_HOST
        }
        val path = uri.rawPath?.lowercase().orEmpty()
        if (path.contains("/cdn-cgi/challenge-platform") || path.contains("/cdn-cgi/l/chk_")) {
            signals += CloudflareSignal.URL_CHALLENGE_PLATFORM
        }
        val query = uri.rawQuery?.lowercase().orEmpty()
        if (query.contains("__cf_chl_") || path.contains("__cf_chl_")) {
            signals += CloudflareSignal.URL_CF_CHL_TOKEN
        }
        return signals
    }

    /**
     * Bounds, lowercases, and collapses whitespace in the title while removing control and
     * invisible formatting characters, so trivial obfuscation does not hide a known phrase.
     */
    private fun normalizeTitle(rawTitle: String): String {
        if (rawTitle.isEmpty()) return ""
        val bounded = rawTitle.take(MAX_TITLE_INSPECT_LENGTH)
        val out = StringBuilder(bounded.length)
        for (ch in bounded) {
            if (ch.isISOControl() || ch.isInvisibleFormatChar()) continue
            val lower = ch.lowercaseChar()
            if (lower.isWhitespace()) {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else {
                out.append(lower)
            }
        }
        while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
        return out.toString()
    }

    private fun Char.isInvisibleFormatChar(): Boolean {
        val code = code
        return code == 0x00AD ||
            code == 0x061C ||
            code == 0x180E ||
            code == 0xFEFF ||
            code == 0x2060 ||
            code in 0x200B..0x200F ||
            code in 0x202A..0x202E ||
            code in 0x2061..0x2064 ||
            code in 0x2066..0x2069
    }
}
