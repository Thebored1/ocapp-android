package dev.ocapp.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dev.ocapp.core.agent.NetworkGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Tracks whether the phone has a working internet connection. */
class NetworkMonitor(context: Context) : NetworkGate {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(check())
    val online: StateFlow<Boolean> = _online.asStateFlow()

    override val isOnline: Boolean get() = _online.value
    override suspend fun awaitOnline() { online.first { it } }

    init {
        // If we can't watch the network for some reason, assume online and rely on retries.
        runCatching { cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { _online.value = usable(caps) }
            // The default network is gone. (Asking for the active network here can still return the
            // old one for a moment, which is why the first airplane-mode test kept retrying.)
            // A replacement network arrives via onCapabilitiesChanged.
            override fun onLost(network: Network) { _online.value = false }
            override fun onUnavailable() { _online.value = false }
        }) }.onFailure { _online.value = true }
    }

    private fun check(): Boolean = runCatching { cm.getNetworkCapabilities(cm.activeNetwork)?.let(::usable) ?: false }.getOrDefault(true)

    private fun usable(c: NetworkCapabilities) =
        c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
