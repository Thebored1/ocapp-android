package dev.ocapp.android.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Starts the bridge inside Termux through Termux's RUN_COMMAND service, in the background (it runs
 * under Termux's own foreground service). Needs Termux's "Run commands in Termux environment"
 * permission and allow-external-apps=true in ~/.termux/termux.properties (the installer sets it).
 */
object TermuxLauncher {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val PREFIX = "/data/data/com.termux/files/usr"
    private const val HOME = "/data/data/com.termux/files/home"
    private const val LOG = ".ocapp-bridge.log"
    private const val UPDATE_URL = "https://raw.githubusercontent.com/Thebored1/ocapp-android/main/scripts/termux/ocapp-bridge.py"

    fun installed(ctx: Context): Boolean =
        runCatching { ctx.packageManager.getPackageInfo("com.termux", 0); true }.getOrDefault(false)

    fun permitted(ctx: Context): Boolean = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun startBridge(ctx: Context): Boolean {
        if (!installed(ctx) || !permitted(ctx)) return false
        val intent = Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/sh")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c",
                // The wake lock can block in a terminal tab: take it in the background.
                "(command -v termux-wake-lock >/dev/null && termux-wake-lock >/dev/null 2>&1 &); " +
                // Pick up the latest bridge first (kept if offline or the download fails).
                "curl -fsSL --max-time 5 $UPDATE_URL -o $PREFIX/bin/ocapp-bridge.new && $PREFIX/bin/python3 -m py_compile $PREFIX/bin/ocapp-bridge.new " +
                "&& mv $PREFIX/bin/ocapp-bridge.new $PREFIX/bin/ocapp-bridge && chmod 700 $PREFIX/bin/ocapp-bridge; rm -f $PREFIX/bin/ocapp-bridge.new; " +
                // The live feed goes to the log; Watch in Termux shows it in a tab.
                // Restarts itself if it crashes or is killed; stops only when another bridge already holds the port (exit 0).
                "while :; do $PREFIX/bin/python3 -u $PREFIX/bin/ocapp-bridge --feed >> \$HOME/$LOG 2>&1 && break; sleep 3; done"))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
            // In the background: a terminal tab started from outside Termux doesn't always run.
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        if (send(ctx, intent, "start the Termux bridge")) return true
        // Some phones (Motorola) refuse to start a service of an app that isn't running. First wake
        // Termux quietly through its file provider (starts its process, shows nothing) and retry.
        val woke = runCatching {
            ctx.contentResolver.acquireUnstableContentProviderClient("com.termux.files")?.close() != null
        }.getOrDefault(false)
        android.util.Log.i("ocapp", "Termux provider wake: $woke")
        if (woke) {
            Thread.sleep(600)
            if (send(ctx, intent, "start the Termux bridge (after waking Termux)")) return true
        }
        // Last resort: open Termux for a moment, send the request again, then come back.
        return runCatching {
            ctx.startActivity(Intent().setClassName("com.termux", "com.termux.app.TermuxActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            Thread.sleep(900)
            val ok = send(ctx, intent, "start the Termux bridge (after waking Termux)")
            ctx.startActivity(Intent(ctx, dev.ocapp.android.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            ok
        }.getOrDefault(false)
    }

    /** Opens a Termux tab that follows the bridge's live feed (what the assistant runs and reads). */
    fun watch(ctx: Context): Boolean {
        if (!installed(ctx) || !permitted(ctx)) return false
        val intent = Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/sh")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c",
                "printf '\\033[1mocapp: what the assistant runs and reads\\033[0m (Ctrl+C closes this view, the bridge keeps running)\\n\\n'; " +
                    "exec tail -n 150 -F \$HOME/$LOG"))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")   // switch to the new tab and open Termux
        return send(ctx, intent, "open the bridge feed in Termux")
    }

    private fun send(ctx: Context, intent: Intent, what: String): Boolean =
        runCatching { ctx.startForegroundService(intent) != null }
            .onFailure { android.util.Log.w("ocapp", "Couldn't $what", it) }
            .getOrDefault(false)
}
