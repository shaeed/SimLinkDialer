package com.shaeed.simlinkdialer

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shaeed.simlinkdialer.call.CallScreen
import com.shaeed.simlinkdialer.ui.theme.SimLinkDialerTheme

/**
 * The handset's own call screen: the thing an app with `IN_CALL_SERVICE_UI=true` is supposed to
 * have, and the reason an inbound call used to show nothing at all from this app.
 *
 * Separate from [MainActivity] on purpose. This one shows over the lock screen, and the dashboard
 * carries the server URL, the auth token and a log of every frame — none of which belongs on a
 * locked phone's screen.
 *
 * It holds no state of its own: it reads [GatewayState.calls], which [CallControlService] writes,
 * so it follows Asterisk answering or hanging up just as it follows the buttons here, and closes
 * itself when the last call goes.
 */
class CallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        enableEdgeToEdge()
        setContent {
            SimLinkDialerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    val calls by GatewayState.calls.collectAsState()
                    val screen = CallScreen.screen(calls)

                    // Telecom has nothing left, so neither has this.
                    LaunchedEffect(screen == null) { if (screen == null) finish() }

                    screen?.let { CallScreenBody(it) }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
    }

    @Composable
    private fun CallScreenBody(screen: CallScreen.Screen) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(screen.status, style = MaterialTheme.typography.titleMedium)
            Text(
                // Shown whole, unlike the log: this is the screen of the phone being called,
                // and a dialer that hides the caller from the person holding it is useless.
                text = screen.number,
                style = MaterialTheme.typography.displaySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
            screen.alsoLine?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
            ) {
                screen.actions.forEach { action ->
                    Button(
                        onClick = { CallActions.perform(screen.callId, action) },
                        colors = if (action == CallScreen.Action.ANSWER) {
                            ButtonDefaults.buttonColors()
                        } else {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            )
                        },
                    ) {
                        Text(CallScreen.label(action))
                    }
                }
            }
        }
    }
}
