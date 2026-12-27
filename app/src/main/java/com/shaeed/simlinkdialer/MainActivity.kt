package com.shaeed.simlinkdialer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import com.shaeed.simlinkdialer.call.DialRequest
import com.shaeed.simlinkdialer.call.LocalDialer
import com.shaeed.simlinkdialer.ui.DialPad
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.net.AuthToken
import com.shaeed.simlinkdialer.net.ServerUrl
import com.shaeed.simlinkdialer.protocol.FrameLog
import com.shaeed.simlinkdialer.ui.FixAction
import com.shaeed.simlinkdialer.ui.GatewayPresentation
import com.shaeed.simlinkdialer.ui.LinkStatusCard
import com.shaeed.simlinkdialer.ui.Prerequisites
import com.shaeed.simlinkdialer.ui.AudioAlertCard
import com.shaeed.simlinkdialer.ui.CallsCard
import com.shaeed.simlinkdialer.ui.DeviceCard
import com.shaeed.simlinkdialer.ui.SetupChecklistCard
import com.shaeed.simlinkdialer.ui.StatusPresentation
import com.shaeed.simlinkdialer.ui.theme.SimLinkDialerTheme
import kotlinx.coroutines.delay

/**
 * Gateway dashboard. Also the activity registered for ACTION_DIAL — Android only offers an app the
 * dialer role if it answers that intent. One with no number opens the **Dial** tab; a `tel:` intent
 * surfaces as a card here instead of being dropped. See CLAUDE.md.
 */
class MainActivity : ComponentActivity() {

    /** Bumped on every resume: none of the prerequisites below are observable. */
    private val resumeTick = mutableIntStateOf(0)

    private val dialRequest = mutableStateOf<String?>(null)

    /**
     * Bumped by an `ACTION_DIAL` carrying no number — "open the dialer", which used to show the
     * dashboard and nothing else. A tick rather than a flag so a second such intent re-opens the
     * pad after the person has navigated away.
     */
    private val dialPadTick = mutableIntStateOf(0)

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
        if (savedInstanceState == null && dialRequest.value == null && isDialIntent(intent)) {
            dialPadTick.intValue++
        }
        setContent {
            SimLinkDialerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    GatewayDashboard(
                        resumeTick = resumeTick.intValue,
                        dialPadTick = dialPadTick.intValue,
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
        val number = DialRequest.fromUri(intent.dataString)
        if (number != null) dialRequest.value = number else if (isDialIntent(intent)) dialPadTick.intValue++
    }

    /** `ACTION_DIAL`/`CALL_BUTTON` with nothing to dial: the launcher asking for a dial pad. */
    private fun isDialIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_DIAL || intent?.action == Intent.ACTION_CALL_BUTTON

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
    dialPadTick: Int = 0,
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
    val calls by GatewayState.calls.collectAsState()
    val audio by GatewayState.audio.collectAsState()
    val sims by GatewayState.sims.collectAsState()
    val battery by GatewayState.battery.collectAsState()

    // Every piece of state lives out here, not inside a tab: anything remembered in a branch of
    // the `when` below is thrown away the moment another tab is chosen, which would silently
    // discard a half-typed URL or token.
    var tab by rememberSaveable { mutableIntStateOf(TAB_STATUS) }
    var logFilter by rememberSaveable { mutableStateOf(StatusPresentation.LogFilter.ALL) }
    var dialDigits by rememberSaveable { mutableStateOf("") }
    var dialPadNote by rememberSaveable { mutableStateOf<String?>(null) }

    // An ACTION_DIAL with no number asks for the pad, not the dashboard.
    LaunchedEffect(dialPadTick) { if (dialPadTick > 0) tab = TAB_DIAL }

    val logs by LogBuffer.logs.collectAsState()
    val visibleLogs = remember(logs, logFilter) { StatusPresentation.filter(logs, logFilter) }
    val listState = rememberLazyListState()
    var following by remember { mutableStateOf(true) }
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }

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
    // Keyed on the *filtered* list: with a filter on, the newest line overall is often not shown,
    // and following the unfiltered tail would scroll to an index that is not there.
    LaunchedEffect(visibleLogs.lastOrNull()?.id, visibleLogs.size, following) {
        if (following && visibleLogs.isNotEmpty()) listState.scrollToItem(visibleLogs.size - 1)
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
            // The highlighted field is on the Settings tab, so from Status the message would be
            // the only visible sign and the actual error would be behind a tab nobody opened.
            tab = TAB_SETTINGS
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
                    "A call is in progress. Stopping the gateway leaves it up, and Asterisk " +
                        "will no longer be able to end it. You still can, on this phone.",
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

    val primaryButtons: @Composable () -> Unit = {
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
                    // Stopping does not end a live call, and the gateway stops reporting it.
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
    }

    // A landscape phone has barely 390dp of height, and a title bar plus a pinned card used to
    // take well over half of it, leaving the log pane a few pixels tall. The title says nothing
    // the launcher icon has not already said, so it is the first thing to go when height is short.
    // The window's own height, not Configuration.screenHeightDp, which is the display and so is
    // wrong in split screen and in a freeform window.
    val windowHeight = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }
    val shortViewport = windowHeight < SHORT_VIEWPORT_HEIGHT
    val pinnedMaxHeight = windowHeight * PINNED_MAX_FRACTION

    Scaffold(
        topBar = {
            if (!shortViewport) TopAppBar(title = { Text("SimLink Gateway") })
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .imePadding(),
        ) {
            // Pinned above the tabs, not inside one.
            //
            // The audio alert is the failure nothing else reports, and the dial card owns the only
            // way to end a call placed by hand — and its LaunchedEffect is what resolves that
            // call's id, so inside a tab, switching away mid-dial would leave End call disabled
            // for good.
            val localCall by LocalDialer.localCall.collectAsState()
            val cardNumber = localCall?.number ?: dialNumber
            val audioAlert = StatusPresentation.audioAlert(calls, audio)

            if (audioAlert != null || cardNumber != null) {
                val alert: @Composable () -> Unit = { audioAlert?.let { AudioAlertCard(it) } }
                val dialCard: @Composable () -> Unit = {
                    if (cardNumber != null) {
                        HandsetDialCard(
                            number = cardNumber,
                            localCall = localCall,
                            onDismiss = onDialDismissed.takeIf { localCall == null },
                        )
                    }
                }
                val pinnedPadding = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)

                if (shortViewport) {
                    // Side by side, because stacked they do not fit: on a landscape phone the
                    // alert plus the dial card run past any cap that still leaves the tab below
                    // usable, and the first thing to fall off the bottom is **End call** — the
                    // only way to hang up a call placed at the handset. The cap and the scroll
                    // stay as a backstop for a very short window.
                    Row(
                        modifier = pinnedPadding
                            .heightIn(max = pinnedMaxHeight)
                            .verticalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (audioAlert != null) Box(Modifier.weight(1f)) { alert() }
                        if (cardNumber != null) Box(Modifier.weight(1f)) { dialCard() }
                    }
                } else {
                    // Portrait has the room, and is uncapped on purpose: clipping End call to
                    // save a few pixels of log would be the worse trade by far.
                    Column(
                        modifier = pinnedPadding,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        alert()
                        dialCard()
                    }
                }
            }

            PrimaryTabRow(selectedTabIndex = tab) {
                TAB_TITLES.forEachIndexed { index, title ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = { Text(title, fontSize = 13.sp) },
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    TAB_STATUS -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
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

                        primaryButtons()

                        CallsCard(
                            rows = StatusPresentation.callRows(calls),
                            summary = StatusPresentation.callsSummary(calls),
                        )

                        DeviceCard(
                            rows = StatusPresentation.simRows(
                                sims = sims.values.toList(),
                                // READ_PHONE_STATE specifically: it is what gates SimInfo and
                                // NetworkMonitor. A missing CALL_PHONE breaks dialling, not this.
                                hasPhoneState = PHONE_STATE !in prerequisites.missingPermissions,
                                serviceRunning = serviceRunning,
                            ) + StatusPresentation.batteryRow(battery) +
                                StatusPresentation.audioRow(audio),
                        )
                    }

                    TAB_SETTINGS -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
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

                        primaryButtons()

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Raw frames in the log", fontSize = 13.sp)
                                Text(
                                    "Shows whole numbers and message text",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Switch(
                                checked = showRawFrames,
                                onCheckedChange = {
                                    showRawFrames = it
                                    settings.logRawFrames = it
                                    LogBuffer.append(if (it) "Raw frames ON" else "Raw frames OFF")
                                },
                            )
                        }
                    }

                    TAB_DIAL -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        DialPad(
                            digits = dialDigits,
                            onDigits = { dialDigits = it; dialPadNote = null },
                            callEnabled = true,
                            note = dialPadNote,
                            onCall = {
                                // Through LocalDialer, never TelecomManager directly: it clears
                                // any pending remote dial, so a number typed here cannot inherit
                                // the request_id of a `dial` the server sent seconds ago.
                                when (val result = LocalDialer.place(context, dialDigits)) {
                                    is LocalDialer.Result.Placed -> {
                                        LogBuffer.append(
                                            "HANDSET DIAL ${FrameLog.redactNumber(dialDigits)} (dial pad)",
                                        )
                                        dialPadNote = null
                                        dialDigits = ""
                                        tab = TAB_STATUS
                                    }
                                    is LocalDialer.Result.Refused -> {
                                        dialPadNote = result.message
                                        LogBuffer.append("HANDSET DIAL refused — ${result.message}")
                                    }
                                }
                            },
                        )
                    }

                    TAB_LOG -> Column(
                        // No outer scroll here, so the log can take the rest of the height
                        // instead of the fixed box it needed when the whole page scrolled.
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusPresentation.LogFilter.entries.forEach { option ->
                                FilterChip(
                                    selected = logFilter == option,
                                    onClick = { logFilter = option },
                                    label = {
                                        Text(
                                            StatusPresentation.filterLabel(option),
                                            fontSize = 12.sp,
                                        )
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = {
                                        // Always the summaries, never the raw frames — see
                                        // StatusPresentation.exportText.
                                        clipboard?.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "SimLink log",
                                                StatusPresentation.exportText(visibleLogs),
                                            ),
                                        )
                                        LogBuffer.append(
                                            "Log copied (${visibleLogs.size} lines, redacted)",
                                        )
                                    },
                                ) { Text("Copy", fontSize = 12.sp) }
                                TextButton(
                                    onClick = {
                                        LogBuffer.clear()
                                        following = true
                                    },
                                ) { Text("Clear", fontSize = 12.sp) }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .background(Color(0xFF1E1E1E), shape = RoundedCornerShape(8.dp))
                                .padding(8.dp),
                        ) {
                            // An empty pane under a filter reads as a broken screen; under
                            // Problems, "nothing matched" is the good news and worth saying.
                            if (visibleLogs.isEmpty()) {
                                Text(
                                    text = if (logs.isEmpty()) {
                                        "The log is empty"
                                    } else {
                                        "Nothing matches ${StatusPresentation.filterLabel(logFilter)}"
                                    },
                                    color = Color(0xFF00AA00),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                                items(visibleLogs, key = { it.id }) { line ->
                                    Text(
                                        // The switch chooses what is displayed; both forms are
                                        // kept on the line, so turning it off hides the raw text
                                        // again instead of leaving old lines raw forever.
                                        text = if (showRawFrames) line.raw ?: line.text else line.text,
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
        }
    }
}

/** Backstop for the side-by-side pinned row on a short viewport. Portrait is uncapped. */
private const val PINNED_MAX_FRACTION = 0.36f

/** Below this height the title bar is dropped; a landscape phone is about 390dp. */
private val SHORT_VIEWPORT_HEIGHT = 480.dp

/** Short name, as [com.shaeed.simlinkdialer.device.Permissions.missing] reports them. */
private const val PHONE_STATE = "READ_PHONE_STATE"

private const val TAB_STATUS = 0
private const val TAB_DIAL = 1
private const val TAB_SETTINGS = 2
private const val TAB_LOG = 3
private val TAB_TITLES = listOf("Status", "Dial", "Settings", "Log")

/** Read together, because the checklist shows them together. */
private fun readPrerequisites(context: Context, permissionsBlocked: Boolean) = Prerequisites(
    dialerRole = Permissions.hasDialerRole(context),
    dozeExempt = Permissions.isDozeExempt(context),
    missingPermissions = Permissions.missing(context),
    permissionsBlocked = permissionsBlocked,
)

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
