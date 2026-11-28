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
 */
@SuppressLint("UnspecifiedRegisterReceiverFlag")
internal fun Context.safeRegisterReceiver(
    receiver: BroadcastReceiver,
    filter: IntentFilter,
    exported: Boolean = false
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val flag = if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED
        try {
            registerReceiver(receiver, filter, flag)
            return
        } catch (_: Throwable) {
            // Fall through on OEM ROMs with broken API 33+ hooks
        }
    }
    runCatching { registerReceiver(receiver, filter) }
}
