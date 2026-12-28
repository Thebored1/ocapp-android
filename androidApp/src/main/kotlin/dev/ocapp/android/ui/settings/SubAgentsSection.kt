package dev.ocapp.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.AppContainer
import dev.ocapp.android.ui.chat.modelLabel
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.Tag
import dev.ocapp.core.agent.DeepResearchSetup

/**
 * The pool sub-agents are picked from. The chat model only orchestrates; research runs on these,
 * so a big paid model can't end up doing the legwork by accident.
 */
@Composable
fun SubAgentsSection(container: AppContainer) {
    val catalog by container.models.state.collectAsState()
    val settings by container.settings.state.collectAsState()
    val c = Oc.colors
    var open by remember { mutableStateOf(false) }
    val candidates = catalog.models.filter { it != DeepResearchSetup.FALLBACK && catalog.info[it]?.tools != false }
    val pool = DeepResearchSetup.pool(settings.workerModels, catalog.info).toSet()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        dev.ocapp.android.ui.theme.SectionTitle("Sub-agents")
        Text(
            "Your chat model only orchestrates and writes. Research and critique run on sub-agents, picked in turn from " +
                "these models (free ones at their highest thinking). hy4-flash is the fallback " +
                "when no sub-agent is available or all of them fail. Models marked \"trains on data\" only work after you allow training in the OpenCode console.",
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { open = !open }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Sub-agent models", style = MaterialTheme.typography.bodyMedium, color = c.ink)
                Text(
                    (if (pool.isEmpty()) "none available · hy4-flash only" else pool.joinToString { catalog.info[it]?.name ?: modelLabel(it) }) +
                        if (settings.workerModels == null) " · default (free)" else "",
                    style = OcType.monoSmall, color = c.faint, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = c.muted)
        }
        if (!open) return@Column
        if (settings.workerModels != null) TextButton(onClick = { container.settings.update { it.copy(workerModels = null) } }) {
            Text("USE THE FREE DEFAULT")
        }
        // Pool first, then free, then the rest; order fixed while the list is open so rows don't jump.
        val order = remember(catalog.models) { candidates.sortedBy { m -> if (m in pool) 0 else if (catalog.info[m]?.isFree == true) 1 else 2 } }
        order.forEach { m ->
            val info = catalog.info[m]
            val inPool = m in pool
            Row(
                Modifier.fillMaxWidth().clickable {
                    container.settings.update { s -> s.copy(workerModels = if (inPool) pool - m else pool + m) }
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = inPool, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(info?.name ?: modelLabel(m), style = MaterialTheme.typography.bodyMedium, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (info?.isFree == true) Tag("free", accent = true)
                        if (info?.trains == true) Tag("trains on data")
                        if (info != null && !info.isFree) info.inputPrice?.let {
                            Text("$$it in · $${info.outputPrice ?: 0.0} out", style = OcType.monoSmall, color = c.faint)
                        }
                    }
                }
            }
        }
    }
}
