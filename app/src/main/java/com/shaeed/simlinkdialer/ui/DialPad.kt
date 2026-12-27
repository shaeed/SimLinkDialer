package com.shaeed.simlinkdialer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A deliberately plain dial pad. The gateway is driven from Asterisk; this exists so the handset
 * is a usable phone — which `ROLE_DIALER` expects — and so a number can be dialled by hand during
 * testing without `adb`.
 *
 * It does not place the call itself: that goes through
 * [com.shaeed.simlinkdialer.call.LocalDialer], which clears any pending remote dial first. A
 * number typed here within 15 s of a remote `dial` would otherwise inherit that command's
 * `request_id` and report itself to Asterisk as the call the server asked for — a hazard that
 * was unreachable until this pad existed.
 */
@Composable
fun DialPad(
    digits: String,
    onDigits: (String) -> Unit,
    onCall: () -> Unit,
    callEnabled: Boolean,
    note: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = digits.ifEmpty { "Enter a number" },
            style = if (digits.isEmpty()) {
                MaterialTheme.typography.bodyLarge
            } else {
                MaterialTheme.typography.headlineMedium
            },
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )

        KEYS.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { key ->
                    OutlinedButton(
                        onClick = { onDigits(digits + key) },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Text(key, fontSize = 20.sp)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onCall,
                enabled = callEnabled && digits.isNotEmpty(),
                modifier = Modifier.weight(2f),
            ) {
                Text("Call")
            }
            TextButton(
                onClick = { onDigits(digits.dropLast(1)) },
                enabled = digits.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text("Delete", fontSize = 13.sp)
            }
        }

        note?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private val KEYS = listOf(
    listOf("1", "2", "3"),
    listOf("4", "5", "6"),
    listOf("7", "8", "9"),
    listOf("*", "0", "#"),
    listOf("+", ",", ";"),
)
