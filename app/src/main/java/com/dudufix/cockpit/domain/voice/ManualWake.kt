package com.dudufix.cockpit.domain.voice

import java.util.concurrent.atomic.AtomicReference

/** One tap per standby period. A late tap cannot leak into the next command or recording. */
internal class ManualWake {
    private enum class State { CLOSED, READY, REQUESTED }
    private val state = AtomicReference(State.CLOSED)

    fun open() { state.set(State.READY) }
    fun request(): Boolean = state.compareAndSet(State.READY, State.REQUESTED)
    fun take(): Boolean = state.compareAndSet(State.REQUESTED, State.CLOSED)
    fun close() { state.set(State.CLOSED) }
}
