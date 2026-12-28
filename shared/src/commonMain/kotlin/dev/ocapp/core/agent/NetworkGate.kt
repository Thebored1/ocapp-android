package dev.ocapp.core.agent

/**
 * Lets the agent wait out connection loss instead of failing. Android implements it with
 * ConnectivityManager; without one, the agent just retries with backoff.
 */
interface NetworkGate {
    val isOnline: Boolean
    /** Suspends until the device has a working connection again. */
    suspend fun awaitOnline()
}
