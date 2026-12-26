package com.shaeed.simlinkdialer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import com.shaeed.simlinkdialer.call.DialRequest
import com.shaeed.simlinkdialer.call.LocalDialer
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.net.AuthToken
import com.shaeed.simlinkdialer.net.ServerUrl
import com.shaeed.simlinkdialer.protocol.FrameLog
import com.shaeed.simlinkdialer.ui.FixAction
import com.shaeed.simlinkdialer.ui.GatewayPresentation
import com.shaeed.simlinkdialer.ui.LinkStatusCard
import com.shaeed.simlinkdialer.ui.Prerequisites
import com.shaeed.simlinkdialer.ui.SetupChecklistCard
import com.shaeed.simlinkdialer.ui.theme.SimLinkDialerTheme
import kotlinx.coroutines.delay

/**
 * Gateway dashboard. Also the activity registered for ACTION_DIAL — Android only offers an app the
 * dialer role if it answers that intent. There is still no dial pad or in-call UI; a `tel:` intent
 * surfaces as a card here instead of being dropped. See CLAUDE.md.
 */
class MainActivity : ComponentActivity() {

    /** Bumped on every resume: none of the prerequisites below are observable. */
    private val resumeTick = mutableIntStateOf(0)

    private val dialRequest = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The intent is read on a cold start only: re-reading it after a rotation would bring back
        // a number that had been dismissed. Across a rotation the number is restored from the
        // saved state instead, so an undialled number is not lost either.
        dialRequest.value = if (savedInstanceState == null) {
            DialRequest.fromUri(intent?.dataString)
        } else {
            savedInstanceState.getString(STATE_DIAL_REQUEST)
        }
        setContent {
            SimLinkDialerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    GatewayDashboard(
                        resumeTick = resumeTick.intValue,
                        dialNumber = dialRequest.value,
                        onDialDismissed = { dialRequest.value = null },
                    )
                }
            }
        }
    }

    /** Reached because the manifest sets `launchMode="singleTask"`; the default would not. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DialRequest.fromUri(intent.dataString)?.let { dialRequest.value = it }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DIAL_REQUEST, dialRequest.value)
    }

    private companion object {
        const val STATE_DIAL_REQUEST = "dial_request"
    }
}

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

/** Not every build ships the per-app dialog, and an unguarded start would throw. */
@SuppressLint("BatteryLife")
private fun requestDozeExemption(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}")),
        )
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            LogBuffer.append("No per-app battery dialog — opened the battery optimisation list")
        } catch (e2: ActivityNotFoundException) {
            LogBuffer.append("No battery-optimisation settings screen on this device")
        }
    }
}

private fun appSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.parse("package:${context.packageName}"))

/**
 * True when the log is scrolled to the end. Checked before an append rather than after: the new
 * row is what pushes the viewport away from the bottom.
 */
private fun isAtEnd(state: LazyListState): Boolean {
    val info = state.layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return true
    return last.index >= info.totalItemsCount - 1 &&
        last.offset + last.size <= info.viewportEndOffset + AT_END_SLOP_PX
}

private const val AT_END_SLOP_PX = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GatewayDashboard(
    resumeTick: Int = 0,
    dialNumber: String? = null,
    onDialDismissed: () -> Unit = {},
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val settings = remember { GatewaySettings(context) }

    var serverUrl by rememberSaveable { mutableStateOf(settings.serverUrl) }
    var authToken by rememberSaveable { mutableStateOf(settings.authToken) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var urlError by rememberSaveable { mutableStateOf<String?>(null) }
    var tokenError by rememberSaveable { mutableStateOf<String?>(null) }
    var showRawFrames by rememberSaveable { mutableStateOf(settings.logRawFrames) }

    // What the running service was actually started with, so the primary button can say when the
    // fields no longer match it.
    var savedUrl by remember { mutableStateOf(settings.serverUrl) }
    var savedToken by remember { mutableStateOf(settings.authToken) }

    var settingsOnly by rememberSaveable { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }

    // None of the prerequisites is observable, so they are re-read whenever the dashboard resumes —
    // which is exactly when the person comes back from a system settings screen.
    var prerequisites by remember { mutableStateOf(readPrerequisites(context, settingsOnly)) }

    // Only the person's own override is remembered, and it is dropped whenever setup flips between
    // complete and not: the card then opens by itself when something breaks — losing the dialer
    // role, say — and folds away again once it is fixed.
    val checklist = GatewayPresentation.checklist(prerequisites)
    val setupComplete = GatewayPresentation.setupComplete(checklist)
    var expandOverride by rememberSaveable(setupComplete) { mutableStateOf<Boolean?>(null) }
    val checklistExpanded = expandOverride ?: !setupComplete

    val link by GatewayState.link.collectAsState()
    val serviceRunning by GatewayState.serviceRunning.collectAsState()

    val logs by LogBuffer.logs.collectAsState()
    val listState = rememberLazyListState()
    var following by remember { mutableStateOf(true) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.isEmpty()) {
            // An empty result is a cancelled dialog, not a refusal.
            LogBuffer.append("Permission request dismissed — nothing changed")
        } else {
            granted.filterValues { !it }.keys.forEach {
                LogBuffer.append("PERMISSION DENIED: ${it.substringAfterLast('.')}")
            }
            // No rationale left for something denied means "don't ask again": from here only the
            // system settings screen can grant it, so the row's fix has to change.
            settingsOnly = activity != null && granted.any { (permission, isGranted) ->
                !isGranted && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            }
        }
        prerequisites = readPrerequisites(context, settingsOnly)
    }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        LogBuffer.append(
            if (result.resultCode == Activity.RESULT_OK) {
                "Default dialer role granted"
            } else {
                "Default dialer role NOT granted — call control will not work"
            },
        )
        prerequisites = readPrerequisites(context, settingsOnly)
    }

    // Asked for once per install. It used to fire on every activity creation, which re-logged every
    // permanent denial and offered no way forward; the checklist covers the rest.
    LaunchedEffect(Unit) {
        val ungranted = Permissions.ungranted(context)
        if (ungranted.isNotEmpty() && !settings.permissionsRequested) {
            settings.permissionsRequested = true
            permissionLauncher.launch(ungranted.toTypedArray())
        }
    }

    LaunchedEffect(resumeTick, settingsOnly) {
        prerequisites = readPrerequisites(context, settingsOnly)
        savedUrl = settings.serverUrl
        savedToken = settings.authToken
    }

    // Ticks only while the state carries a retry deadline; otherwise there is nothing to count down.
    var nowUptimeMs by remember(link) { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(link) {
        while (GatewayPresentation.hasCountdown(link)) {
            nowUptimeMs = SystemClock.uptimeMillis()
            delay(1_000)
        }
    }

    // Follow the tail only while the person has left it there. Keyed on the newest line's id, not
    // on the list size, which stops changing once the buffer is full.
    //
    // Only a drag turns following off. Deciding it from the scroll position alone would also catch
    // this effect's own first emission and the programmatic scrolls below, either of which can be
    // evaluated before the list has settled at the end.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) following = false
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && isAtEnd(listState)) following = true
        }
    }
    LaunchedEffect(logs.lastOrNull()?.id, following) {
        if (following && logs.isNotEmpty()) listState.scrollToItem(logs.size - 1)
    }

    val action = GatewayPresentation.primaryAction(
        state = link,
        serviceRunning = serviceRunning,
        settingsChanged = serverUrl.trim() != savedUrl || authToken.trim() != savedToken,
    )

    /** Validate, persist, then (re)start. The one path for every variant of the primary button. */
    fun startGateway() {
        // An unusable URL used to be saved and then crash the service, which START_STICKY
        // restarted onto the same value.
        val url = ServerUrl.validate(serverUrl)
        // Trimmed first: GatewaySettings trims on save anyway, so validating the untyped text
        // would reject a trailing newline the gateway would have handled perfectly well — and a
        // pasted token usually brings one.
        val token = authToken.trim()
        urlError = (url as? ServerUrl.Result.Invalid)?.reason
        tokenError = AuthToken.reason(token)
        if (url !is ServerUrl.Result.Valid || tokenError != null) {
            LogBuffer.append("NOT STARTED — fix the highlighted field first")
            return
        }
        settings.serverUrl = url.url
        settings.authToken = token
        serverUrl = url.url
        authToken = token
        savedUrl = url.url
        savedToken = token
        context.startForegroundService(
            Intent(context, GatewayService::class.java).apply {
                putExtra(GatewayService.EXTRA_SERVER_URL, url.url)
                putExtra(GatewayService.EXTRA_AUTH_TOKEN, token)
            },
        )
        LogBuffer.append("Starting gateway service → ${url.url}")
    }

    fun stopGateway() {
        context.stopService(Intent(context, GatewayService::class.java))
        LogBuffer.append("Stop requested — the gateway will not come back on its own")
    }

    fun applyFix(fix: FixAction) {
        when (fix) {
            FixAction.DIALER_ROLE -> {
                val intent = defaultDialerIntent(context)
                if (intent == null) {
                    LogBuffer.append("Dialer role unavailable on this device")
                } else {
                    roleLauncher.launch(intent)
                }
            }

            FixAction.DOZE -> requestDozeExemption(context)
            FixAction.PERMISSIONS ->
                permissionLauncher.launch(Permissions.ungranted(context).toTypedArray())

            FixAction.APP_SETTINGS -> context.startActivity(appSettingsIntent(context))
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Stop with a call up?") },
            text = {
                Text(
                    "A call is in progress. Stopping the gateway leaves it up, and Asterisk will " +
                        "no longer be able to end it.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStop = false
                        stopGateway()
                    },
                ) { Text("Stop anyway") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text("Keep running") }
            },
        )
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("SimLink Gateway") }) },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding()
                // The cards and the fields together overflow a small screen, and in landscape they
                // overflow any screen. The log below therefore has a fixed height: a LazyColumn
                // inside a scrollable Column would be measured with infinite height and crash.
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Shown for a number waiting to be dialled, and for as long as a call placed here is
            // up — the call outlives the activity, and this is the only way to end it. A live call
            // wins over a newly arrived number, since only the call has an End call button.
            val localCall by LocalDialer.localCall.collectAsState()
            val cardNumber = localCall?.number ?: dialNumber
            if (cardNumber != null) {
                HandsetDialCard(
                    number = cardNumber,
                    localCall = localCall,
                    onDismiss = onDialDismissed.takeIf { localCall == null },
                )
            }

            LinkStatusCard(
                card = GatewayPresentation.linkCard(
                    state = link,
                    serviceRunning = serviceRunning,
                    nowUptimeMs = nowUptimeMs,
                    dialerRole = prerequisites.dialerRole,
                ),
            )

            SetupChecklistCard(
                rows = checklist,
                expanded = checklistExpanded,
                onExpandedChange = { expandOverride = it },
                onFix = { applyFix(it) },
            )

            OutlinedTextField(
                value = serverUrl,
                onValueChange = {
                    serverUrl = it
                    urlError = null
                },
                label = { Text("Asterisk WebSocket URL") },
                isError = urlError != null,
                supportingText = urlError?.let { { Text(it) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = authToken,
                onValueChange = {
                    authToken = it
                    tokenError = null
                },
                label = { Text("Auth token (sent as Bearer)") },
                isError = tokenError != null,
                supportingText = tokenError?.let { { Text(it) } },
                visualTransformation = if (showToken) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(if (showToken) "Hide" else "Show", fontSize = 12.sp)
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { startGateway() },
                    modifier = Modifier.weight(2f),
                ) {
                    Text(action.label, fontSize = 13.sp)
                }

                OutlinedButton(
                    enabled = action.stopEnabled,
                    onClick = {
                        // Stopping with a call up strands it: there is no in-call UI to end it with.
                        if (CallManager.snapshot().isNotEmpty()) {
                            confirmStop = true
                        } else {
                            stopGateway()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Stop", fontSize = 13.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "Live log", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Raw frames", fontSize = 12.sp)
                    Switch(
                        checked = showRawFrames,
                        onCheckedChange = {
                            showRawFrames = it
                            settings.logRawFrames = it
                            LogBuffer.append(
                                if (it) {
                                    "Raw frames ON — numbers and message text will appear below"
                                } else {
                                    "Raw frames OFF"
                                },
                            )
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                    TextButton(
                        onClick = {
                            LogBuffer.clear()
                            following = true
                        },
                    ) {
                        Text("Clear log", fontSize = 12.sp)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LOG_HEIGHT)
                    .background(Color(0xFF1E1E1E), shape = RoundedCornerShape(8.dp))
                    .padding(8.dp),
            ) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(logs, key = { it.id }) { line ->
                        Text(
                            text = line.text,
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

/** Read together, because the checklist shows them together. */
private fun readPrerequisites(context: Context, permissionsBlocked: Boolean) = Prerequisites(
    dialerRole = Permissions.hasDialerRole(context),
    dozeExempt = Permissions.isDozeExempt(context),
    missingPermissions = Permissions.missing(context),
    permissionsBlocked = permissionsBlocked,
)

private val LOG_HEIGHT = 260.dp

/**
 * What the app does with a `tel:` intent while it has no dial pad: show the number, and offer to
 * place and end the call. Never dials on its own — ACTION_DIAL means "show it", and this app holds
 * the dialer role, so an automatic call would have no visible way to be hung up.
 *
 * All of the call state lives in [LocalDialer]; none of it is remembered here, because a rotation
 * would otherwise take the End call button away with it.
 *
 * @param onDismiss null while a call placed here is pending or up: dismissing then would remove
 *   the only hang-up control on the screen.
 */
@Composable
private fun HandsetDialCard(
    number: String,
    localCall: LocalDialer.LocalCall?,
    onDismiss: (() -> Unit)?,
) {
    val context = LocalContext.current
    val callId = localCall?.callId

    // Telecom reports the call asynchronously, so its id has to be picked up after the fact; then
    // the card watches it until the call ends. Keyed on both, so it restarts when either changes.
    LaunchedEffect(localCall?.number, callId) {
        if (localCall == null) return@LaunchedEffect
        if (callId == null) {
            var waitedMs = 0
            while (waitedMs < CALL_ID_WAIT_MS && !LocalDialer.resolveCallId()) {
                delay(CALL_ID_POLL_MS)
                waitedMs += CALL_ID_POLL_MS.toInt()
            }
            // Telecom never produced a call: the dial did not take, so offer it again.
            if (waitedMs >= CALL_ID_WAIT_MS) {
                LocalDialer.forgetUnresolved()
                LogBuffer.append("HANDSET DIAL produced no call")
            }
        } else {
            while (LocalDialer.isUp(callId)) delay(CALL_ID_POLL_MS)
            LocalDialer.forgetIfEnded()
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = when {
                    callId != null -> "Call from the handset (call_id=$callId)"
                    localCall != null -> "Dialling from the handset…"
                    else -> "Dial request from the handset"
                },
                style = MaterialTheme.typography.labelMedium,
            )
            Text(number, style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (localCall == null) {
                    Button(
                        onClick = {
                            when (val result = LocalDialer.place(context, number)) {
                                is LocalDialer.Result.Placed ->
                                    LogBuffer.append("HANDSET DIAL ${FrameLog.redactNumber(number)}")

                                is LocalDialer.Result.Refused ->
                                    LogBuffer.append("HANDSET DIAL REFUSED: ${result.message}")
                            }
                        },
                    ) {
                        Text("Call")
                    }
                } else {
                    Button(
                        enabled = callId != null,
                        onClick = {
                            LogBuffer.append(
                                if (LocalDialer.endCall()) {
                                    "HANDSET CALL ENDED (call_id=$callId)"
                                } else {
                                    "HANDSET CALL could not be ended — Telecom refused"
                                },
                            )
                        },
                    ) {
                        Text("End call")
                    }
                }
                if (onDismiss != null) {
                    OutlinedButton(onClick = onDismiss) { Text("Dismiss") }
                }
            }
        }
    }
}

private const val CALL_ID_POLL_MS = 500L
private const val CALL_ID_WAIT_MS = 10_000
