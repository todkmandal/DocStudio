package com.docstudio.core.common.format

/**
 * Formats a countdown for the 24 hour auto-delete badge.
 *
 * Examples: `0m`, `<1m`, `42m`, `1h 0m`, `23h 59m`.
 */
fun formatRemainingTime(remainingMillis: Long): String {
    if (remainingMillis <= 0L) return "0m"
    if (remainingMillis < 60_000L) return "<1m"
    val totalMinutes = remainingMillis / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) "${hours}h ${minutes}m" else "${minutes}m"
}
