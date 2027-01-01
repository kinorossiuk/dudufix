package com.dudufix.cockpit.domain.voice

import android.content.Context
import android.util.Log
import com.dudufix.cockpit.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Audio and UI threads never perform file I/O. A snapshot joins the same FIFO as writes. */
internal object VoiceHistory {
    private val failed = MutableStateFlow(false)
    val writeFailed = failed.asStateFlow()
    private val mutableGuide = MutableStateFlow(VoiceGuide())
    val guide = mutableGuide.asStateFlow()
    // Accessed only on the journal worker. Reuse existing records across upgrades.
    private var index: VoiceGuideIndex? = null
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(256))
        .apply { allowCoreThreadTimeOut(true) }

    private fun journal(context: Context) = VoiceJournal(File(context.noBackupFilesDir, "voice-history"))

    private fun transcripts(context: Context) =
        VoiceJournal(File(context.noBackupFilesDir, "voice-transcripts"), 128L * 1024)

    fun appendTranscript(context: Context, monitor: Boolean, line: String) = enqueue {
        transcripts(context).append(monitor, line)
    }

    suspend fun clearTranscripts(context: Context) = withContext(Dispatchers.IO) {
        check(BuildConfig.VOICE_TRIAL)
        VoiceDiagnostics.invalidatePendingText()
        worker.submit { transcripts(context).clear() }.get()
        Unit
    }

    private fun enqueue(block: () -> Unit) {
        if (!BuildConfig.VOICE_TRIAL) return
        try {
            worker.execute {
                try {
                    block()
                } catch (_: Exception) {
                    failed.value = true
                    Log.w("VoiceHistory", "Could not access voice diagnostics")
                }
            }
        } catch (_: RejectedExecutionException) {
            failed.value = true
            Log.w("VoiceHistory", "Voice diagnostic queue is full")
        }
    }

    fun loadGuide(context: Context) {
        val app = context.applicationContext
        enqueue {
            if (index == null) {
                val loaded = journal(app).readGuide()
                index = loaded
                mutableGuide.value = loaded.guide
            }
        }
    }

    fun append(context: Context, monitor: Boolean, line: String) = enqueue {
        val journal = journal(context)
        val rotated = journal.append(monitor, line)
        if (!monitor) {
            val existing = index
            val updated = if (existing == null || rotated) journal.readGuide() else existing.apply { accept(line) }
            index = updated
            mutableGuide.value = updated.guide
        }
    }

    fun export(context: Context, output: OutputStream, includeText: Boolean = false) {
        check(BuildConfig.VOICE_TRIAL)
        // A slow or disconnected ADB reader must never hold the writer.
        val snapshot = worker.submit<List<ByteArray>> {
            val events = journal(context).snapshot()
            if (includeText) events + transcripts(context).snapshot() else events
        }.get()
        VoiceJournal.writeSnapshot(snapshot, output)
    }
}

/** Two generations per stream. Rejected candidates can never evict accepted turns. */
internal class VoiceJournal(private val directory: File, private val maxBytes: Long = 2L * 1024 * 1024) {
    fun append(monitor: Boolean, line: String): Boolean {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Voice history unavailable")
        val name = if (monitor) "monitor" else "turns"
        val current = File(directory, name)
        val bytes = line.toByteArray()
        require(bytes.size <= maxBytes && line.endsWith('\n'))
        val rotated = current.length() + bytes.size > maxBytes
        if (rotated) {
            Files.move(current.toPath(), File(directory, "$name.old").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        RandomAccessFile(current, "rw").use { file ->
            // A power cut can leave a partial last record. Do not join it to a new one.
            var end = file.length()
            while (end > 0) {
                file.seek(end - 1)
                if (file.read() == 10) break
                end--
            }
            if (end != file.length()) file.setLength(end)
            file.seek(end)
            file.write(bytes)
            file.fd.sync()
        }
        return rotated
    }

    fun readGuide(): VoiceGuideIndex {
        val index = VoiceGuideIndex()
        for (name in listOf("turns.old", "turns")) {
            val file = File(directory, name)
            if (!file.isFile) continue
            val bytes = file.readBytes()
            var start = 0
            // A power cut can leave a partial last event. Ignore it just as export does.
            for (end in bytes.indices) {
                if (bytes[end] != '\n'.code.toByte()) continue
                index.accept(bytes.decodeToString(start, end))
                start = end + 1
            }
        }
        return index
    }

    private fun parts() = listOf("turns.old", "turns", "monitor.old", "monitor").map { File(directory, it) }

    fun clear() = parts().forEach { Files.deleteIfExists(it.toPath()) }

    fun snapshot(): List<ByteArray> = parts().filter { it.isFile }.map { it.readBytes() }

    companion object {
        const val HEADER = "utc\telapsed_ms\tversion\tsession\tturn\tevent\tdetails\n"

        fun writeSnapshot(snapshot: List<ByteArray>, output: OutputStream) {
            output.write(HEADER.toByteArray())
            for (part in snapshot) output.write(part, 0, part.lastIndexOf('\n'.code.toByte()) + 1)
            output.write("# end\n".toByteArray())
        }
    }
}
