package com.dudufix.cockpit.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build

/**
 * Registers a BroadcastReceiver safely on FYT/DUDU OS head units (Android 10-13+).
 * On API < 33, avoids ContextCompat's RECEIVER_NOT_EXPORTED permission wrapper which
 * blocks SystemUI broadcasts such as ACTION_USER_PRESENT on Android 10.
 *
 * [broadcastPermission] restricts who may send the protected broadcast. An
 * exported receiver without it accepts the action from any installed app, so
 * an OEM wake action must name the system permission that guards it.
 */
@SuppressLint("UnspecifiedRegisterReceiverFlag")
internal fun Context.safeRegisterReceiver(
    receiver: BroadcastReceiver,
    filter: IntentFilter,
    exported: Boolean = false,
    broadcastPermission: String? = null
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val flag = if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED
        try {
            registerReceiver(receiver, filter, broadcastPermission, null, flag)
            return
        } catch (_: Throwable) {
            // Fall through on OEM ROMs with broken API 33+ hooks
        }
    }
    runCatching {
        if (broadcastPermission != null) {
            registerReceiver(receiver, filter, broadcastPermission, null)
        } else {
            registerReceiver(receiver, filter)
        }
    }
}
