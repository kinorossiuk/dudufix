package com.dudufix.cockpit.domain.voice

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Desktop replay of the exact detector packaged in the app. No Android dependencies. */
fun main(args: Array<String>) {
    val detector = WakeWordDetector(File(args[0]).readBytes())
    val source = DataInputStream(System.`in`.buffered())
    val bytes = ByteArray(1024)
    val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val frame = FloatArray(512)
    val output = System.out.bufferedWriter()
    val pending = DataOutputStream(File(args[1]).outputStream().buffered())
    repeat(source.readInt()) { case ->
        detector.reset()
        val count = source.readInt()
        var first = -1
        var hits = 0
        val start = System.nanoTime()
        repeat(count) { block ->
            source.readFully(bytes)
            for (i in frame.indices) frame[i] = samples[i] / 32768f
            when (val decision = detector.accept(frame)) {
                WakeDecision.Wait -> Unit
                WakeDecision.Accept -> {
                    if (first == -1) first = block + 1
                    hits++
                    detector.reset()
                }
                is WakeDecision.Verify -> {
                    pending.writeInt(case)
                    pending.writeInt(block + 1)
                    pending.writeInt(decision.samples.size)
                    decision.samples.forEach { pending.writeShort((it * 32768).toInt()) }
                }
            }
        }
        val nanos = System.nanoTime() - start
        output.appendLine("$first,$hits,$count,$nanos")
    }
    pending.close()
    output.flush()
}
