package com.ns125la.carwith.service

/**
 * Decides when an in-progress cast should be rebuilt after the dashboard link dies
 * (phone call tearing down Wi-Fi Direct, interface disappearing, control sockets aborting).
 */
internal object CastLinkRecovery {
    const val WATCH_INTERVAL_MS = 2_000L
    const val LOST_POLLS_BEFORE_RECONNECT = 2
    const val CONTROL_LOST_GRACE_MS = 5_000L
    const val MAX_WINDOW_MS = 10L * 60L * 1000L
    const val PEER_WAIT_MS = 12_000L
    const val P2P_ATTEMPT_TIMEOUT_MS = 8_000L

    fun isBindAddressWatchable(host: String?): Boolean {
        val value = host?.trim().orEmpty()
        if (value.isEmpty()) return false
        return value != "0.0.0.0" && value != "::" && value != "127.0.0.1"
    }

    fun nextMissStreak(previous: Int, addressUp: Boolean): Int {
        return if (addressUp) 0 else previous + 1
    }

    fun shouldReconnect(missStreak: Int): Boolean = missStreak >= LOST_POLLS_BEFORE_RECONNECT

    fun retryDelayMs(failedAttempt: Int): Long {
        return if (failedAttempt <= 2) 3_000L else 8_000L
    }
}
