package com.hyperdm.storage.media

import java.io.InputStream
import java.io.OutputStream

/**
 * Stream copy with a checkpoint hook.
 *
 * The hook is invoked between chunks so callers can observe cancellation without this
 * utility depending on any coroutine library, keeping it JVM-testable. Callers on device
 * pass `{ currentCoroutineContext().ensureActive() }`.
 */
object ByteStreamCopy {

    fun copy(
        input: InputStream,
        output: OutputStream,
        onCheckpoint: () -> Unit = {},
        bufferSize: Int = 64 * 1024,
    ): Long {
        require(bufferSize > 0) { "bufferSize must be positive" }
        val buffer = ByteArray(bufferSize)
        var total = 0L
        while (true) {
            onCheckpoint()
            val read = input.read(buffer)
            if (read == -1) return total
            output.write(buffer, 0, read)
            total += read
        }
    }
}
