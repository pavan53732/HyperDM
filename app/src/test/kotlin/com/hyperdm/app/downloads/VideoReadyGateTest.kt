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
}
