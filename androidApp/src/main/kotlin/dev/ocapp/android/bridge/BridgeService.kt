package dev.ocapp.android.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.ocapp.android.MainActivity
import dev.ocapp.android.OcappApp
import dev.ocapp.android.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the Termux bridge up while the app is in the background. Without it the phone freezes
 * ocapp's process (Motorola's freezer, Doze), so nothing restarts the bridge when Termux is killed
 * and the website loses the phone. Runs while a bridge is paired; started at boot and when the app
 * opens; restarted by the system if killed. A quiet ongoing notification is the price.
 */
class BridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Phone bridge", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps the Termux bridge running so ocapp and the website can use this phone"
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 7, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Phone bridge on")
            .setContentText("ocapp and the website can use this phone")
            .setOngoing(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching { ServiceCompat.startForeground(this, ID, n, type) }.onFailure {
            android.util.Log.w("ocapp", "Bridge service couldn't go foreground", it); stopSelf(); return
        }
        val c = (application as OcappApp).container
        // Watchdog: a dead or never-started connection loop is restarted; the loop itself relaunches Termux.
        scope.launch {
            while (isActive) {
                if (!c.bridgePaired.value) { stopSelf(); break }
                c.bridge.ensureRunning()
                delay(30_000)
            }
        }
        // Back online (Wi-Fi ↔ mobile, airplane mode off): reconnect now instead of after the backoff.
        netCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { c.bridge.ensureRunning(fresh = true); c.refreshRelay() }
        }.also { cb -> runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "bridge"
        private const val ID = 47
        fun start(ctx: Context) = runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, BridgeService::class.java)) }
            .onFailure { android.util.Log.w("ocapp", "Couldn't start the bridge service", it) }
        fun stop(ctx: Context) = runCatching { ctx.stopService(Intent(ctx, BridgeService::class.java)) }
    }
}

/** After a reboot or an app update: bring the bridge back without opening the app. */
class BridgeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as OcappApp).container
        if (c.bridgePaired.value) { BridgeService.start(context); c.bridge.ensureRunning(fresh = true) }
    }
}
