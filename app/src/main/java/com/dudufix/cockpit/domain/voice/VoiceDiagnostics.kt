package com.dudufix.cockpit.domain.voice

import android.content.Context
import android.os.SystemClock
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.data.CockpitPreferences
import java.time.Instant
import java.util.UUID

/** The ordinary journal contains only bounded event names and numbers. The optional
 * transcript journal is separate and never receives raw audio or execution results. */
internal class VoiceDiagnostics(
    private val persist: (monitor: Boolean, line: String) -> Unit,
    private val transcript: ((monitor: Boolean, line: String) -> Unit)? = null,
    private val textEnabled: () -> Boolean = { false },
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) : WakeMonitor {
    enum class Event {
        START, MODEL_READY, STOP, SCREEN_OFF, MIC_DEFAULT, MIC_RECOGNITION, MIC_SILENCED, MIC_RESUMED,
        RETRY, RETRIES_EXHAUSTED, PERMISSION_DENIED, SERVICE_BLOCKED, LIBRARY_ERROR,
        CUE_STARTED, CUE_PLAYED, CUE_MUTED, CUE_FAILED, CUE_BUSY, CUE_NO_FOCUS,
        NO_SPEECH, EMPTY_DECODE, REPEATED_WAKE, UNKNOWN_COMMAND,
        VOLUME_QUESTION, PROMPT_PLAYED, PROMPT_SKIPPED, NO_VOLUME, CANCELLED,
        COMMAND_ERROR, INTERRUPTED
    }

    enum class Stage { DIRECT, VERIFIED, REJECTED, COMMAND, PERCENT }

    private val session = UUID.randomUUID().toString()
    private var turn = 0L
    private var active = false
    private var scores = ""
    private var turnRecording: Any? = null

    private fun beginTranscript() {
        turnRecording = textRevision.takeIf { transcript != null && textEnabled() }
    }

    private fun record(event: String, details: String = "", monitor: Boolean = false) {
        val line = "${Instant.now()}\t${elapsed()}\t${BuildConfig.VERSION_NAME}\t$session\t$turn\t$event\t$details\n"
        persist(monitor, line)
    }

    // Bind time and turn before an optional direct-wake transcription runs in parallel.
    @Synchronized
    fun textSink(stage: Stage): ((String) -> Unit)? {
        val writer = transcript ?: return null
        val revision = turnRecording ?: return null
        if (revision !== textRevision || !textEnabled()) return null
        val rejected = stage == Stage.REJECTED
        val key = if (rejected) 0L else turn
        val prefix = "${Instant.now()}\t${elapsed()}\t${BuildConfig.VERSION_NAME}\t$session\t$key\tTEXT_${stage.name}\ttext="
        return { text ->
            // Enqueue under the same lock as invalidation. An earlier decode can
            // never place a write behind a clear, even if logging is turned back on.
            synchronized(textLock) {
                if (revision === textRevision && textEnabled()) {
                    val clean = text.replace(unsafeText, " ").trim().take(120)
                    writer(rejected, "$prefix$clean\n")
                }
            }
        }
    }

    @Synchronized
    fun event(event: Event) {
        record(event.name)
        if (event in terminalEvents) active = false
    }

    @Synchronized
    fun interruptTurn() {
        if (active) event(Event.INTERRUPTED)
    }

    // The matching pair precedes the silence check. The score at the cue can be much lower.
    @Synchronized
    override fun candidate(first: Float, second: Float, threshold: Float, direct: Boolean) {
        beginTranscript()
        scores = "first=$first second=$second threshold=$threshold"
        if (direct) accept("direct") else record("VERIFY", scores, monitor = true)
    }

    @Synchronized
    fun verification(accepted: Boolean, empty: Boolean, text: String? = null) {
        if (accepted) accept("verified")
        else record("REJECT", "reason=${if (empty) "empty" else "not_wake"} $scores", monitor = true)
        if (text != null) textSink(if (accepted) Stage.VERIFIED else Stage.REJECTED)?.invoke(text)
    }

    @Synchronized
    fun manualWake() {
        beginTranscript()
        turn++
        active = true
        record("TAP")
    }

    private fun accept(route: String) {
        turn++
        active = true
        record("WAKE", "route=$route $scores")
    }

    @Synchronized
    override fun standby(windows: Int, noEnergy: Int, below: Int, single: Int, continuing: Int,
                cooldown: Int, best: Float, verifyThreshold: Float) {
        record("STANDBY", "windows=$windows no_energy=$noEnergy below=$below single=$single " +
            "continuing=$continuing cooldown=$cooldown best=${best.takeIf { it.isFinite() } ?: "none"} " +
            "verify_threshold=$verifyThreshold", monitor = true)
    }

    @Synchronized
    fun command(command: VoiceCommand) {
        val name = when (command) {
            VoiceCommand.Wake -> "wake"
            VoiceCommand.NavigateHome -> "home"
            VoiceCommand.UnsupportedDestination -> "unsupported_destination"
            VoiceCommand.AskVolume -> "ask_volume"
            VoiceCommand.GetVolume -> "get_volume"
            is VoiceCommand.SetVolume -> "set_volume"
            is VoiceCommand.AdjustVolume -> if (command.up) "volume_up" else "volume_down"
            is VoiceCommand.Music -> command.name.lowercase()
        }
        record("COMMAND", "type=$name")
    }

    @Synchronized
    fun result(outcome: VoiceCommandOutcome) {
        record("RESULT", "status=${outcome.status.name.lowercase()}")
        active = false
    }

    companion object {
        private val textLock = Any()
        @Volatile private var textRevision = Any()

        fun invalidatePendingText() = synchronized(textLock) {
            textRevision = Any()
        }

        private val unsafeText = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+")
        private val terminalEvents = setOf(Event.NO_SPEECH, Event.EMPTY_DECODE, Event.REPEATED_WAKE,
            Event.UNKNOWN_COMMAND, Event.NO_VOLUME, Event.CANCELLED, Event.COMMAND_ERROR, Event.INTERRUPTED)

        fun forTrial(context: Context): VoiceDiagnostics? {
            if (!BuildConfig.VOICE_TRIAL) return null
            val app = context.applicationContext
            val prefs = CockpitPreferences(app)
            return VoiceDiagnostics(
                persist = { monitor, line -> VoiceHistory.append(app, monitor, line) },
                transcript = { monitor, line -> VoiceHistory.appendTranscript(app, monitor, line) },
                textEnabled = prefs::isVoiceTextEnabled
            )
        }
    }
}
