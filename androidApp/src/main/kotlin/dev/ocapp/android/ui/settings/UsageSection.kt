package dev.ocapp.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType

/** One of the Go plan's limit windows, from the usage endpoint. */
data class PlanMeter(val name: String, val percent: Double, val status: String, val resetsAt: String)

/**
 * The only usage figures OpenCode exposes to the key: the 5-hour, weekly and monthly shares of
 * the Go plan's allowance, for the whole workspace. `/v1/usage` has no request/token/cost totals.
 */
@Composable
fun UsageSection(meters: List<PlanMeter>?) {
    val c = Oc.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        dev.ocapp.android.ui.theme.SectionTitle("Usage")
        Text(
            "OpenCode Go plan usage for the whole workspace. Refreshed every minute.",
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
        when {
            meters == null -> Text("Loading…", style = MaterialTheme.typography.bodySmall, color = c.muted)
            meters.isEmpty() -> Text("No plan usage reported.", style = MaterialTheme.typography.bodySmall, color = c.muted)
            else -> meters.forEach { MeterRow(it) }
        }
    }
}

@Composable
private fun MeterRow(m: PlanMeter) {
    val c = Oc.colors
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${m.name} · ${"%.0f".format(m.percent)}%" + if (m.status.isNotBlank() && m.status != "ok") " · ${m.status}" else "",
                style = OcType.mono, color = c.ink,
            )
            if (m.resetsAt.isNotBlank()) Text("resets ${localTime(m.resetsAt)}", style = OcType.monoSmall, color = c.faint)
        }
        LinearProgressIndicator(
            progress = { (m.percent / 100).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
            color = c.accent, trackColor = c.sunken, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
}

/** ISO-8601 UTC → "Mon 30 Nov, 05:30" in the phone's time zone. */
private fun localTime(iso: String): String = runCatching {
    java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))
}.getOrDefault(iso)
