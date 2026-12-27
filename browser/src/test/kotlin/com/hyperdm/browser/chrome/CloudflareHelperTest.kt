package com.hyperdm.browser.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareHelperTest {

    private fun input(title: String = "", url: String = "https://example.test/page") =
        CloudflarePageInput(title = title, url = url)

    // --- Detection ---

    @Test
    fun `ordinary pages are not Cloudflare interstitials`() {
        val assessment = CloudflareHelper.assess(
            input(title = "Example Domain", url = "https://example.test/page?q=1"),
        )

        assertEquals(CloudflareAssessment.NotDetected, assessment)
        assertFalse(CloudflareHelper.isCloudflareChallenge(input(title = "Example Domain")))
        assertEquals(
            CloudflareDecision.NoAction(CloudflareStopReason.NOT_CLOUDFLARE),
            CloudflareHelper.decide(input(title = "Example Domain")),
        )
    }

    @Test
    fun `challenge titles are detected case-insensitively`() {
        val justAMoment = CloudflareHelper.assess(input(title = "Just a moment..."))
        assertTrue(justAMoment is CloudflareAssessment.Detected)
        justAMoment as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.VERIFYING, justAMoment.kind)
        assertTrue(CloudflareSignal.TITLE_JUST_A_MOMENT in justAMoment.signals)

        val uppercase = CloudflareHelper.assess(input(title = "JUST A MOMENT"))
        assertTrue(uppercase is CloudflareAssessment.Detected)

        val checking = CloudflareHelper.assess(
            input(title = "Checking your browser before accessing example.test."),
        )
        checking as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.VERIFYING, checking.kind)
        assertTrue(CloudflareSignal.TITLE_CHECKING_BROWSER in checking.signals)

        val secureConnection = CloudflareHelper.assess(
            input(title = "Checking if the site connection is secure"),
        )
        assertTrue(secureConnection is CloudflareAssessment.Detected)

        val human = CloudflareHelper.assess(input(title = "Verify you are human"))
        human as CloudflareAssessment.Detected
        assertTrue(CloudflareSignal.TITLE_VERIFY_HUMAN in human.signals)

        val humanA = CloudflareHelper.assess(input(title = "Verify you are a human"))
        assertTrue(humanA is CloudflareAssessment.Detected)
    }

    @Test
    fun `block pages are classified as blocked`() {
        val attention = CloudflareHelper.assess(input(title = "Attention Required! | Cloudflare"))
        attention as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.BLOCKED, attention.kind)
        assertTrue(CloudflareSignal.TITLE_CLOUDFLARE_BLOCK in attention.signals)

        val accessDenied = CloudflareHelper.assess(
            input(title = "Access denied | example.test used Cloudflare to restrict access"),
        )
        accessDenied as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.BLOCKED, accessDenied.kind)

        val blocked = CloudflareHelper.assess(
            input(title = "Sorry, you have been blocked. Cloudflare Ray ID: 123"),
        )
        blocked as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.BLOCKED, blocked.kind)

        // Generic access-denied pages without a Cloudflare hint are not flagged.
        assertEquals(
            CloudflareAssessment.NotDetected,
            CloudflareHelper.assess(input(title = "Access denied")),
        )
    }

    @Test
    fun `zero-width and whitespace obfuscation does not hide a title signal`() {
        val assessment = CloudflareHelper.assess(
            input(title = "  Just\u200B  a\uFEFF moment...  "),
        )

        assertTrue(assessment is CloudflareAssessment.Detected)
        assertTrue(CloudflareSignal.TITLE_JUST_A_MOMENT in (assessment as CloudflareAssessment.Detected).signals)
    }

    @Test
    fun `url structure signals are detected without exposing the url`() {
        val host = CloudflareHelper.assess(
            input(url = "https://challenges.cloudflare.com/turnstile/v0/api.js"),
        )
        host as CloudflareAssessment.Detected
        assertEquals(CloudflareChallengeKind.VERIFYING, host.kind)
        assertTrue(CloudflareSignal.URL_CHALLENGE_HOST in host.signals)

        val subHost = CloudflareHelper.assess(
            input(url = "https://sub.challenges.cloudflare.com/x"),
        )
        subHost as CloudflareAssessment.Detected
        assertTrue(CloudflareSignal.URL_CHALLENGE_HOST in subHost.signals)

        val platform = CloudflareHelper.assess(
            input(url = "https://example.test/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1"),
        )
        platform as CloudflareAssessment.Detected
        assertTrue(CloudflareSignal.URL_CHALLENGE_PLATFORM in platform.signals)

        val chk = CloudflareHelper.assess(
            input(url = "https://example.test/cdn-cgi/l/chk_jschl?x=1"),
        )
        chk as CloudflareAssessment.Detected
        assertTrue(CloudflareSignal.URL_CHALLENGE_PLATFORM in chk.signals)

        val token = CloudflareHelper.assess(
            input(url = "https://example.test/?__cf_chl_tk=abc123"),
        )
        token as CloudflareAssessment.Detected
        assertTrue(CloudflareSignal.URL_CF_CHL_TOKEN in token.signals)
    }

    @Test
    fun `malformed or oversized urls do not crash and title still decides`() {
        assertEquals(
            CloudflareAssessment.NotDetected,
            CloudflareHelper.assess(input(url = "https://[bad")),
        )
        assertEquals(
            CloudflareAssessment.NotDetected,
            CloudflareHelper.assess(input(url = "not a url")),
        )
        val detectedByTitle = CloudflareHelper.assess(
            input(title = "Just a moment...", url = "https://[bad"),
        )
        assertTrue(detectedByTitle is CloudflareAssessment.Detected)

        val giantUrl = "https://challenges.cloudflare.com/" + "a".repeat(5_000)
        assertEquals(CloudflareAssessment.NotDetected, CloudflareHelper.assess(input(url = giantUrl)))

        val latePhrase = "x".repeat(CloudflareHelper.MAX_TITLE_INSPECT_LENGTH) + " just a moment"
        assertEquals(
            CloudflareAssessment.NotDetected,
            CloudflareHelper.assess(input(title = latePhrase)),
        )
    }

    // --- Back-off decisions ---

    @Test
    fun `default back-off waits 5 10 20 then capped 25 seconds within 60 second budget`() {
        val challenge = input(title = "Just a moment...")
        var state = CloudflareRetryState()
        val delays = mutableListOf<Long>()

        repeat(4) { index ->
            val decision = CloudflareHelper.decide(challenge, state)
            decision as CloudflareDecision.WaitThenReload
            assertEquals(index + 1, decision.attempt)
            assertEquals(CloudflareChallengeKind.VERIFYING, decision.kind)
            delays += decision.delayMs
            state = decision.nextState
        }

        assertEquals(listOf(5_000L, 10_000L, 20_000L, 25_000L), delays)
        assertEquals(60_000L, state.waitedMs)
        assertEquals(4, state.attempts)

        val exhausted = CloudflareHelper.decide(challenge, state)
        assertEquals(
            CloudflareChallengeKind.VERIFYING,
            (exhausted as CloudflareDecision.Stop).kind,
        )
        assertEquals(CloudflareStopReason.ATTEMPTS_EXHAUSTED, exhausted.reason)
        assertEquals(CloudflareAction.STOP, exhausted.action)
        assertEquals(state, exhausted.state)
    }

    @Test
    fun `block pages use the same bounded back-off`() {
        val blocked = input(title = "Attention Required! | Cloudflare")
        val decision = CloudflareHelper.decide(blocked)

        decision as CloudflareDecision.WaitThenReload
        assertEquals(CloudflareChallengeKind.BLOCKED, decision.kind)
        assertEquals(5_000L, decision.delayMs)
        assertEquals(1, decision.attempt)
    }

    @Test
    fun `budget stops the loop once less than the base delay remains`() {
        val challenge = input(title = "Just a moment...")
        val policy = CloudflareRetryPolicy(
            baseDelayMs = 5_000L,
            maxDelayMs = 40_000L,
            totalBudgetMs = 12_000L,
            maxAttempts = 10,
        )

        val first = CloudflareHelper.decide(challenge, CloudflareRetryState(), policy)
        first as CloudflareDecision.WaitThenReload
        assertEquals(5_000L, first.delayMs)
        assertEquals(CloudflareRetryState(attempts = 1, waitedMs = 5_000L), first.nextState)

        // The 10 s doubling is clipped to the 7 s left in the budget.
        val second = CloudflareHelper.decide(challenge, first.nextState, policy)
        second as CloudflareDecision.WaitThenReload
        assertEquals(7_000L, second.delayMs)
        assertEquals(2, second.attempt)
        assertEquals(12_000L, second.nextState.waitedMs)

        val third = CloudflareHelper.decide(challenge, second.nextState, policy)
        third as CloudflareDecision.Stop
        assertEquals(CloudflareStopReason.BUDGET_EXHAUSTED, third.reason)
        assertEquals(CloudflareAction.STOP, third.action)
    }

    @Test
    fun `budget below the base delay stops immediately`() {
        val challenge = input(title = "Just a moment...")
        val policy = CloudflareRetryPolicy(
            baseDelayMs = 5_000L,
            maxDelayMs = 60_000L,
            totalBudgetMs = 8_000L,
            maxAttempts = 4,
        )
        val state = CloudflareRetryState(attempts = 1, waitedMs = 5_000L)

        val decision = CloudflareHelper.decide(challenge, state, policy)
        decision as CloudflareDecision.Stop
        assertEquals(CloudflareStopReason.BUDGET_EXHAUSTED, decision.reason)
        assertEquals(state, decision.state)
    }

    @Test
    fun `policy validates its bounds`() {
        assertThrows { CloudflareRetryPolicy(baseDelayMs = 0L) }
        assertThrows { CloudflareRetryPolicy(baseDelayMs = 5_000L, maxDelayMs = 4_000L) }
        assertThrows { CloudflareRetryPolicy(baseDelayMs = 5_000L, totalBudgetMs = 4_000L) }
        assertThrows { CloudflareRetryPolicy(maxAttempts = 0) }
    }

    @Test
    fun `results never echo the raw url title or token`() {
        val secretToken = "SECRET_TOKEN_123"
        val rawUrl = "https://challenges.cloudflare.com/?__cf_chl_tk=$secretToken"
        val rawTitle = "Just a moment... private-title-marker"
        val page = CloudflarePageInput(title = rawTitle, url = rawUrl)

        val assessment = CloudflareHelper.assess(page)
        val decision = CloudflareHelper.decide(page)

        assertTrue(assessment is CloudflareAssessment.Detected)
        assertTrue(decision is CloudflareDecision.WaitThenReload)
        for (rendered in listOf(assessment.toString(), decision.toString())) {
            assertFalse(rendered.contains(secretToken))
            assertFalse(rendered.contains("private-title-marker"))
            assertFalse(rendered.contains("challenges.cloudflare.com"))
            assertFalse(rendered.contains("https://"))
        }
        assertEquals(CloudflareAction.WAIT_THEN_RELOAD, decision.action)
    }

    private fun assertThrows(block: () -> Unit) {
        var thrown = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue("expected IllegalArgumentException", thrown)
    }
}
