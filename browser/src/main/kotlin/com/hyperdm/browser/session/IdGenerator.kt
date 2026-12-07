package com.hyperdm.browser.session

import java.util.UUID

/**
 * Produces opaque, collision-free ids for tabs and documents.
 *
 * The registry uses [random] by default; tests inject deterministic generators via
 * [sequential] so identities can be asserted exactly.
 */
fun interface IdGenerator {

    fun next(): String

    companion object {

        /** Random UUID ids, suitable for production tab and document identity. */
        fun random(): IdGenerator = IdGenerator { UUID.randomUUID().toString() }

        /**
         * Deterministic increasing ids like `tab-1`, `tab-2`. Useful for tests and
         * diagnostics; never used for durable identity decisions.
         */
        fun sequential(prefix: String): IdGenerator {
            var counter = 0L
            return IdGenerator { "$prefix-${++counter}" }
        }
    }
}
