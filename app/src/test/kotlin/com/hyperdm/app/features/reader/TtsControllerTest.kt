package com.hyperdm.app.features.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TtsControllerTest {

    private val text = "First sentence. Second sentence. Third sentence."

    private fun controller(engine: FakeTtsEngine, maxChars: Int = 16) = TtsController(engine, maxChars)

    @Test
    fun speakWaitsForEngineReadyThenQueuesChunksInOrder() {
        val engine = FakeTtsEngine()
        val c = controller(engine)
        val locale = Locale.forLanguageTag("en-GB")

        assertTrue(c.speak("Article", text, locale))
        assertEquals(TtsStatus.PREPARING, c.state.value.status)
        assertEquals("Article", c.state.value.title)
        assertEquals(locale, engine.initializedLocale)
        assertEquals(0, engine.spoken.size)

        engine.ready(true)
        val state = c.state.value
        assertEquals(TtsStatus.SPEAKING, state.status)
        assertEquals(3, state.chunkCount)
        assertEquals(0, state.chunkIndex)
        assertEquals("First sentence.", state.chunkText)
        assertEquals(3, engine.spoken.size)
        assertTrue(engine.spoken[0].flush)
        assertFalse(engine.spoken[1].flush)
        assertFalse(engine.spoken[2].flush)
        assertEquals("First sentence.", engine.spoken[0].text)
        assertEquals("Second sentence.", engine.spoken[1].text)
        assertEquals("Third sentence.", engine.spoken[2].text)
        // Utterance ids encode session and chunk index and are unique per chunk.
        assertEquals(3, engine.spoken.map { it.utteranceId }.toSet().size)

        engine.start(engine.spoken[0].utteranceId)
        assertEquals(0, c.state.value.chunkIndex)
        engine.done(engine.spoken[0].utteranceId)
        assertEquals(1, c.state.value.chunkIndex)
        assertEquals("Second sentence.", c.state.value.chunkText)

        engine.start(engine.spoken[1].utteranceId)
        engine.done(engine.spoken[1].utteranceId)
        assertEquals(2, c.state.value.chunkIndex)

        engine.start(engine.spoken[2].utteranceId)
        engine.done(engine.spoken[2].utteranceId)
        assertEquals(TtsStatus.IDLE, c.state.value.status)
        assertTrue(c.state.value.completed)
        assertNull(c.state.value.chunkText)
        assertEquals(2, c.state.value.chunkIndex)
    }

    @Test
    fun synchronousReadyEngineStartsImmediately() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        // Default chunk size: the sentence fits in a single utterance.
        val c = TtsController(engine)
        assertTrue(c.speak(null, "One short sentence here."))
        assertEquals(TtsStatus.SPEAKING, c.state.value.status)
        assertEquals(1, engine.spoken.size)
        assertTrue(engine.spoken[0].flush)
    }

    @Test
    fun unavailableLanguageReportsUnavailableWithoutSpeaking() {
        val engine = FakeTtsEngine()
        val c = controller(engine)
        assertTrue(c.speak("T", text))
        engine.ready(false)
        assertEquals(TtsStatus.UNAVAILABLE, c.state.value.status)
        assertEquals(TtsErrorKind.LANGUAGE_UNAVAILABLE, c.state.value.error)
        assertTrue(engine.spoken.isEmpty())
        assertFalse(c.pause())
        assertFalse(c.resume())
    }

    @Test
    fun engineRejectionDuringStartBecomesError() {
        val engine = FakeTtsEngine().apply {
            autoReady = true
            acceptSpeak = false
        }
        val c = controller(engine)
        assertFalse(c.speak("T", text))
        assertEquals(TtsStatus.ERROR, c.state.value.status)
        assertEquals(TtsErrorKind.SYNTHESIS_FAILED, c.state.value.error)
    }

    @Test
    fun blankTextIsInvalidRequestAndDoesNotWakeEngine() {
        val engine = FakeTtsEngine()
        val c = controller(engine)
        assertFalse(c.speak("T", "   \n\t "))
        assertEquals(TtsStatus.ERROR, c.state.value.status)
        assertEquals(TtsErrorKind.INVALID_REQUEST, c.state.value.error)
        assertEquals(0, engine.initializeCalls)
    }

    @Test
    fun pauseStopsEngineAndResumeRequeuesFromRememberedWordOffset() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine)
        assertTrue(c.speak("T", text))
        val first = engine.spoken[0]
        assertEquals("First sentence.", first.text)
        engine.start(first.utteranceId)
        val offset = first.text.indexOf("sentence")
        engine.range(first.utteranceId, offset, offset + 8)

        assertTrue(c.pause())
        assertEquals(TtsStatus.PAUSED, c.state.value.status)
        assertTrue(engine.stopCalls >= 1)
        assertFalse(c.pause())

        engine.spoken.clear()
        assertTrue(c.resume())
        assertEquals(TtsStatus.SPEAKING, c.state.value.status)
        assertEquals(3, engine.spoken.size)
        assertEquals("sentence.", engine.spoken[0].text)
        assertTrue(engine.spoken[0].flush)
        assertEquals("Second sentence.", engine.spoken[1].text)
        assertFalse(engine.spoken[1].flush)
        assertEquals("Third sentence.", engine.spoken[2].text)
        assertFalse(c.resume())
    }

    @Test
    fun resumeSkipsCompletelySpokenTailAndFinishes() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine, maxChars = 16)
        assertTrue(c.speak("T", "First sentence. Second sentence."))
        val first = engine.spoken[0]
        engine.start(first.utteranceId)
        val lastChunkOffset = engine.spoken[1].text.length
        // Simulate a stale range report past the end of the first chunk: clamp and continue.
        engine.range(first.utteranceId, first.text.length, first.text.length)
        assertTrue(c.pause())
        assertTrue(c.resume())
        // Current chunk is entirely consumed, so resuming moves on to the next chunk.
        assertEquals("Second sentence.", engine.spoken.last().text)
        assertEquals(TtsStatus.SPEAKING, c.state.value.status)
        assertEquals(1, c.state.value.chunkIndex)
        assertTrue(lastChunkOffset > 0)
    }

    @Test
    fun stopClearsQueueAndIgnoresStaleCallbacks() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine)
        assertTrue(c.speak("T", text))
        val oldId = engine.spoken[0].utteranceId
        engine.start(oldId)
        assertTrue(c.stop())
        assertEquals(TtsStatus.IDLE, c.state.value.status)
        assertNull(c.state.value.title)
        assertFalse(c.state.value.completed)

        engine.done(oldId)
        engine.start(oldId)
        engine.range(oldId, 1, 2)
        assertEquals(TtsStatus.IDLE, c.state.value.status)
        assertEquals(0, c.state.value.chunkCount)

        // Stopping an idle controller reports that nothing was active.
        assertFalse(c.stop())
    }

    @Test
    fun staleSessionCallbacksFromPreviousSpeakAreIgnored() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine)
        assertTrue(c.speak("First", text))
        val oldIds = engine.spoken.map { it.utteranceId }
        engine.spoken.clear()

        assertTrue(c.speak("Second", text))
        val newIds = engine.spoken.map { it.utteranceId }
        assertTrue(oldIds.intersect(newIds.toSet()).isEmpty())
        engine.start(newIds[0])

        // Old session's completion and errors must not touch the new session.
        engine.done(oldIds.last())
        engine.error(oldIds[0], -3)
        assertEquals(TtsStatus.SPEAKING, c.state.value.status)
        assertEquals("Second", c.state.value.title)
        assertEquals(0, c.state.value.chunkIndex)
    }

    @Test
    fun errorsMapPlatformCodesAndClearPlaybackState() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine)
        assertTrue(c.speak("T", text))
        val id = engine.spoken[0].utteranceId
        engine.error(id, -5)
        assertEquals(TtsStatus.ERROR, c.state.value.status)
        assertEquals(TtsErrorKind.NETWORK_REQUIRED, c.state.value.error)
        assertEquals(-5, c.state.value.errorCode)
        assertNull(c.state.value.chunkText)
        assertFalse(c.state.value.isActive)

        // Engine-level error reported without an utterance id (init failure).
        val engine2 = FakeTtsEngine()
        val c2 = controller(engine2)
        assertTrue(c2.speak("T", text))
        engine2.error(null, -2)
        assertEquals(TtsStatus.ERROR, c2.state.value.status)
        assertEquals(TtsErrorKind.ENGINE_UNAVAILABLE, c2.state.value.error)

        // Unrecognised utterance ids are ignored, not treated as the current session.
        val engine3 = FakeTtsEngine().apply { autoReady = true }
        val c3 = controller(engine3)
        assertTrue(c3.speak("T", text))
        engine3.error("bogus-id", -3)
        assertEquals(TtsStatus.SPEAKING, c3.state.value.status)
    }

    @Test
    fun rateIsClampedPersistedAndForwarded() {
        val engine = FakeTtsEngine()
        val c = controller(engine)
        assertEquals(2.0f, c.setRate(9.0f))
        assertEquals(2.0f, c.state.value.rate)
        assertEquals(2.0f, engine.speechRateCalls.last())
        assertEquals(1.0f, c.setRate(Float.NaN))
        assertEquals(0.5f, c.setRate(0.01f))
        assertEquals(TtsSpeechRate.MIN, engine.speechRateCalls.last())

        assertTrue(c.speak("T", text))
        assertEquals(0.5f, engine.speechRateCalls.last())
    }

    @Test
    fun releaseStopsEngineIsIdempotentAndRejectsFurtherWork() {
        val engine = FakeTtsEngine().apply { autoReady = true }
        val c = controller(engine)
        // The controller attaches its listener on construction.
        val listenerBefore = engine.listener
        assertNotNull(listenerBefore)
        assertTrue(c.speak("T", text))
        val id = engine.spoken[0].utteranceId

        c.release()
        assertTrue(c.isReleased)
        assertEquals(1, engine.shutdownCalls)
        assertNull(engine.listener)
        assertEquals(TtsStatus.IDLE, c.state.value.status)

        c.release()
        assertEquals(1, engine.shutdownCalls)
        assertFalse(c.speak("T", text))
        assertFalse(c.stop())
        assertFalse(c.pause())

        // Listener is detached, so callbacks cannot mutate state after release.
        listenerBefore!!.onUtteranceStarted(id)
        listenerBefore.onUtteranceDone(id)
        assertEquals(TtsStatus.IDLE, c.state.value.status)
        assertFalse(c.state.value.completed)
    }

    @Test
    fun localeFallbackOrderIsRequestedThenDefaultThenInstalled() {
        val requested = Locale.forLanguageTag("fr-CA")
        val default = Locale.US
        val installed = listOf(Locale.US, Locale.GERMANY, Locale.FRANCE)
        assertEquals(
            listOf(requested, default, Locale.GERMANY, Locale.FRANCE),
            TtsLocaleFallback.candidates(requested, default, installed),
        )
        assertEquals(listOf(default, Locale.GERMANY), TtsLocaleFallback.candidates(null, default, listOf(Locale.US, Locale.GERMANY)))
        assertEquals(emptyList<Locale>(), TtsLocaleFallback.candidates(null, null, emptyList()))
    }

    @Test
    fun errorKindsHaveStableIdsAndMappings() {
        assertEquals(TtsErrorKind.ENGINE_UNAVAILABLE, TtsErrorKind.fromPlatformCode(-1))
        assertEquals(TtsErrorKind.ENGINE_UNAVAILABLE, TtsErrorKind.fromPlatformCode(-2))
        assertEquals(TtsErrorKind.SYNTHESIS_FAILED, TtsErrorKind.fromPlatformCode(-3))
        assertEquals(TtsErrorKind.SYNTHESIS_FAILED, TtsErrorKind.fromPlatformCode(-4))
        assertEquals(TtsErrorKind.NETWORK_REQUIRED, TtsErrorKind.fromPlatformCode(-5))
        assertEquals(TtsErrorKind.NETWORK_REQUIRED, TtsErrorKind.fromPlatformCode(-6))
        assertEquals(TtsErrorKind.INVALID_REQUEST, TtsErrorKind.fromPlatformCode(-7))
        assertEquals(TtsErrorKind.LANGUAGE_UNAVAILABLE, TtsErrorKind.fromPlatformCode(-8))
        assertEquals(TtsErrorKind.UNKNOWN, TtsErrorKind.fromPlatformCode(12345))
        assertEquals(TtsErrorKind.entries.size, TtsErrorKind.entries.map { it.id }.toSet().size)
    }
}
