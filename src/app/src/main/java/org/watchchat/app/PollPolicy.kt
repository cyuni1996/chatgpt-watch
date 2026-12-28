package org.watchchat.app

/** Delays start after the previous request finishes. */
object PollPolicy {
    fun delayMillis(active: Boolean, panelOpen: Boolean, failures: Int): Long = when {
        failures > 0 -> minOf(30_000L, 2_000L shl minOf(failures - 1, 4))
        active -> 1_200L
        panelOpen -> 10_000L
        else -> 5_000L
    }

    internal fun speechDelayMillis(busy: Boolean, realtime: Boolean, failures: Int): Long = when {
        realtime -> delayMillis(busy, false, failures)
        failures > 0 -> backgroundRetryDelayMillis(failures)
        busy -> 5_000L
        else -> 15_000L
    }

    internal fun taskDelayMillis(hasTurn: Boolean, responsive: Boolean, failures: Int): Long = when {
        failures > 0 && responsive -> minOf(30_000L, 2_000L shl minOf(failures, 4))
        failures > 0 -> backgroundRetryDelayMillis(failures)
        responsive -> if (hasTurn) 2_500L else 5_000L
        hasTurn -> 8_000L
        else -> 15_000L
    }

    private fun backgroundRetryDelayMillis(failures: Int): Long =
        minOf(60_000L, 5_000L shl minOf(failures - 1, 4))
}
