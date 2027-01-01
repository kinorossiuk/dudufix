package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.MicrophoneProbe
import com.dudufix.cockpit.domain.voice.selectVoiceMicrophone
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VoiceMicrophoneTest {
    private class Input(val name: String) : Closeable {
        var closed = false
        override fun close() {
            assertFalse("double release of $name", closed)
            closed = true
        }
    }

    private class Routes {
        val opened = mutableListOf<Input>()
        val probes = mutableListOf<String>()

        fun open(name: String): Input {
            assertTrue("must release previous recorder before opening $name", opened.all { it.closed })
            return Input(name).also { opened += it }
        }

        fun choose(
            compare: Boolean = true,
            recognition: () -> Input? = { open("speech") },
            fallback: () -> Input? = { open("default") },
            result: (String) -> MicrophoneProbe
        ): Input = runBlocking {
            selectVoiceMicrophone(compare, { recognition() }, { fallback() }) {
                probes += it.name
                result(it.name)
            }.also { assertFalse(it.closed) }
        }
    }

    @Test fun recognitionSignalOrSystemSilencingNeverOpensAnotherInput() {
        for (state in listOf(MicrophoneProbe.SIGNAL, MicrophoneProbe.SILENCED)) {
            val routes = Routes()
            val input = routes.choose { state }
            assertSame(routes.opened.single(), input)
            assertEquals(listOf("speech"), routes.probes)
        }
    }

    @Test fun quietCabinPrefersSpeechWhenNeitherInputHasSignal() {
        val routes = Routes()
        val input = routes.choose { MicrophoneProbe.QUIET }
        assertEquals(listOf("speech", "default", "speech"), routes.opened.map { it.name })
        assertEquals(listOf("speech", "default"), routes.probes)
        assertSame(routes.opened.last(), input)
    }

    @Test fun keepDefaultIfItWorksOrAndroidHasSilencedIt() {
        for (state in listOf(MicrophoneProbe.SIGNAL, MicrophoneProbe.SILENCED)) {
            val routes = Routes()
            val input = routes.choose { if (it == "speech") MicrophoneProbe.QUIET else state }
            assertEquals(listOf("speech", "default"), routes.probes)
            assertEquals(2, routes.opened.size)
            assertSame(routes.opened.last(), input)
        }
    }

    @Test fun manualTestAndStableKeepTheExistingFallbackWithoutASecondProbe() {
        val routes = Routes()
        val input = routes.choose(compare = false) { MicrophoneProbe.QUIET }
        assertEquals(listOf("speech"), routes.probes)
        assertEquals("default", input.name)
    }

    @Test fun unreadableOrMissingRecognitionUsesDefaultImmediately() {
        for (read in listOf<() -> MicrophoneProbe>({ MicrophoneProbe.UNREADABLE }, { error("read failed") })) {
            val routes = Routes()
            assertEquals("default", routes.choose { read() }.name)
            assertEquals(listOf("speech"), routes.probes)
        }
        assertEquals("default", Routes().choose(recognition = { null }) { error("unexpected probe") }.name)
    }

    @Test fun cancellationDuringEitherProbeReleasesTheRecorderAndStopsSelection() {
        for (cancelAt in listOf("speech", "default")) {
            val routes = Routes()
            assertThrows(CancellationException::class.java) {
                routes.choose {
                    if (it == cancelAt) throw CancellationException("stop")
                    MicrophoneProbe.QUIET
                }
            }
            assertTrue(routes.opened.all { it.closed })
            assertEquals(cancelAt, routes.opened.last().name)
        }
    }

    @Test fun reopenFailureCanReturnToAnAvailableDefaultAfterAQuietTie() {
        val routes = Routes()
        val input = routes.choose(recognition = {
            if (routes.opened.isEmpty()) routes.open("speech") else null
        }) { MicrophoneProbe.QUIET }
        assertEquals("default", input.name)
        assertEquals(3, routes.opened.size)
        assertEquals(2, routes.probes.size)
    }

    @Test fun permissionLossIsPropagatedAndMissingInputsFailWithoutLooping() {
        val routes = Routes()
        assertThrows(SecurityException::class.java) {
            routes.choose { throw SecurityException("permission lost") }
        }
        assertTrue(routes.opened.single().closed)
        var attempts = 0
        assertThrows(IllegalStateException::class.java) {
            routes.choose(recognition = { attempts++; null }, fallback = { attempts++; null }) {
                error("unexpected probe")
            }
        }
        assertEquals(3, attempts)
    }
}
