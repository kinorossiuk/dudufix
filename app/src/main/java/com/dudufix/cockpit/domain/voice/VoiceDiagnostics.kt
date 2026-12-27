package com.dudufix.cockpit.domain.voice

import android.content.Context
import android.os.SystemClock
import com.dudufix.cockpit.BuildConfig
import java.time.Instant
import java.util.UUID

/** Only bounded vocabulary and numbers cross the logging boundary. */
internal class VoiceDiagnostics(
    private val persist: (monitor: Boolean, line: String) -> Unit,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) : WakeMonitor {
    enum class Event {
        START, STOP, SCREEN_OFF, MIC_DEFAULT, MIC_RECOGNITION, MIC_SILENCED, MIC_RESUMED,
        RETRY, RETRIES_EXHAUSTED, PERMISSION_DENIED, SERVICE_BLOCKED, LIBRARY_ERROR,
        CUE_STARTED, CUE_MUTED, CUE_FAILED, NO_SPEECH, EMPTY_DECODE, REPEATED_WAKE, UNKNOWN_COMMAND,
        COMMAND_ERROR, INTERRUPTED
    }

    private val session = UUID.randomUUID().toString()
    private var turn = 0L
    private var active = false
    private var scores = ""

    private fun record(event: String, details: String = "", monitor: Boolean = false) {
        val line = "${Instant.now()}\t${elapsed()}\t${BuildConfig.VERSION_NAME}\t$session\t$turn\t$event\t$details\n"
        persist(monitor, line)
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
        scores = "first=$first second=$second threshold=$threshold"
        if (direct) accept("direct") else record("VERIFY", scores, monitor = true)
    }

    @Synchronized
    fun verification(accepted: Boolean, empty: Boolean) {
        if (accepted) accept("verified")
        else record("REJECT", "reason=${if (empty) "empty" else "not_wake"} $scores", monitor = true)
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
        private val terminalEvents = setOf(Event.NO_SPEECH, Event.EMPTY_DECODE, Event.REPEATED_WAKE,
            Event.UNKNOWN_COMMAND, Event.COMMAND_ERROR, Event.INTERRUPTED)

        fun forTrial(context: Context): VoiceDiagnostics? {
            if (!BuildConfig.VOICE_TRIAL) return null
            val app = context.applicationContext
            return VoiceDiagnostics(persist = { monitor, line -> VoiceHistory.append(app, monitor, line) })
        }
    }
}
