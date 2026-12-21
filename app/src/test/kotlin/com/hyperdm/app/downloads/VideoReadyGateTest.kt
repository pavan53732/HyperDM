package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VideoReadyGateTest {

    private val gate = VideoReadyGate()

    @Test
    fun `fires once on the first confirmed video in a document`() {
        assertThat(gate.evaluate("d1", 0)).isFalse()
        assertThat(gate.evaluate("d1", 1)).isTrue()
        // Repeated media events do not retrigger.
        assertThat(gate.evaluate("d1", 2)).isFalse()
        assertThat(gate.evaluate("d1", 3)).isFalse()
    }

    @Test
    fun `a new document may show the shortcut again`() {
        gate.evaluate("d1", 1)
        assertThat(gate.evaluate("d2", 1)).isTrue()
        assertThat(gate.evaluate("d2", 1)).isFalse()
    }

    @Test
    fun `document transition resets the once-per-document gate`() {
        gate.evaluate("d1", 1)
        gate.evaluate(null, 0)
        assertThat(gate.evaluate("d1", 1)).isTrue()
    }

    @Test
    fun `inferred possible links never trigger the shortcut`() {
        assertThat(gate.evaluate("d1", 0)).isFalse()
        assertThat(gate.evaluate("d1", 0)).isFalse()
    }

    @Test
    fun `switching A to B and back to A shows the shortcut once per document`() {
        assertThat(gate.evaluate("A", 1)).isTrue()
        assertThat(gate.evaluate("B", 1)).isTrue()
        // Returning to A does not show it again, and repeated media events stay quiet.
        assertThat(gate.evaluate("A", 1)).isFalse()
        assertThat(gate.evaluate("A", 2)).isFalse()
        assertThat(gate.evaluate("B", 3)).isFalse()
    }

    @Test
    fun `the memory is bounded and evicts the least recently seen document`() {
        val max = VideoReadyGate.MAX_REMEMBERED_DOCUMENTS
        repeat(max) { index -> assertThat(gate.evaluate("doc-$index", 1)).isTrue() }
        // Still at the cap: the oldest document is remembered, and reading it makes it recent.
        assertThat(gate.evaluate("doc-0", 1)).isFalse()
        // One more document overflows the bound and evicts doc-1, not doc-0.
        assertThat(gate.evaluate("doc-$max", 1)).isTrue()
        assertThat(gate.evaluate("doc-0", 1)).isFalse()
        assertThat(gate.evaluate("doc-2", 1)).isFalse()
        // The evicted document may show the shortcut once more.
        assertThat(gate.evaluate("doc-1", 1)).isTrue()
    }

    @Test
    fun `reset forgets every remembered document`() {
        assertThat(gate.evaluate("A", 1)).isTrue()
        assertThat(gate.evaluate("B", 1)).isTrue()
        gate.reset()
        assertThat(gate.evaluate("A", 1)).isTrue()
        assertThat(gate.evaluate("B", 1)).isTrue()
    }

    @Test
    fun `a null document id keeps the conservative behavior and forgets remembered documents`() {
        gate.evaluate("A", 1)
        gate.evaluate("B", 1)
        gate.evaluate(null, 0)
        // Same intent as `document transition resets the once-per-document gate`.
        assertThat(gate.evaluate("A", 1)).isTrue()
    }
}
