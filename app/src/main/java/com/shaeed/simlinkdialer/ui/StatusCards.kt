package com.shaeed.simlinkdialer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The audio alert, pinned above the tabs rather than placed inside Status.
 *
 * It is the one thing on this screen the server cannot work out for itself: with the call up and
 * the socket healthy, audio on the earpiece is simply missing, and nothing in the protocol reports
 * that. Someone glancing at the handset has to be able to see it without choosing a tab first.
 */
@Composable
fun AudioAlertCard(card: LinkCard, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerFor(card.severity)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Audio", style = MaterialTheme.typography.labelMedium)
            Text(card.title, style = MaterialTheme.typography.titleMedium)
            card.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/**
 * Live calls, read-only. Control stays with Asterisk: a second controller answering or muting from
 * the handset is how the server ends up believing a route it no longer holds. The one call this
 * screen can end is one placed here by hand, which has its own card.
 */
@Composable
fun CallsCard(
    rows: List<StatusPresentation.CallRow>,
    summary: String,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Calls · $summary", style = MaterialTheme.typography.titleSmall)
            if (rows.isEmpty()) {
                Text(
                    "Nothing in progress",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            rows.forEach { row ->
                Column {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = severityText(row.severity),
                    )
                    Text(row.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** SIM, signal, battery and the current audio route — the `network` and `battery` events, on screen. */
@Composable
fun DeviceCard(rows: List<StatusPresentation.DeviceRow>, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Device", style = MaterialTheme.typography.titleSmall)
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(0.42f),
                    )
                    Text(
                        text = row.value,
                        style = MaterialTheme.typography.bodySmall,
                        color = severityText(row.severity),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun severityText(severity: Severity) = when (severity) {
    Severity.ERROR -> MaterialTheme.colorScheme.error
    Severity.WARN -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
