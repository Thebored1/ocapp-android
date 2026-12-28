package dev.ocapp.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.ocapp.android.ui.OcappNav
import dev.ocapp.android.ui.theme.OcappTheme

class MainActivity : ComponentActivity() {
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The newer Compose text menu doesn't close when you tap outside it (only its own items do).
        // Use the app's own selection bar instead, which dismisses on an outside tap or Back.
        androidx.compose.foundation.ComposeFoundationFlags.isNewContextMenuEnabled = false
        enableEdgeToEdge()
        preferFastestRefreshRate()
        val container = (application as OcappApp).container
        // Keeps the bridge up in the background (the app is visible now, so it may start).
        if (container.bridgePaired.value) dev.ocapp.android.bridge.BridgeService.start(this)
        container.sync?.handleAuthLink(intent, ::toast)
        openChatFrom(intent)
        pairFrom(intent)
        linkDesktopFrom(intent)
        askForNotifications()
        setContent {
            val settings by container.settings.state.collectAsState()
            val dark = when (settings.theme) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }
            // Status/navigation bar icons follow the app's theme, not just the system's.
            DisposableEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            OcappTheme(dark = dark) {
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.ocapp.android.ui.chat.LocalMathRenderer provides AndroidMath,
                    dev.ocapp.android.ui.chat.LocalFileHandler provides container.fileHandler,
                ) {
                    OcappNav(container)
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (application as OcappApp).container.sync?.handleAuthLink(intent, ::toast)
        openChatFrom(intent)
        pairFrom(intent)
        linkDesktopFrom(intent)
    }

    /** dev.ocapp://bridge?token=… from the Termux bridge: confirm, then save the token and connect. */
    private fun pairFrom(intent: android.content.Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "dev.ocapp" || uri.host != "bridge") return
        val token = uri.getQueryParameter("token")?.takeIf { it.length in 20..200 } ?: return
        setIntent(android.content.Intent(intent).setData(null))
        android.app.AlertDialog.Builder(this)
            .setTitle("Pair with the Termux bridge?")
            .setMessage("The assistant will be able to run commands and work with files in Termux on this phone. Only pair if you just started ocapp-bridge yourself.")
            .setPositiveButton("Pair") { _, _ ->
                (application as OcappApp).container.setBridgeToken(token)
                toast("Paired with the Termux bridge")
                askTermuxPermission()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** ocapp://desktop-link?… scanned with the phone's camera app: confirm, then sign the desktop in. */
    private fun linkDesktopFrom(intent: android.content.Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "ocapp" || uri.host != "desktop-link") return
        setIntent(android.content.Intent(intent).setData(null))
        val req = DesktopLink.parse(uri.toString())
            ?: return toast("That desktop code isn't valid. Press \"New code\" on the desktop and scan again.")
        DesktopLink.confirm(this, (application as OcappApp).container.sync, req)
    }

    /** Lets ocapp start the bridge in Termux by itself when a phone tool needs it. */
    fun askTermuxPermission() {
        if (dev.ocapp.android.bridge.TermuxLauncher.installed(this) && !dev.ocapp.android.bridge.TermuxLauncher.permitted(this))
            requestPermissions(arrayOf(dev.ocapp.android.bridge.TermuxLauncher.PERMISSION), 41)
    }

    private fun openChatFrom(intent: android.content.Intent?) {
        intent?.getStringExtra(Notifications.EXTRA_CHAT)?.let { (application as OcappApp).container.openChatRequest.value = it }
    }

    /** Android 13+: ask once, so background answers can show "Researching…" and "Answer ready". */
    private val notificationPermission =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}

    private fun askForNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * Ask for the panel's fastest mode (144 Hz on the Edge 50 Fusion). Without this the system
     * keeps the app at its default (60/90 Hz). It can still drop the rate when nothing moves.
     */
    private fun preferFastestRefreshRate() {
        val display = (if (android.os.Build.VERSION.SDK_INT >= 30) display else null)
            ?: @Suppress("DEPRECATION") windowManager.defaultDisplay
        val current = display.mode
        val fastest = display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = fastest.modeId
            preferredRefreshRate = fastest.refreshRate
        }
    }

    private fun toast(message: String) = runOnUiThread {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        val c = (application as OcappApp).container
        c.sync?.foreground = true
        c.foreground = true
        c.sync?.request(0)
        c.models.refresh()
    }

    override fun onPause() {
        super.onPause()
        (application as OcappApp).container.sync?.foreground = false
        (application as OcappApp).container.foreground = false
    }
}
