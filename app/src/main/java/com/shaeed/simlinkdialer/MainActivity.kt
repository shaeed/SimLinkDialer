package com.shaeed.simlinkdialer

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shaeed.simlinkdialer.ui.theme.SimLinkDialerTheme

/**
 * Gateway dashboard. Also the activity registered for ACTION_DIAL — Android only offers an app the
 * dialer role if it answers that intent. There is no dial pad or in-call UI yet; see CLAUDE.md.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SimLinkDialerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    GatewayDashboard()
                }
            }
        }
    }
}

/** Permissions the gateway needs at runtime; the rest are normal permissions. */
private fun runtimePermissions(): Array<String> = buildList {
    add(Manifest.permission.CALL_PHONE)
    add(Manifest.permission.READ_PHONE_STATE)
    add(Manifest.permission.READ_CALL_LOG)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

/**
 * ACTION_CHANGE_DEFAULT_DIALER stopped working in Android Q; the role has to be requested through
 * RoleManager there.
 */
private fun defaultDialerIntent(context: Context): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        when {
            roleManager == null -> null
            !roleManager.isRoleAvailable(RoleManager.ROLE_DIALER) -> null
            else -> roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
        }
    } else {
        @Suppress("DEPRECATION")
        Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).putExtra(
            TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME,
            context.packageName,
        )
    }

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GatewayDashboard() {
    val context = LocalContext.current
    val settings = remember { GatewaySettings(context) }

    var serverUrl by remember { mutableStateOf(settings.serverUrl) }
    var authToken by remember { mutableStateOf(settings.authToken) }

    val logs by LogBuffer.logs.collectAsState()
    val listState = rememberLazyListState()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        granted.filterValues { !it }.keys.forEach {
            LogBuffer.append("PERMISSION DENIED: ${it.substringAfterLast('.')}")
        }
    }
    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        LogBuffer.append(
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                "Default dialer role granted"
            } else {
                "Default dialer role NOT granted — call control will not work"
            },
        )
    }

    LaunchedEffect(Unit) { permissionLauncher.launch(runtimePermissions()) }

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.size - 1)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("SimLink Gateway") }) },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("Asterisk WebSocket URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = authToken,
                onValueChange = { authToken = it },
                label = { Text("Auth token (sent as Bearer)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    settings.serverUrl = serverUrl
                    settings.authToken = authToken
                    val serviceIntent = Intent(context, GatewayService::class.java).apply {
                        putExtra(GatewayService.EXTRA_SERVER_URL, serverUrl)
                        putExtra(GatewayService.EXTRA_AUTH_TOKEN, authToken)
                    }
                    context.startForegroundService(serviceIntent)
                    LogBuffer.append("Starting gateway service → $serverUrl")
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Start / reconnect service")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val intent = defaultDialerIntent(context)
                        if (intent == null) {
                            LogBuffer.append("Dialer role unavailable on this device")
                        } else {
                            roleLauncher.launch(intent)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Default dialer", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${context.packageName}")),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Disable doze", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = { LogBuffer.clear() },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Clear log", fontSize = 12.sp)
                }
            }

            Text(
                text = "Live log",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF1E1E1E), shape = RoundedCornerShape(8.dp))
                    .padding(8.dp),
            ) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(logs) { line ->
                        Text(
                            text = line,
                            color = Color(0xFF00FF00),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}
