package dev.ocapp.android.ui.settings

import dev.ocapp.android.ui.theme.Field
import dev.ocapp.android.ui.theme.AccentButton
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OutlineButton

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import dev.ocapp.android.SyncManager
import kotlinx.coroutines.launch

/** Supabase account, sync status and the passphrase-encrypted key backup. */
@Composable
fun AccountSection(sync: SyncManager?) {
    dev.ocapp.android.ui.theme.SectionTitle("Account & sync")
    if (sync == null) {
        Text("Sync isn't configured in this build (SUPABASE_URL / SUPABASE_ANON_KEY). Chats stay on this phone.",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val email by sync.account.email.collectAsState(initial = null)
    val state by sync.state.collectAsState()
    val keys by sync.keys.collectAsState()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun act(block: suspend () -> Unit) = scope.launch {
        busy = true; message = null
        runCatching { block() }.onFailure { message = friendly(it) }
        busy = false
    }

    if (email == null) {
        var mail by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        Text("Sign in to back up chats and sync them across your devices.", style = MaterialTheme.typography.bodySmall)
        Field(mail, { mail = it }, label = { Text("Email") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
        Field(pass, { pass = it }, label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val ok = mail.contains('@') && pass.length >= 6 && !busy
            AccentButton(text = "Sign in", enabled = ok, onClick = { act { sync.signIn(mail, pass); pass = "" } })
            OutlineButton(text = "Create account", enabled = ok, onClick = {
                act {
                    val ready = sync.signUp(mail, pass)
                    message = if (ready) null else "Account created. Confirm it from the email Supabase sent, then sign in here."
                }
            })
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    } else {
        Text("Signed in as $email", style = MaterialTheme.typography.bodyMedium)
        Text(
            when {
                state.running -> "Syncing…"
                state.error != null -> "Last sync failed: ${state.error}"
                state.lastSyncAt != null -> "Synced ${DateUtils.getRelativeTimeSpanString(state.lastSyncAt!!)}" +
                    (state.lastReport?.let { r -> " · sent ${r.pushedChats + r.pushedMessages}, received ${r.pulledChats + r.pulledMessages}" } ?: "")
                else -> "Not synced yet"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(text = "Sync now", enabled = !state.running, onClick = { sync.request(0) })
            OutlineButton(text = "Sign out", onClick = { act { sync.signOut() } })
        }
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        OutlineButton(text = "Link desktop", onClick = { activity?.let { dev.ocapp.android.DesktopLink.scan(it, sync) } })
        Text("Scan the QR code in the ocapp desktop app (Settings → Account) to sign it in to this account.",
            style = MaterialTheme.typography.bodySmall, color = Oc.colors.muted)

        MonoLabel("API keys", color = Oc.colors.muted, modifier = Modifier.padding(top = 4.dp))
        Text(
            "Saved to your account, so any device you sign in on gets them. Only your account can read them.",
            style = MaterialTheme.typography.bodySmall,
        )
        keys.error?.let { Text("Couldn't sync keys: $it", style = MaterialTheme.typography.bodySmall, color = Oc.colors.danger) }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}

private fun friendly(e: Throwable): String = when {
    e.message?.contains("Invalid login credentials", true) == true -> "Wrong email or password."
    e.message?.contains("Email not confirmed", true) == true -> "Confirm your email first (check your inbox), then sign in."
    e.message?.contains("already registered", true) == true -> "That email already has an account. Sign in instead."
    else -> e.message?.lineSequence()?.firstOrNull()?.take(200) ?: "Something went wrong."
}
