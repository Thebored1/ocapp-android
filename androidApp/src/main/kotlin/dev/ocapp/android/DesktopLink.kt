package dev.ocapp.android

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Signs the ocapp desktop app in from its QR code:
 * `ocapp://desktop-link?v=1&id=<uuid>&secret=<base64url>&exp=<unix seconds>`.
 *
 * The code comes from the in-app scanner (Settings → Link desktop) or from the phone's camera
 * app opening the link. After the user confirms, the Supabase function "link-desktop" gives the
 * desktop a session of its own for this account (the phone's session is never handed over).
 */
object DesktopLink {
    data class Request(val id: String, val secret: String, val expiresAt: Long)

    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val SECRET = Regex("^[A-Za-z0-9_-]{32,128}$")

    fun parse(text: String?): Request? {
        val uri = runCatching { Uri.parse(text?.trim() ?: return null) }.getOrNull() ?: return null
        if (uri.scheme != "ocapp" || uri.host != "desktop-link") return null
        if (uri.getQueryParameter("v") != "1") return null
        val id = uri.getQueryParameter("id")?.takeIf { UUID.matches(it) } ?: return null
        val secret = uri.getQueryParameter("secret")?.takeIf { SECRET.matches(it) } ?: return null
        val exp = uri.getQueryParameter("exp")?.toLongOrNull() ?: return null
        return Request(id, secret, exp)
    }

    /** Opens Google's QR scanner (no camera permission needed), then [confirm]s the code. */
    fun scan(activity: Activity, sync: SyncManager?) {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
            .build()
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(activity, options).startScan()
            .addOnSuccessListener { code ->
                val req = parse(code.rawValue)
                if (req == null) toast(activity, "That isn't an ocapp desktop code. On the desktop: Settings → Account.")
                else confirm(activity, sync, req)
            }
            .addOnFailureListener { toast(activity, "Couldn't open the scanner: ${it.message ?: it::class.simpleName}") }
    }

    /** Asks before signing the desktop in: anyone who gets this approved can read this account. */
    fun confirm(activity: Activity, sync: SyncManager?, req: Request) {
        if (sync == null) return toast(activity, "Sync isn't set up in this build.")
        val email = sync.signedInEmail() ?: return toast(activity, "Sign in on the phone first (Settings → Account & sync).")
        if (req.expiresAt * 1000 < System.currentTimeMillis()) return toast(activity, "That code expired. Press \"New code\" on the desktop and scan again.")
        android.app.AlertDialog.Builder(activity)
            .setTitle("Sign in on the desktop?")
            .setMessage("The ocapp desktop app will be signed in as $email and can read and change your chats, memory and API keys. Only approve a code shown on your own computer just now.")
            .setPositiveButton("Sign in") { _, _ ->
                MainScope().launch {
                    val result = withContext(Dispatchers.IO) { runCatching { sync.linkDesktop(req.id, req.secret) } }
                    toast(activity, result.fold(
                        onSuccess = { reason ->
                            when (reason) {
                                null -> "Desktop signed in as $email"
                                "expired" -> "That code expired or was already used. Press \"New code\" on the desktop."
                                "signed_out" -> "The phone's sign-in has expired. Sign in again, then scan."
                                else -> "Couldn't sign the desktop in ($reason)."
                            }
                        },
                        onFailure = { "Couldn't reach Supabase: ${it.message ?: it::class.simpleName}" },
                    ))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(activity: Activity, message: String) =
        activity.runOnUiThread { Toast.makeText(activity, message, Toast.LENGTH_LONG).show() }
}
