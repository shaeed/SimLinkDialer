package com.shaeed.simlinkdialer.device

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat

/**
 * Runtime-permission and prerequisite checks.
 *
 * Every gated operation checks first and replies `permission_denied` — the gateway is driven
 * remotely, so a SecurityException would be an unexplained failure on the Asterisk side.
 */
object Permissions {

    /** Everything the gateway asks for at runtime, across all three phases. */
    fun runtime(): Array<String> = buildList {
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.READ_PHONE_NUMBERS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasAll(context: Context, vararg permissions: String): Boolean =
        permissions.all { has(context, it) }

    /** Everything still ungranted, in full, ready to hand to a permission request. */
    fun ungranted(context: Context): List<String> = runtime().filterNot { has(context, it) }

    /** Short names of everything still ungranted, for the `health` event and the dashboard. */
    fun missing(context: Context): List<String> =
        ungranted(context).map { it.substringAfterLast('.') }

    /** Without the dialer role Telecom never binds the InCallService and call control is dead. */
    fun hasDialerRole(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)
                ?.isRoleHeld(RoleManager.ROLE_DIALER) == true
        } else {
            @Suppress("DEPRECATION")
            context.packageName ==
                (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage
        }

    /** Doze will eventually kill the socket without an exemption. */
    fun isDozeExempt(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
}
