package com.dudufix.cockpit.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * Self-healing Accessibility watchdog for FYT 7862S head units.
 * When granted WRITE_SECURE_SETTINGS once via ADB, automatically restores
 * DudufixSplitAccessibilityService in Settings.Secure if FYT sleep-kill clears it.
 */
object AccessibilitySelfHealer {
    private const val REBIND_TOGGLE_DELAY_MILLIS = 220L

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun removeComponentFromColonList(existing: String?, packageName: String): String {
        val prefix = "${packageName.trim()}/"
        return existing.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith(prefix, ignoreCase = true) }
            .joinToString(":")
    }

    fun mergeComponentIntoColonList(
        existing: String?,
        fullComponent: String,
        shortComponent: String
    ): String {
        val parts = existing.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()

        val alreadyPresent = parts.any {
            it.equals(fullComponent, ignoreCase = true) ||
                it.equals(shortComponent, ignoreCase = true)
        }
        if (!alreadyPresent) {
            parts.add(fullComponent)
        }
        return parts.joinToString(":")
    }

    suspend fun forceRebindAccessibilityService(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        val cr = context.contentResolver
        val toggledOff = runCatching {
            val current = Settings.Secure.getString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val withoutSelf = removeComponentFromColonList(current, context.packageName)
            Settings.Secure.putString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                withoutSelf
            )
            if (withoutSelf.isEmpty()) {
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            }
            true
        }.getOrDefault(false)
        if (!toggledOff) return false
        delay(REBIND_TOGGLE_DELAY_MILLIS)
        return ensureAccessibilityEnabled(context)
    }

    fun ensureAccessibilityEnabled(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) {
            return SplitScreenOrchestrator.isAccessibilityEnabledInSettings(context)
        }
        val cr = context.contentResolver
        val comp = ComponentName(context, DudufixSplitAccessibilityService::class.java)
        val full = comp.flattenToString()
        val short = comp.flattenToShortString()

        return runCatching {
            val current = Settings.Secure.getString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val merged = mergeComponentIntoColonList(current, full, short)
            if (merged != current.orEmpty()) {
                Settings.Secure.putString(
                    cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    merged
                )
            }
            val masterEnabled = Settings.Secure.getInt(
                cr,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
            if (masterEnabled != 1) {
                Settings.Secure.putInt(
                    cr,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
            }
            true
        }.getOrDefault(false)
    }
}
