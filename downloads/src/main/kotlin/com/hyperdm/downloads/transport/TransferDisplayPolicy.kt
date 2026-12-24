package com.hyperdm.downloads.transport

import java.math.BigDecimal
import java.util.Locale
import kotlin.math.roundToInt

/** Converts ordinary decimal MiB input, rejecting fractional-byte and overflowing limits. */
object DataBudgetInput {
    private val input = Regex("[0-9]+(?:\\.[0-9]{1,6})?")
    private val bytesPerMiB = BigDecimal.valueOf(1_048_576L)

    fun parseMebibytes(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        if (!input.matches(trimmed)) return null
        return try {
            BigDecimal(trimmed).multiply(bytesPerMiB).longValueExact()
        } catch (_: ArithmeticException) {
            null
        }
    }
}

/** Display-only policy. Values are callers' measured app samples, never hardware throughput. */
object TransferDisplayPolicy {
    fun formatBytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 1_024) return "${bytes.coerceAtLeast(0)} B"
        val units = listOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = "B"
        units.forEach { nextUnit ->
            if (value >= 1_024) {
                value /= 1_024
                unit = nextUnit
            }
        }
        return String.format(locale, "%.1f %s", value, unit)
    }

    fun formatSpeed(
        bytesPerSecond: Long,
        unit: SpeedUnit = SpeedUnit.BYTES_PER_SECOND,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (bytesPerSecond < 0) return "—"
        val base = if (unit == SpeedUnit.BITS_PER_SECOND) 1_000.0 else 1_024.0
        val units = if (unit == SpeedUnit.BITS_PER_SECOND) {
            listOf("bit/s", "kbit/s", "Mbit/s", "Gbit/s")
        } else {
            listOf("B/s", "KiB/s", "MiB/s", "GiB/s")
        }
        // Scaling as Double avoids overflowing a Long before converting to a decimal rate.
        var value = if (unit == SpeedUnit.BITS_PER_SECOND) bytesPerSecond.toDouble() * 8.0 else bytesPerSecond.toDouble()
        var index = 0
        while (value >= base && index < units.lastIndex) {
            value /= base
            index++
        }
        return String.format(locale, "%.1f %s", value, units[index])
    }

    /** Compact local percent for an optional text label; a LinearProgressIndicator uses the ratio. */
    fun dailyUsageSummary(usedBytes: Long, limitBytes: Long): String {
        if (limitBytes == 0L) return "unlimited"
        if (limitBytes < 0) return "—"
        val ratio = (usedBytes.coerceAtLeast(0).toDouble() / limitBytes).coerceIn(0.0, 1.0)
        return "${(ratio * 100).roundToInt()}%"
    }
}

enum class SpeedUnit { BYTES_PER_SECOND, BITS_PER_SECOND }
