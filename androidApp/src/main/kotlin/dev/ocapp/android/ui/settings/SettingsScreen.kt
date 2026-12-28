package dev.ocapp.android.ui.settings

import dev.ocapp.android.ui.theme.Field
import dev.ocapp.android.ui.theme.AccentButton
import dev.ocapp.android.ui.theme.ChoiceChip
import dev.ocapp.android.ui.theme.Hairline
import dev.ocapp.android.ui.theme.IconTile
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Panel
import dev.ocapp.android.ui.theme.Paper
import androidx.compose.foundation.layout.statusBarsPadding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.ocapp.android.AppContainer
import dev.ocapp.android.data.SecureStore
import dev.ocapp.android.data.Settings
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, back: () -> Unit, openMemory: (String) -> Unit = {}, openChat: (String) -> Unit = {}) {
    val settings by container.settings.state.collectAsState()
    val hasGoKey by container.hasGoKey.collectAsState()
    val scope = rememberCoroutineScope()

    var hasSearchKey by remember(settings.searchProvider) {
        mutableStateOf(container.secure.get(SecureStore.searchKey(settings.searchProvider)) != null)
    }
    var meters by remember { mutableStateOf<List<PlanMeter>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    suspend fun refreshUsage() {
        val llm = container.llm() ?: return
        status = null
        runCatching { llm.usage() }
            .onSuccess { meters = parseMeters(it) }
            .onFailure { status = "Couldn't reach OpenCode Go: ${it.message?.take(200)}" }
    }
    LaunchedEffect(hasGoKey) {
        if (!hasGoKey) return@LaunchedEffect
        // /v1/usage only returns the three limit percentages; keep them fresh while Settings is open.
        while (true) {
            refreshUsage()
            kotlinx.coroutines.delay(60_000)
        }
    }

    Paper(textured = false) {
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = {
        Column(Modifier.fillMaxWidth().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.AutoMirrored.Filled.ArrowBack, "Back", back, size = 44.dp)
                Text("Settings", style = MaterialTheme.typography.titleMedium, color = Oc.colors.muted, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()),
        ) {
            // Page heading, then ruled sections down the page.
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 20.dp)) {
                Text("Settings", style = MaterialTheme.typography.displaySmall, color = Oc.colors.ink)
                MonoLabel("Account, keys, models and the phone", color = Oc.colors.faint, modifier = Modifier.padding(top = 6.dp))
            }
            SettingsCard { AccountSection(container.sync) }
            // Both keys in one place.
            SettingsCard {
                dev.ocapp.android.ui.theme.SectionTitle("OpenCode Go")
                Text(
                    if (hasGoKey) "Key saved (encrypted on this device)." else "No key yet. Paste your OpenCode Go API key.",
                    style = MaterialTheme.typography.bodySmall,
                )
                KeyField(
                    saved = hasGoKey, label = "API key",
                    onSave = { key -> container.setGoKey(key); scope.launch { refreshUsage() } },
                    onRemove = { container.setGoKey(null); meters = null },
                )
                status?.let { Text(it, color = Oc.colors.danger, style = MaterialTheme.typography.bodySmall) }

                Hairline(Modifier.padding(vertical = 4.dp))

                dev.ocapp.android.ui.theme.SectionTitle("Web search")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Settings.SEARCH_PROVIDERS.forEach { (id, label) ->
                        ChoiceChip(label, selected = settings.searchProvider == id, onClick = { container.settings.update { it.copy(searchProvider = id) } })
                    }
                }
                Text(
                    if (hasSearchKey) "Key saved. Search is on." else "No key: the assistant can still read pages you link, but can't search.",
                    style = MaterialTheme.typography.bodySmall,
                )
                KeyField(
                    saved = hasSearchKey,
                    label = "${Settings.SEARCH_PROVIDERS.toMap()[settings.searchProvider] ?: settings.searchProvider} API key",
                    onSave = { key -> container.setSearchKey(settings.searchProvider, key); hasSearchKey = true },
                    onRemove = { container.setSearchKey(settings.searchProvider, null); hasSearchKey = false },
                    resetKey = settings.searchProvider,
                )
            }

            if (hasGoKey) SettingsCard { UsageSection(meters) }
            if (hasGoKey) SettingsCard { ModelsSection(container) }
            if (hasGoKey) SettingsCard { SubAgentsSection(container) }

            SettingsCard { BridgeSection(container) }

            SettingsCard {
                dev.ocapp.android.ui.theme.SectionTitle("Appearance")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Settings.THEMES.forEach { (id, label) ->
                        ChoiceChip(label, selected = settings.theme == id, onClick = { container.settings.update { it.copy(theme = id) } })
                    }
                }
            }

            SettingsCard { InstructionsSection(container) }

            SettingsCard {
                val memories by container.repo.observeMemories().collectAsState(initial = emptyList())
                val build by container.memory.build.collectAsState()
                val memoryError by container.memory.error.collectAsState()
                val syncState = container.sync?.state?.collectAsState()
                dev.ocapp.android.ui.memory.MemorySection(
                    enabled = settings.memory, memories = memories, build = build,
                    error = memoryError ?: syncState?.value?.lastReport?.memoryError?.let { "Memory isn't syncing: $it" },
                    curated = true,
                    onToggle = { on -> container.settings.update { it.copy(memory = on) } },
                    onOpen = openMemory, onNew = { openMemory("new") },
                )
            }

            Text(
                "ocapp ${dev.ocapp.android.BuildConfig.VERSION_NAME} · keys are stored encrypted on this phone\n" +
                    "Artwork: ${dev.ocapp.android.ui.theme.Art.CREDIT} (public domain)",
                style = OcType.labelSmall, color = Oc.colors.faint,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
    }
    }
}

/**
 * A secret key: with none saved, a field and Save. Once saved, the field hides behind Replace
 * (which shows it again, Save greyed until something is typed) and Remove.
 */
@Composable
private fun KeyField(saved: Boolean, label: String, onSave: (String) -> Unit, onRemove: () -> Unit, resetKey: Any? = null) {
    var text by remember(resetKey) { mutableStateOf("") }
    var replacing by remember(resetKey, saved) { mutableStateOf(false) }
    val editing = !saved || replacing
    if (editing) Field(
        text, { text = it }, label = { Text(if (saved) "New $label" else label) },
        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (editing) AccentButton(text = "Save", enabled = text.isNotBlank(), onClick = {
            onSave(text.trim()); text = ""; replacing = false
        })
        else OutlineButton(text = "Replace", onClick = { replacing = true })
        if (saved) OutlineButton(text = "Remove", onClick = { onRemove(); text = ""; replacing = false })
    }
}

/**
 * The Termux bridge: how to install and start it, the pairing token, and the connection. While a
 * token is saved the assistant can run commands and work with files on this phone.
 */
@Composable
private fun BridgeSection(container: AppContainer) {
    val paired by container.bridgePaired.collectAsState()
    val state by container.bridge.state.collectAsState()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    dev.ocapp.android.ui.theme.SectionTitle("Termux bridge")
    Text(
        "Lets the assistant run commands and work with files on this phone, in Termux. It acts without asking, except for a short list of blocked commands (root, wiping folders, keys).",
        style = MaterialTheme.typography.bodySmall,
    )
    val (label, color) = when (state) {
        dev.ocapp.core.tools.actions.BridgeState.Connected -> "Connected" to Oc.colors.accentInk
        dev.ocapp.core.tools.actions.BridgeState.Connecting -> "Connecting…" to Oc.colors.muted
        dev.ocapp.core.tools.actions.BridgeState.BadToken -> "Wrong token: paste the one the bridge printed" to Oc.colors.danger
        dev.ocapp.core.tools.actions.BridgeState.Refused, dev.ocapp.core.tools.actions.BridgeState.Lost ->
            "Not running" to Oc.colors.danger
        dev.ocapp.core.tools.actions.BridgeState.Off -> (if (paired) "Disconnected" else "Not paired") to Oc.colors.muted
    }
    Text(label, style = OcType.mono, color = color)
    if (!paired) {
        Text(
            "1. Install Termux from F-Droid or GitHub (not the Play Store).\n2. In Termux, run the line below. It installs Python and the bridge, then starts it and prints a token.\n3. Paste the token here.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(BRIDGE_INSTALL, style = OcType.monoSmall, color = Oc.colors.ink,
            modifier = Modifier.fillMaxWidth().background(Oc.colors.sunken).padding(10.dp))
        OutlineButton(text = "Copy install line", onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(BRIDGE_INSTALL)) })
    } else if (state != dev.ocapp.core.tools.actions.BridgeState.Connected) {
        Text("It starts when the assistant needs it (or run ocapp-bridge in Termux).", style = MaterialTheme.typography.bodySmall)
    }
    if (paired) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var permitted by remember { mutableStateOf(dev.ocapp.android.bridge.TermuxLauncher.permitted(ctx)) }
        androidx.compose.runtime.LaunchedEffect(state) { permitted = dev.ocapp.android.bridge.TermuxLauncher.permitted(ctx) }
        Text(
            if (permitted) "ocapp starts the bridge in Termux by itself when the assistant needs it."
            else "Allow ocapp to start the bridge itself, so you never have to open Termux.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (!permitted) OutlineButton(text = "Allow starting it", onClick = {
            (ctx as? dev.ocapp.android.MainActivity)?.askTermuxPermission()
        })
    }
    if (paired && dev.ocapp.android.RELAY_BASE.isNotEmpty()) {
        val web by container.webAccess.collectAsState()
        val relay by container.relayStatus.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Website can use this phone", style = MaterialTheme.typography.bodyMedium, color = Oc.colors.ink)
                Text(
                    when {
                        !web -> "Off: only this app can run commands here."
                        relay == "on" -> "On: chats on the website can run commands here while the bridge is running."
                        relay != null -> relay!!
                        else -> "Turns on the next time the bridge connects."
                    },
                    style = MaterialTheme.typography.bodySmall, color = Oc.colors.muted,
                )
            }
            androidx.compose.material3.Switch(checked = web, onCheckedChange = { container.setWebAccess(it) })
        }
    }
    KeyField(saved = paired, label = "Pairing token", onSave = { container.setBridgeToken(it) }, onRemove = { container.setBridgeToken(null) })
    if (paired) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state == dev.ocapp.core.tools.actions.BridgeState.Connected) OutlineButton(text = "Disconnect", onClick = { container.bridge.stop() })
        else OutlineButton(text = "Connect", onClick = { container.bridge.connectOrLaunch() })
        val ctx = androidx.compose.ui.platform.LocalContext.current
        if (dev.ocapp.android.bridge.TermuxLauncher.permitted(ctx))
            OutlineButton(text = "Watch in Termux", onClick = { dev.ocapp.android.bridge.TermuxLauncher.watch(ctx) })
    }
}

private const val BRIDGE_INSTALL = "curl -fsSL https://raw.githubusercontent.com/Thebored1/ocapp-android/main/scripts/termux/install.sh | bash"

/** Your own instructions, added last to the system prompt of every chat. */
@Composable
private fun InstructionsSection(container: AppContainer) {
    val saved by container.instructions.collectAsState()
    var text by remember(saved) { mutableStateOf(saved) }
    dev.ocapp.android.ui.theme.SectionTitle("Instructions")
    Text(
        "Used in every chat, old and new, from your next message: how to answer, units, where you are, and what memory should or should never keep. They win over memory and the built-in style.",
        style = MaterialTheme.typography.bodySmall,
    )
    Field(
        text, { text = it }, label = { Text("Your instructions") },
        minLines = 3, maxLines = 10, modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AccentButton(text = "Save", enabled = text.trim() != saved, onClick = { container.setInstructions(text) })
        if (saved.isNotEmpty()) OutlineButton(text = "Clear", onClick = { container.setInstructions(""); text = "" })
    }
}

/** One group of settings: a ruled section of the page (no card). */
@Composable
private fun SettingsCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    dev.ocapp.android.ui.theme.RuledSection(content = content)

/** `/v1/usage` → meters (shape confirmed by the probe: usage.{rolling,weekly,monthly}). */
private fun parseMeters(json: kotlinx.serialization.json.JsonElement): List<PlanMeter> {
    val usage = (json as? JsonObject)?.get("usage") as? JsonObject ?: return emptyList()
    val names = mapOf("rolling" to "5-hour", "weekly" to "Weekly", "monthly" to "Monthly")
    return names.mapNotNull { (key, label) ->
        val o = usage[key] as? JsonObject ?: return@mapNotNull null
        PlanMeter(
            label,
            (o["percent"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            (o["status"] as? JsonPrimitive)?.contentOrNull ?: "",
            (o["resetsAt"] as? JsonPrimitive)?.contentOrNull ?: "",
        )
    }
}
