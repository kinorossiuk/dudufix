package com.dudufix.cockpit

import com.dudufix.cockpit.data.ObdConnectionMode
import com.dudufix.cockpit.domain.obd.ObdConnectionStatus
import com.dudufix.cockpit.domain.obd.ObdTelemetryState
import com.dudufix.cockpit.domain.obd.applyObdSimulationTransition
import com.dudufix.cockpit.domain.obd.withTestCoolant
import com.dudufix.cockpit.domain.voice.VoiceWakeAudioStability
import com.dudufix.cockpit.domain.weather.WeatherUiState
import com.dudufix.cockpit.service.refreshWeather
import com.dudufix.cockpit.service.runVoiceWakeRetries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeRegressionTest {
    @Test
    fun simulationEntryDisconnectsAndClearsLiveStateButPreservesTestSelection() {
        val live = MutableStateFlow(ObdTelemetryState())
        val simulation = ObdConnectionMode.SIMULATION
        var disconnects = 0
        for (transport in listOf("BLE GATT", "RFCOMM SPP")) {
            for (status in listOf(ObdConnectionStatus.CONNECTING, ObdConnectionStatus.CONNECTED)) {
                val mode = if (transport == "BLE GATT") ObdConnectionMode.BLE_GATT else ObdConnectionMode.CLASSIC_SPP
                live.value = ObdTelemetryState(
                    coolantTempC = 90, batteryVoltage = 13.8, status = status,
                    deviceName = "adapter", deviceAddress = "AA:BB:CC:DD:EE:FF", transportLabel = transport
                )
                val before = disconnects
                applyObdSimulationTransition(mode, simulation, live) { disconnects++ }
                assertEquals(ObdTelemetryState(), live.value)
                assertEquals(108, live.value.withTestCoolant(108).coolantTempC)
                assertEquals(before + 1, disconnects)

                applyObdSimulationTransition(simulation, simulation, live) { disconnects++ }
                assertNull(live.value.withTestCoolant(null).coolantTempC)
                assertEquals(before + 1, disconnects)
                applyObdSimulationTransition(simulation, mode, live) { disconnects++ }
                assertEquals(before + 1, disconnects)
            }
        }
    }

    @Test
    fun wakeReadFailuresExhaustBackoffAndSuccessfulReadRestoresBudget() = runBlocking {
        val delays = mutableListOf<Long>()
        var calls = 0
        var exhausted = false
        runVoiceWakeRetries(
            listen = { calls++; error("first microphone read failed") },
            shouldRetry = { true },
            onFailure = {},
            onRetry = {},
            onExhausted = { exhausted = true },
            wait = { delays += it }
        )
        assertEquals(5, calls)
        assertEquals(listOf(1500L, 2500L, 4000L, 6000L), delays)
        assertTrue(exhausted)

        calls = 0
        delays.clear()
        exhausted = false
        runVoiceWakeRetries(
            listen = { onAudioRead ->
                calls++
                if (calls == 3) onAudioRead()
                if (calls < 6) error("read failed")
            },
            shouldRetry = { true },
            onFailure = {},
            onRetry = {},
            onExhausted = { exhausted = true },
            wait = { delays += it }
        )
        assertEquals(listOf(1500L, 2500L, 1500L, 2500L, 4000L), delays)
        assertEquals(6, calls)
        assertFalse(exhausted)
    }

    @Test
    fun wakeRetryDoesNotRetryCancellationOrPermissionFailure() = runBlocking {
        for (failure in listOf(CancellationException("screen off"), SecurityException("permission"))) {
            var calls = 0
            var caught: Exception? = null
            try {
                runVoiceWakeRetries(
                    listen = { calls++; throw failure },
                    shouldRetry = { true },
                    onFailure = { error("must not retry") },
                    onRetry = { error("must not retry") },
                    onExhausted = { error("must not exhaust") },
                    wait = { error("must not wait") }
                )
            } catch (e: Exception) {
                caught = e
            }
            assertTrue(caught === failure)
            assertEquals(1, calls)
        }
    }

    @Test
    fun primedReadsAloneCannotRestoreWakeRetryBudget() = runBlocking {
        for (primedSamples in listOf(512, 8000)) {
            var calls = 0
            val delays = mutableListOf<Long>()
            var exhausted = false
            runVoiceWakeRetries(
                listen = { onStableAudio ->
                    calls++
                    val stability = VoiceWakeAudioStability()
                    var remaining = primedSamples
                    while (remaining > 0) {
                        val read = minOf(512, remaining)
                        if (stability.onRead(read, silenced = false)) onStableAudio()
                        remaining -= read
                    }
                    error("recorder read failed after prime")
                },
                shouldRetry = { true },
                onFailure = {},
                onRetry = {},
                onExhausted = { exhausted = true },
                wait = { delays += it }
            )
            assertEquals(5, calls)
            assertEquals(listOf(1500L, 2500L, 4000L, 6000L), delays)
            assertTrue(exhausted)
        }
    }

    @Test
    fun stableWakeAudioRestoresBudgetOncePerOpenAndSilencedSamplesDoNotCount() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        var exhausted = false
        runVoiceWakeRetries(
            listen = { onStableAudio ->
                calls++
                val stability = VoiceWakeAudioStability()
                if (calls == 3) {
                    var confirmations = 0
                    fun read(count: Int, silenced: Boolean) {
                        if (stability.onRead(count, silenced)) {
                            confirmations++
                            onStableAudio()
                        }
                    }
                    read(8000, false)
                    read(0, true)
                    read(512, true)
                    read(15999, false)
                    assertEquals(0, confirmations)
                    read(1, false)
                    read(16000, false)
                    assertEquals(1, confirmations)
                }
                error("recorder failed")
            },
            shouldRetry = { true },
            onFailure = {},
            onRetry = {},
            onExhausted = { exhausted = true },
            wait = { delays += it }
        )
        assertEquals(7, calls)
        assertEquals(listOf(1500L, 2500L, 1500L, 2500L, 4000L, 6000L), delays)
        assertTrue(exhausted)
    }

    @Test
    fun cockpitContentInstallsImmediatelyUnlessAndroid10NeedsAnUnreadyOverlay() = runBlocking {
        for (sdk in listOf(28, 29, 30, 35)) {
            for (overlayAllowed in listOf(false, true)) {
                for (needsOverlay in listOf(false, true)) {
                    for (ready in listOf(false, true)) {
                        val shouldWait = sdk == 29 && overlayAllowed && needsOverlay && !ready
                        if (shouldWait) continue
                        var installs = 0
                        val job = launch(start = CoroutineStart.UNDISPATCHED) {
                            installCockpitContentWhenReady(
                                sdkInt = sdk,
                                overlayAllowed = overlayAllowed,
                                needsOverlay = needsOverlay,
                                foregroundReady = MutableStateFlow(ready),
                                install = { installs++ }
                            )
                        }
                        assertTrue(job.isCompleted)
                        assertEquals(1, installs)
                    }
                }
            }
        }
    }

    @Test
    fun newOrRestoredCockpitContentWaitsAsynchronouslyForHudForegroundAndInstallsOnce() = runBlocking {
        val ready = MutableStateFlow(false)
        var installs = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            installCockpitContentWhenReady(
                sdkInt = 29,
                overlayAllowed = true,
                needsOverlay = true,
                foregroundReady = ready,
                install = { installs++ }
            )
        }
        assertFalse(job.isCompleted)
        assertEquals(0, installs)
        ready.value = true
        job.join()
        ready.value = false
        ready.value = true
        yield()
        assertEquals(1, installs)
    }

    @Test
    fun cockpitContentInstallsAfterHudForegroundTimeout() = runBlocking {
        var installs = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            installCockpitContentWhenReady(
                sdkInt = 29,
                overlayAllowed = true,
                needsOverlay = true,
                foregroundReady = MutableStateFlow(false),
                timeoutMillis = 25L,
                install = { installs++ }
            )
        }
        assertFalse(job.isCompleted)
        assertEquals(0, installs)
        job.join()
        assertEquals(1, installs)
    }

    @Test
    fun cancelledCockpitContentWaitNeverInstalls() = runBlocking {
        for (signalBeforeCancel in listOf(false, true)) {
            val ready = MutableStateFlow(false)
            var installs = 0
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                installCockpitContentWhenReady(
                    sdkInt = 29,
                    overlayAllowed = true,
                    needsOverlay = true,
                    foregroundReady = ready,
                    install = { installs++ }
                )
            }
            if (signalBeforeCancel) ready.value = true
            job.cancelAndJoin()
            ready.value = true
            yield()
            assertEquals(0, installs)
        }
    }

    @Test
    fun cancelledWeatherRequestCannotReplaceNewerUiOrCache() = runBlocking {
        val releaseA = CompletableDeferred<Unit>()
        val a = WeatherUiState(tempC = 1f, cityLabel = "A")
        val b = WeatherUiState(tempC = 2f, cityLabel = "B")
        var cache: WeatherUiState? = null
        var ui: WeatherUiState? = null
        val old = launch(start = CoroutineStart.UNDISPATCHED) {
            refreshWeather(
                fetch = { withContext(NonCancellable) { releaseA.await(); a } },
                save = { cache = it },
                apply = { ui = it }
            )
        }
        old.cancel()
        refreshWeather(fetch = { b }, save = { cache = it }, apply = { ui = it })
        releaseA.complete(Unit)
        old.join()
        assertEquals(b, cache)
        assertEquals(b, ui)

        val cached = b.copy(isCached = true, errorMessage = "offline")
        refreshWeather(fetch = { cached }, save = { cache = it }, apply = { ui = it })
        assertEquals(b, cache)
        assertEquals(cached, ui)
        val failure = WeatherUiState(errorMessage = "offline")
        refreshWeather(fetch = { failure }, save = { cache = it }, apply = { ui = it })
        assertEquals(b, cache)
        assertEquals(failure, ui)
    }
}
