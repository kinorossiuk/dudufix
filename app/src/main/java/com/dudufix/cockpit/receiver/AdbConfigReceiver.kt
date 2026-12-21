package com.dudufix.cockpit.receiver

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.ui.normalizeGitHubToken

/**
 * Receives ADB-initiated configuration broadcasts protected by
 * WRITE_SECURE_SETTINGS so head units can register the GitHub reporting token
 * without typing on-screen.
 */
class AdbConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        val prefs = CockpitPreferences(ctx)
        when (action) {
            ACTION_SET_GITHUB_TOKEN -> {
                val normalized = normalizeGitHubToken(intent.getStringExtra(EXTRA_TOKEN).orEmpty())
                if (normalized != null) {
                    prefs.setGitHubReportToken(normalized)
                    Log.i(TAG, "GitHub report token updated via ADB")
                    resultCode = Activity.RESULT_OK
                    resultData = "saved"
                } else {
                    Log.w(TAG, "Rejected invalid GitHub report token via ADB")
                    resultCode = Activity.RESULT_CANCELED
                    resultData = "invalid_token"
                }
            }
            ACTION_CLEAR_GITHUB_TOKEN -> {
                prefs.setGitHubReportToken("")
                Log.i(TAG, "GitHub report token cleared via ADB")
                resultCode = Activity.RESULT_OK
                resultData = "cleared"
            }
        }
    }

    companion object {
        const val ACTION_SET_GITHUB_TOKEN = "${BuildConfig.APPLICATION_ID}.ACTION_SET_GITHUB_TOKEN"
        const val ACTION_CLEAR_GITHUB_TOKEN = "${BuildConfig.APPLICATION_ID}.ACTION_CLEAR_GITHUB_TOKEN"
        const val EXTRA_TOKEN = "token"
        private const val TAG = "DudufixAdbConfig"

        internal fun adbComponent(pkg: String): String {
            val name = AdbConfigReceiver::class.java.name
            return "$pkg/" + if (name.startsWith("$pkg.")) name.removePrefix(pkg) else name
        }

        internal val ADB_SET_TOKEN_COMMAND_TEMPLATE: String
            get() = "adb shell am broadcast -n ${adbComponent(BuildConfig.APPLICATION_ID)} " +
                "-a $ACTION_SET_GITHUB_TOKEN --es $EXTRA_TOKEN \"<여기에_GitHub_토큰_입력>\""
    }
}
