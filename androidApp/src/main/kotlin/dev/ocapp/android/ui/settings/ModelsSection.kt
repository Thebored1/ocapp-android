package dev.ocapp.android.ui.settings

import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.core.llm.ModelInfo
import dev.ocapp.android.ui.theme.AccentDot
import dev.ocapp.android.ui.theme.Hairline
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.Tag

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.AppContainer
import dev.ocapp.android.data.AppSettings
import dev.ocapp.android.data.ModelCatalogState
import kotlinx.coroutines.delay

/** Settings → Models, wired to the live catalog. Refreshes on open and every few minutes while shown. */
@Composable
fun ModelsSection(container: AppContainer) {
    val catalog by container.models.state.collectAsState()
    val settings by container.settings.state.collectAsState()
    val helperError by container.helperError.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            container.models.refresh(maxAgeMs = 0)
            delay(5 * 60 * 1000L)
        }
    }
    DisposableEffect(Unit) { onDispose { container.models.markSeen() } }

    ModelsSectionContent(
        catalog = catalog,
        settings = settings,
        now = System.currentTimeMillis(),
        onRefresh = { container.models.refresh(maxAgeMs = 0) },
        onToggle = { model, show ->
            container.settings.update { s ->
                val current = s.shownModels ?: catalog.models.toSet()
                s.copy(shownModels = if (show) current + model else current - model)
            }
        },
        onShowAll = { container.settings.update { it.copy(shownModels = null) } },
        onShowNone = { container.settings.update { it.copy(shownModels = emptySet()) } },
        onDefault = { model -> container.settings.update { it.copy(defaultModel = model) } },
        helperError = helperError,
        onHelper = { m -> container.helperError.value = null; container.settings.update { it.copy(helperModel = m) } },
    )
}

/** Stateless so screenshot tests can render it. */
@Composable
fun ModelsSectionContent(
    catalog: ModelCatalogState,
    settings: AppSettings,
    now: Long,
    onRefresh: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onShowAll: () -> Unit,
    onShowNone: () -> Unit,
    onDefault: (String) -> Unit,
    helperError: String? = null,
    onHelper: (String?) -> Unit = {},
    /** The long list starts folded; tests can open it. */
    startOpen: Boolean = false,
) {
    var open by remember { mutableStateOf(startOpen) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                dev.ocapp.android.ui.theme.SectionTitle("Models")
                Text(
                    when {
                        catalog.refreshing -> "Checking OpenCode Go…"
                        catalog.updatedAt == null -> "Not loaded yet"
                        now - catalog.updatedAt < DateUtils.MINUTE_IN_MILLIS -> "${catalog.models.size} models · up to date"
                        else -> "${catalog.models.size} models · checked " +
                            DateUtils.getRelativeTimeSpanString(catalog.updatedAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
                    },
                    style = OcType.monoSmall, color = Oc.colors.faint, modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (catalog.refreshing) CircularProgressIndicator(Modifier.size(20.dp).padding(2.dp), strokeWidth = 1.5.dp, color = Oc.colors.accent)
            else IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh models") }
        }
        catalog.error?.let {
            Text(
                if (catalog.models.isEmpty()) "Couldn't load models. Check your connection and key."
                else "Couldn't check for changes; showing the last list.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
        if (catalog.models.isEmpty()) return@Column

        settings.defaultModel?.takeIf { it !in catalog.models }?.let { gone ->
            Text("Your default, $gone, is no longer offered. Star another model.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        HelperRow(catalog.models, settings.helperModel, helperError, onHelper)
        val shownCount = settings.shownModels?.count { it in catalog.models } ?: catalog.models.size
        val freeCount = catalog.models.count { catalog.info[it]?.isFree == true }
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { open = !open }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Models in chat", style = MaterialTheme.typography.bodyMedium, color = Oc.colors.ink)
                Text("$shownCount of ${catalog.models.size} shown" + (if (freeCount > 0) " · $freeCount free" else "") +
                    (settings.defaultModel?.let { " · default ${it}" } ?: ""),
                    style = OcType.monoSmall, color = Oc.colors.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                if (open) "Hide models" else "Show models", tint = Oc.colors.muted)
        }
        if (!open) return@Column
        Text(
            "Ticked models appear in the chat's model menu. The star is the default for new chats. Prices are per million tokens.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onShowAll) { Text("ALL") }
            TextButton(onClick = onShowNone) { Text("NONE") }
        }
        // Ticked first, then free, then the rest (each in OpenCode's order), so your models aren't buried in a long list.
        // Order fixed when the list loads, so rows don't jump while you tick boxes.
        val shownAtOpen = remember(catalog.models) { settings.shownModels }
        catalog.models.sortedBy { m ->
            when {
                shownAtOpen?.contains(m) ?: false -> 0
                catalog.info[m]?.isFree == true -> 1
                else -> 2
            }
        }.forEach { m ->
            val shown = settings.shownModels?.contains(m) ?: true
            val isDefault = m == settings.defaultModel
            Row(
                Modifier.fillMaxWidth().clickable { onToggle(m, !shown) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = shown, onCheckedChange = { onToggle(m, it) })
                val info = catalog.info[m]
                Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(m, style = OcType.mono, color = Oc.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ModelFacts(info, isNew = m in catalog.newModels)
                }
                IconButton(onClick = { onDefault(m) }) {
                    if (isDefault) Icon(Icons.Default.Star, "Default model", tint = MaterialTheme.colorScheme.primary)
                    else Icon(Icons.Outlined.StarOutline, "Make default", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Tags and price under a model's name: FREE, NEW, TRAINS ON DATA, 2x PEAK, "$0.15 in · $0.60 out" (per million tokens). */
@Composable
private fun ModelFacts(info: ModelInfo?, isNew: Boolean) {
    val c = Oc.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (info?.isFree == true) Tag("free", accent = true)
        if (isNew) Tag("new", accent = true)
        if (info?.trains == true) Tag("trains on data")
        if (info != null && !info.isFree) {
            val peak = info.peakMultiplier ?: 1.0
            if (peak > 1.0) Tag("${"%.0f".format(peak)}× peak")
            info.inputPrice?.let { inP ->
                Text("\$${price(inP)} in · \$${price(info.outputPrice ?: 0.0)} out", style = OcType.monoSmall, color = c.faint, maxLines = 1)
            }
        }
    }
}

/** 0.15 -> "0.15", 2.0 -> "2", 0.003 -> "0.003". */
private fun price(p: Double): String = java.math.BigDecimal(p).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/** Which cheap model does chores (chat titles). */
@Composable
private fun HelperRow(models: List<String>, helper: String?, error: String?, onHelper: (String?) -> Unit) {
    val c = Oc.colors
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Helper model", style = MaterialTheme.typography.bodyMedium, color = c.ink)
                Text("Names chats from the first question and answer.", style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            Box {
                Row(
                    Modifier.clip(MaterialTheme.shapes.small).background(c.sunken)
                        .clickable { open = true }.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(helper ?: "Off", style = OcType.mono, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 150.dp))
                    Icon(Icons.Default.UnfoldMore, "Choose helper model", Modifier.padding(start = 4.dp).size(14.dp), tint = c.muted)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    (listOf<String?>(null) + models).forEach { m ->
                        DropdownMenuItem(
                            text = { Text(m ?: "Off (use the question's first line)", style = OcType.mono, color = c.ink) },
                            leadingIcon = { if (m == helper) AccentDot(8.dp) else Box(Modifier.size(8.dp)) },
                            onClick = { open = false; onHelper(m) },
                        )
                    }
                }
            }
        }
        error?.let { Text(dev.ocapp.android.ui.chat.friendlyError(it), style = MaterialTheme.typography.bodySmall, color = c.danger) }
    }
    Hairline()
}
