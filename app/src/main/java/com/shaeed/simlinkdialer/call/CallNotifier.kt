package com.shaeed.simlinkdialer.call

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.shaeed.simlinkdialer.CallActivity
import com.shaeed.simlinkdialer.protocol.CallSnapshot

/**
 * The handset's own call notification, with Answer / Decline / Hang up.
 *
 * Posted by [com.shaeed.simlinkdialer.CallControlService], **not** `GatewayService`: Telecom
 * binds the InCallService whether or not the gateway is running, and a call that arrives with
 * the gateway stopped is exactly the one nobody else can deal with.
 *
 * Its own channel, at high importance but **silent**: the manifest does not declare
 * `IN_CALL_SERVICE_RINGING`, so Telecom owns the ringtone and a second sound here would double it.
 */
class CallNotifier(private val context: Context) {

    private val manager: NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    private var shown: CallScreen.Screen? = null

    /**
     * @param calls the live call list. Reposts only when the rendered content changes —
     *   `onDetailsChanged` fires repeatedly as a call connects, and rebuilding on each would
     *   make the notification flicker.
     */
    fun update(calls: List<CallSnapshot>) {
        val screen = CallScreen.screen(calls)
        if (CallScreen.sameNotification(screen, shown)) return
        shown = screen
        if (screen == null) {
            manager.cancel(NOTIFICATION_ID)
            return
        }
        ensureChannel()
        manager.notify(NOTIFICATION_ID, build(screen))
    }

    /** Called when Telecom unbinds: no service, no calls, no notification. */
    fun clear() {
        shown = null
        manager.cancel(NOTIFICATION_ID)
    }

    private fun build(screen: CallScreen.Screen) =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(screen.number)
            .setContentText(listOfNotNull(screen.status, screen.alsoLine).joinToString(" · "))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            // Keeps it off the lock screen in full: the call screen below shows the caller, and
            // that one the person can at least dismiss.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(screenIntent(screen.callId))
            // A ringing call earns the screen; one already up does not need to interrupt.
            .apply { if (screen.ringing) setFullScreenIntent(screenIntent(screen.callId), true) }
            .also { builder ->
                screen.actions.forEach { action ->
                    builder.addAction(0, CallScreen.label(action), actionIntent(screen.callId, action))
                }
            }
            .build()

    private fun screenIntent(callId: Int): PendingIntent = PendingIntent.getActivity(
        context,
        callId,
        Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun actionIntent(callId: Int, action: CallScreen.Action): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            CallActionReceiver.requestCode(callId, action),
            CallActionReceiver.intent(context, callId, action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun ensureChannel() {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "The call ringing or in progress on this handset"
                // Telecom rings; this channel only needs to be seen.
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private companion object {
        const val CHANNEL_ID = "simlink_call"
        const val NOTIFICATION_ID = 2
    }
}
