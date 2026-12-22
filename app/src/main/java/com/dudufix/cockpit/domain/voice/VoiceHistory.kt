package com.dudufix.cockpit.domain.voice

import android.content.Context
import android.util.Log
import com.dudufix.cockpit.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(256))
        .apply { allowCoreThreadTimeOut(true) }

    private fun journal(context: Context) = VoiceJournal(File(context.noBackupFilesDir, "voice-history"))

    fun append(context: Context, monitor: Boolean, line: String) {
        if (!BuildConfig.VOICE_TRIAL) return
        try {
            worker.execute {
                try {
                    journal(context).append(monitor, line)
                } catch (_: Exception) {
                    failed.value = true
                    Log.w("VoiceHistory", "Could not persist voice diagnostics")
                }
            }
        } catch (_: RejectedExecutionException) {
            failed.value = true
            Log.w("VoiceHistory", "Voice diagnostic queue is full")
        }
    }

    fun export(context: Context, output: OutputStream) {
        check(BuildConfig.VOICE_TRIAL)
        // A slow or disconnected ADB reader must never hold the writer.
        val snapshot = worker.submit<List<ByteArray>> { journal(context).snapshot() }.get()
        VoiceJournal.writeSnapshot(snapshot, output)
    }
}

/** Two generations per stream. Rejected candidates can never evict accepted turns. */
internal class VoiceJournal(private val directory: File, private val maxBytes: Long = 2L * 1024 * 1024) {
    fun append(monitor: Boolean, line: String) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Voice history unavailable")
        val name = if (monitor) "monitor" else "turns"
        val current = File(directory, name)
        val bytes = line.toByteArray()
        require(bytes.size <= maxBytes && line.endsWith('\n'))
        if (current.length() + bytes.size > maxBytes) {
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
    }

    fun snapshot(): List<ByteArray> = listOf("turns.old", "turns", "monitor.old", "monitor")
        .map { File(directory, it) }.filter { it.isFile }.map { it.readBytes() }

    companion object {
        const val HEADER = "utc\telapsed_ms\tversion\tsession\tturn\tevent\tdetails\n"

        fun writeSnapshot(snapshot: List<ByteArray>, output: OutputStream) {
            output.write(HEADER.toByteArray())
            for (part in snapshot) output.write(part, 0, part.lastIndexOf('\n'.code.toByte()) + 1)
            output.write("# end\n".toByteArray())
        }
    }
}
