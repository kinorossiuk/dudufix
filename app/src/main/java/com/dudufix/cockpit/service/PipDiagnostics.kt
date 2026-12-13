package com.dudufix.cockpit.service

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.dudufix.cockpit.BuildConfig
import java.time.Instant

/** Stores only the app's PIP observations, without reading Android's global logs. */
internal class PipDiagnostics private constructor(
    private val automatic: Boolean
) {
    private val startedAt = SystemClock.elapsedRealtime()
    private val events = ArrayDeque<String>()
    private val header = "${Instant.now()} | ${BuildConfig.VERSION_NAME} | " +
        "${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"

    fun record(event: String) {
        if (events.size == MAX_EVENTS) events.removeFirst()
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        events.addLast("+${elapsed}ms ${event.take(MAX_EVENT_LENGTH)}")
    }

    fun save(context: Context) {
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val report = (listOf(header) + events).joinToString("\n")
        val editor = prefs.edit()
        if (automatic) {
            editor.putString(AUTOMATIC_REPORT, report)
        } else {
            for (index in MANUAL_REPORT_COUNT - 1 downTo 1) {
                editor.putString("manual_$index", prefs.getString("manual_${index - 1}", null))
            }
            editor.putString("manual_0", report)
        }
        editor.apply()
    }

    /**
     * Appends this run's events to the diagnostic-test report. The test tab must
     * not rotate the manual PIP launch reports: each TC click is one event, and
     * replacing manual_0 each time would push the real layout logs out.
     */
    fun appendToTestReport(context: Context) {
        if (events.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        var report = prefs.getString(TEST_REPORT, null)
        for (event in events) {
            report = appendDiagnosticReportLine(report, header, event, MAX_EVENTS)
        }
        prefs.edit().putString(TEST_REPORT, report).apply()
    }

    companion object {
        private const val PREFERENCES = "pip_diagnostics"
        private const val AUTOMATIC_REPORT = "automatic"
        private const val TEST_REPORT = "manual_test"
        private const val MANUAL_REPORT_COUNT = 3
        private const val MAX_EVENTS = 48
        private const val MAX_EVENT_LENGTH = 640

        fun start(automatic: Boolean): PipDiagnostics? =
            if (BuildConfig.PIP_DIAGNOSTICS) PipDiagnostics(automatic) else null

        fun reportForIssue(context: Context, failureScreen: Boolean): String? {
            val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            val launches = (0 until MANUAL_REPORT_COUNT).mapNotNull { prefs.getString("manual_$it", null) } +
                listOfNotNull(prefs.getString(AUTOMATIC_REPORT, null))
            return selectPipIssueReport(launches, failureScreen)
                ?: if (failureScreen) null else prefs.getString(TEST_REPORT, null)
        }

        fun export(context: Context): String? {
            val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            val reports = buildList {
                for (index in 0 until MANUAL_REPORT_COUNT) {
                    prefs.getString("manual_$index", null)?.let(::add)
                }
                prefs.getString(TEST_REPORT, null)?.let(::add)
                prefs.getString(AUTOMATIC_REPORT, null)?.let(::add)
            }
            return reports.takeIf { it.isNotEmpty() }?.joinToString(
                separator = "\n\n",
                prefix = "Dudufix PIP diagnostics\n\n"
            )
        }
    }
}

internal fun selectPipIssueReport(reports: List<String>, failureScreen: Boolean): String? =
    reports.asSequence()
        .filter { report ->
            !failureScreen || report.lineSequence().lastOrNull()?.let {
                it.endsWith(" Result: Error") || it.endsWith(" Result: NeedsAccessibilityPermission")
            } == true
        }
        .maxByOrNull { report ->
            val timestamp = report.substringBefore('\n').substringBefore(" | ")
            runCatching { Instant.parse(timestamp) }.getOrDefault(Instant.MIN)
        }

/**
 * Appends one event to a persisted diagnostic report while keeping its header
 * and at most [maxEvents] event lines. Kept pure so the capacity/retention
 * behavior can be unit tested without Android SharedPreferences.
 */
internal fun appendDiagnosticReportLine(
    existing: String?,
    header: String,
    event: String,
    maxEvents: Int = 48
): String {
    val lines = existing?.takeIf { it.isNotBlank() }?.lines()?.toMutableList()
        ?: mutableListOf(header)
    lines.add(event)
    while (lines.size > maxEvents + 1) {
        lines.removeAt(1)
    }
    return lines.joinToString("\n")
}
