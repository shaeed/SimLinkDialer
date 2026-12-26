package com.shaeed.simlinkdialer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Theme colours for a [Severity]; the pure layer deliberately does not name colours itself. */
@Composable
internal fun containerFor(severity: Severity): Color = when (severity) {
    Severity.OK -> MaterialTheme.colorScheme.secondaryContainer
    Severity.WARN -> MaterialTheme.colorScheme.tertiaryContainer
    Severity.ERROR -> MaterialTheme.colorScheme.errorContainer
    Severity.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
}

/**
 * The state of the link, which the dashboard could not show at all before: `isConnected` lived
 * inside the service and nothing observed it.
 */
@Composable
fun LinkStatusCard(card: LinkCard, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerFor(card.severity)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Link", style = MaterialTheme.typography.labelMedium)
            Text(card.title, style = MaterialTheme.typography.titleMedium)
            card.detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * The prerequisites that silently disable the gateway: without the dialer role there are no call
 * events at all, and without the doze exemption the socket dies overnight. Each row carries its own
 * fix, so there is one place to look rather than a row of unlabelled buttons.
 *
 * @param expanded collapsed to a single line once everything passes.
 */
@Composable
fun SetupChecklistCard(
    rows: List<ChecklistRow>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onFix: (FixAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val complete = GatewayPresentation.setupComplete(rows)
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (complete) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            },
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = GatewayPresentation.setupSummary(rows),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onExpandedChange(!expanded) }) {
                    Text(if (expanded) "Hide" else "Show", fontSize = 12.sp)
                }
            }

            if (expanded) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Text as well as position, since there is no icon dependency and colour
                        // alone would not be readable for everyone.
                        Text(
                            text = if (row.ok) "OK" else "--",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (row.ok) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.width(28.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.label, style = MaterialTheme.typography.bodyMedium)
                            Text(row.status, style = MaterialTheme.typography.bodySmall)
                        }
                        row.fix?.let { fix ->
                            TextButton(onClick = { onFix(fix) }) {
                                Text(fixLabel(fix), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun fixLabel(fix: FixAction): String = when (fix) {
    FixAction.DIALER_ROLE -> "Default dialer"
    FixAction.DOZE -> "Disable doze"
    FixAction.PERMISSIONS -> "Grant"
    FixAction.APP_SETTINGS -> "App settings"
}
