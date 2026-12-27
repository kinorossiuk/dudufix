package com.dudufix.cockpit.domain.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.ObdConnectionMode
import com.dudufix.cockpit.receiver.BootAndWakeReceiver
import com.dudufix.cockpit.service.safeRegisterReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class DiscoveredObdDevice(
    val address: String,
    val name: String,
    val isBleLikely: Boolean,
    val rssi: Int
)

enum class ObdConnectionStatus(val labelKo: String) {
    IDLE("대기 중"),
    SCANNING("OBD 어댑터 검색 중"),
    CONNECTING("연결 중"),
    CONNECTED("연결됨"),
    ERROR("연결 오류")
}

data class ObdTelemetryState(
    val coolantTempC: Int? = null,
    val batteryVoltage: Double? = null,
    val status: ObdConnectionStatus = ObdConnectionStatus.IDLE,
    val deviceName: String = "",
    val deviceAddress: String = "",
    val transportLabel: String = "",
    val lastUpdatedMillis: Long = 0L,
    /**
     * When the voltage was last read. Kept separately from
     * [lastUpdatedMillis] so a working ATRV response still reaches the HUD
     * while the ECU coolant PID is missing, without keeping a stale coolant
     * value alive.
     */
    val batteryVoltageUpdatedMillis: Long = 0L,
    val errorMessage: String? = null,
    val isSimulated: Boolean = false
) {
    val coolantDisplayText: String
        get() {
            val reading = coolantTempC?.let { "${it}°C" } ?: "--°C"
            return if (isSimulated) "$reading 테스트" else reading
        }

    val voltageDisplayText: String
        get() = batteryVoltage?.let { String.format(Locale.US, "%.1f V", it) } ?: "-- V"

    internal val supportsDiagnosis: Boolean
        get() = status == ObdConnectionStatus.CONNECTED &&
            (transportLabel == "BLE GATT" || transportLabel == "RFCOMM SPP")
}

internal const val COOLANT_FRESHNESS_MILLIS = 10_000L
internal const val CONNECT_TIMEOUT_MILLIS = 12_000L
internal const val BLE_HANDSHAKE_TIMEOUT_MILLIS = 6_000L

internal fun computeReconnectBackoffMillis(attempt: Int): Long = when {
    attempt <= 0 -> 3_000L
    attempt == 1 -> 5_000L
    attempt == 2 -> 8_000L
    attempt == 3 -> 12_000L
    else -> 15_000L
}

internal fun ObdTelemetryState.expireCoolant(now: Long): ObdTelemetryState {
    // Legacy/simulated states may not carry a voltage timestamp; fall back to
    // the coolant timestamp in that case. Otherwise each value expires only
    // from its own last read.
    val voltageUpdatedAt =
        if (batteryVoltageUpdatedMillis > 0L) batteryVoltageUpdatedMillis else lastUpdatedMillis
    val coolantExpired = now - lastUpdatedMillis >= COOLANT_FRESHNESS_MILLIS
    val voltageExpired = now - voltageUpdatedAt >= COOLANT_FRESHNESS_MILLIS
    if (!coolantExpired && !voltageExpired) return this

    // A connected adapter that keeps answering ATRV but not 0105 still has a
    // usable voltage: clear only the stale coolant and keep the live voltage.
    val coolantCleared = coolantExpired &&
        (coolantTempC != null || (status == ObdConnectionStatus.CONNECTED && errorMessage == null))
    val voltageCleared = voltageExpired && batteryVoltage != null
    if (!coolantCleared && !voltageCleared) return this

    return copy(
        coolantTempC = if (coolantCleared) null else coolantTempC,
        batteryVoltage = if (voltageCleared) null else batteryVoltage,
        errorMessage = if (coolantCleared) {
            errorMessage ?: "수온 응답을 받지 못했습니다."
        } else {
            errorMessage
        }
    )
}

internal fun ObdTelemetryState.withTestCoolant(tempC: Int?): ObdTelemetryState =
    if (tempC == null) this else copy(
        coolantTempC = tempC,
        isSimulated = true
    )

internal fun ObdTelemetryState.withLiveReadings(
    tempC: Int,
    voltage: Double?,
    voltageQueried: Boolean,
    now: Long
): ObdTelemetryState = copy(
    coolantTempC = tempC,
    batteryVoltage = if (voltageQueried) voltage else batteryVoltage,
    batteryVoltageUpdatedMillis = if (voltageQueried) now else batteryVoltageUpdatedMillis,
    status = ObdConnectionStatus.CONNECTED,
    lastUpdatedMillis = now,
    errorMessage = null
)

/**
 * Applies a voltage read without touching the coolant freshness timer. Used
 * when the adapter answers ATRV but the vehicle does not answer the coolant
 * PID, so the stale coolant still expires while the voltage keeps updating.
 */
internal fun ObdTelemetryState.withLiveVoltage(
    voltage: Double,
    now: Long
): ObdTelemetryState = copy(
    batteryVoltage = voltage,
    batteryVoltageUpdatedMillis = now
)

internal fun shouldSkipReconnect(
    live: ObdTelemetryState,
    targetAddress: String,
    hasTransport: Boolean,
    now: Long,
    connectTimeoutMillis: Long = CONNECT_TIMEOUT_MILLIS
): Boolean {
    val normalizedTarget = targetAddress.trim()
    if (normalizedTarget.isEmpty() || !live.deviceAddress.trim().equals(normalizedTarget, ignoreCase = true)) {
        return false
    }
    if (live.status == ObdConnectionStatus.CONNECTING) {
        return live.lastUpdatedMillis == 0L || (now - live.lastUpdatedMillis) < connectTimeoutMillis
    }
    if (!hasTransport || live.status != ObdConnectionStatus.CONNECTED) return false
    // The adapter link is alive while either reading is fresh. A missing
    // coolant PID must not force a reconnect while ATRV keeps answering.
    val lastLiveMillis = maxOf(live.lastUpdatedMillis, live.batteryVoltageUpdatedMillis)
    return now - lastLiveMillis < COOLANT_FRESHNESS_MILLIS
}

internal fun shouldTriggerWatchdogReconnect(
    live: ObdTelemetryState,
    config: CockpitConfig,
    hasTransport: Boolean,
    now: Long,
    nextRetryAtMillis: Long,
    pollLoopActive: Boolean = false
): Boolean {
    // A slow poll cycle (protocol search + ATRV wait + interval) can outlast
    // the freshness window; the loop itself handles silent adapters, so the
    // watchdog must not restart the connection while it is still working.
    if (pollLoopActive) return false
    if (config.obdAddress.isBlank() || config.obdMode == ObdConnectionMode.SIMULATION) return false
    if (live.status == ObdConnectionStatus.SCANNING) return false
    if (shouldSkipReconnect(live, config.obdAddress, hasTransport, now)) return false
    return now >= nextRetryAtMillis
}

/**
 * Passive broadcast values are accepted only while no hardware session owns the
 * telemetry. A broadcast that arrives mid-connection would replace the device
 * address with the synthetic "INTENT" address and make the watchdog reconnect.
 */
internal fun shouldAcceptPassiveObdBroadcast(
    hasActiveHardwareTransport: Boolean,
    pollLoopActive: Boolean,
    currentStatus: ObdConnectionStatus,
    configuredAddress: String,
    configuredMode: ObdConnectionMode
): Boolean {
    if (hasActiveHardwareTransport || pollLoopActive) return false
    val hardwareConfigured = configuredAddress.isNotBlank() && configuredMode != ObdConnectionMode.SIMULATION
    if (hardwareConfigured && currentStatus == ObdConnectionStatus.CONNECTING) return false
    return true
}

internal fun applyObdSimulationTransition(
    previousMode: ObdConnectionMode?,
    mode: ObdConnectionMode,
    live: MutableStateFlow<ObdTelemetryState>,
    disconnect: () -> Unit
) {
    if (mode == ObdConnectionMode.SIMULATION && previousMode != ObdConnectionMode.SIMULATION) {
        disconnect()
        live.value = ObdTelemetryState()
    }
}

/**
 * Shared singleton managing DUDU Wireless OBD (BLE GATT UART), Classic ELM327 RFCOMM SPP,
 * passive broadcast input, and bench simulation states.
 */
object ObdCoolantManager {
    const val ACTION_PASSIVE_OBD_COOLANT = "com.dudufix.action.OBD_COOLANT"
    const val EXTRA_TEMP_C = "temp_c"
    const val EXTRA_VOLTAGE = "voltage"

    private const val POLL_INTERVAL_MILLIS = FuelTripPoller.IDLE_DELAY
    private const val SCAN_TIMEOUT_MILLIS = 10000L
    private const val AT_COMMAND_TIMEOUT_MILLIS = 2200L
    private const val ATZ_COMMAND_TIMEOUT_MILLIS = 3000L
    private const val ATZ_SETTLE_DELAY_MILLIS = 650L
    private const val FIRST_PID_TIMEOUT_MILLIS = 5500L
    private const val SEARCHING_COMMAND_TIMEOUT_MILLIS = 6000L
    private const val DIAGNOSTIC_COMMAND_TIMEOUT_MILLIS = 5500L
    private const val TRIP_QUERY_TIMEOUT_MILLIS = 1200L
    private const val TRIP_SAMPLE_TIMEOUT_MILLIS = 3000L
    private const val ACTION_FYT_ACCOFF = "com.fyt.boot.ACCOFF"

    /** Bounds the pre-command drain so a streaming adapter cannot spin it. */
    private const val SPP_DRAIN_MAX_BYTES = 8 * 1024
    private const val SPP_DRAIN_TIMEOUT_MILLIS = 200L
    private const val BT_STATE_ON_SETTLE_MILLIS = 1500L
    private const val MAX_CONSECUTIVE_MISSES = 6

    /**
     * A link is only declared dead after this many cycles in which neither the
     * coolant PID nor ATRV produced a value, even when the coolant miss
     * counter is already past [MAX_CONSECUTIVE_MISSES].
     */
    private const val SILENT_ADAPTER_FAIL_CYCLES = 2

    /**
     * The watchdog may take over a poll loop that has not refreshed its
     * heartbeat for this long, even if the loop coroutine is still "active"
     * (for example stuck in a socket read).
     */
    private const val POLL_LOOP_STALL_MILLIS = 30_000L

    /**
     * After a prompt, a default-write GATT link still needs its write callback
     * before the next characteristic write can be accepted. Waiting briefly
     * avoids a failed ATRV write that clears the live voltage.
     */
    private const val BLE_WRITE_SETTLE_TIMEOUT_MILLIS = 300L

    /** Caps a runaway adapter stream so the response buffer cannot grow. */
    private const val MAX_RESPONSE_CHARS = 16 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var tripPrefs: CockpitPreferences
    private val trip = FuelTripRecorder { tripPrefs.saveFuelTrip(it) }
    internal val fuelTrip = trip.state

    /** A user confirmation is the only path to a new trip. No commands go to the car. */
    internal fun resetFuelTrip() = trip.reset(System.currentTimeMillis())

    internal fun calibrateTrip(snapshot: FuelTripTotals, liters: Double, km: Double?) =
        trip.calibrateAndReset(snapshot, liters, km, System.currentTimeMillis())

    internal fun clearFuelCalibration(expected: FuelCalibration) = trip.clearCalibration(expected)

    private val _telemetry = MutableStateFlow(ObdTelemetryState())
    private val testCoolantTemp = MutableStateFlow<Int?>(null)
    val telemetry: StateFlow<ObdTelemetryState> = combine(_telemetry, testCoolantTemp) { live, testTemp ->
        live.withTestCoolant(testTemp)
    }.stateIn(scope, SharingStarted.Eagerly, ObdTelemetryState())

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredObdDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredObdDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private class DiagnosticRequest(val connection: Long, val clearResult: ObdDiagnosticState.Result?)

    private val _diagnosis = MutableStateFlow<ObdDiagnosticState>(ObdDiagnosticState.Idle)
    internal val diagnosis = _diagnosis.asStateFlow()
    private var pendingDiagnosis: DiagnosticRequest? = null

    private val initialized = AtomicBoolean(false)
    private val connectionId = AtomicLong(0)
    private var appContext: Context? = null
    @Volatile private var cachedConfig: CockpitConfig? = null

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var uartChannel: BleUartChannel? = null
    @Volatile private var gattReady = false
    private val bleResponseBuffer = StringBuilder()
    /**
     * A monotonic prompt counter instead of a timestamp: an adapter can answer
     * within the same millisecond as the command, which made a millisecond
     * comparison miss the prompt and wait for the full timeout.
     */
    private val blePromptSeq = AtomicLong(0)
    /** Incremented by the GATT write callback so the next write can wait. */
    private val bleWriteSeq = AtomicLong(0)
    @Volatile
    private var bleLastWriteStatus = BluetoothGatt.GATT_SUCCESS
    @Volatile
    private var reconnectAttempt = 0
    @Volatile
    private var nextReconnectAtMillis = 0L

    private var activeScanCallback: ScanCallback? = null
    private var scanJob: Job? = null
    private var bleTimeoutJob: Job? = null
    private var pollJob: Job? = null

    /**
     * Connection id of the poll loop currently issuing commands, plus a
     * heartbeat refreshed every cycle. A slow cycle (coolant protocol search +
     * ATRV wait + interval) can exceed the data freshness window, so the
     * watchdog must not reconnect while this loop is making progress. If the
     * loop stops refreshing the heartbeat (for example a socket read that never
     * terminates), the watchdog is allowed to recover it again.
     */
    @Volatile
    private var pollLoopConnectionId = -1L
    @Volatile
    private var pollLoopHeartbeatMillis = 0L
    private var btRecoveryJob: Job? = null
    private var sppSocket: BluetoothSocket? = null

    // FYT may cut ACC before turning off the display, while the Bluetooth adapter
    // stays powered. A screen wake alone must not undo an explicit ACC OFF.
    private var accOff = false
    private var displayOn = true
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_FYT_ACCOFF, Intent.ACTION_SHUTDOWN -> accOff = true
                BootAndWakeReceiver.ACTION_FYT_ACCON,
                BootAndWakeReceiver.ACTION_FYT_WAKEUP,
                BootAndWakeReceiver.ACTION_QUICKBOOT_POWERON -> accOff = false
                Intent.ACTION_SCREEN_OFF -> displayOn = false
                Intent.ACTION_SCREEN_ON -> displayOn = true
                else -> return
            }
            synchronized(this@ObdCoolantManager) {
                trip.setVehicleAwake(displayOn && !accOff)
                // Never carry a pending diagnostic command across an ignition cycle.
                if (!trip.awake && pendingDiagnosis != null) resetDiagnosis()
            }
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            val ctx = appContext ?: context?.applicationContext ?: return
            when (btState) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    btRecoveryJob?.cancel()
                    synchronized(this@ObdCoolantManager) {
                        val id = connectionId.incrementAndGet()
                        pollJob?.cancel()
                        pollJob = null
                        closeTransportResources()
                        val cfg = cachedConfig ?: CockpitPreferences(ctx).load().also { cachedConfig = it }
                        if (cfg.obdAddress.isNotBlank() && cfg.obdMode != ObdConnectionMode.SIMULATION) {
                            _telemetry.value = ObdTelemetryState(
                                status = ObdConnectionStatus.ERROR,
                                deviceName = cfg.obdName.ifBlank { cfg.obdAddress },
                                deviceAddress = cfg.obdAddress,
                                transportLabel = cfg.obdMode.name,
                                lastUpdatedMillis = SystemClock.elapsedRealtime(),
                                errorMessage = "기기의 블루투스가 꺼져 있습니다."
                            )
                        } else if (connectionId.get() == id) {
                            _telemetry.update {
                                it.copy(
                                    coolantTempC = null,
                                    batteryVoltage = null,
                                    status = ObdConnectionStatus.ERROR,
                                    errorMessage = "기기의 블루투스가 꺼져 있습니다."
                                )
                            }
                        }
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    reconnectAttempt = 0
                    nextReconnectAtMillis = 0L
                    btRecoveryJob?.cancel()
                    btRecoveryJob = scope.launch {
                        delay(BT_STATE_ON_SETTLE_MILLIS)
                        reconnectIfNeeded(ctx, CockpitPreferences(ctx).load())
                    }
                }
            }
        }
    }

    private val passiveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PASSIVE_OBD_COOLANT) return
            if (!intent.hasExtra(EXTRA_TEMP_C)) return
            // On Android 10-12 this dynamically registered receiver is
            // implicitly exported, so any app can send the passive broadcast.
            // It must never overwrite a live Bluetooth session: the watchdog
            // would see the INTENT address and restart the real connection.
            val cfg = cachedConfig
            val accepted = shouldAcceptPassiveObdBroadcast(
                hasActiveHardwareTransport = gatt != null || sppSocket != null,
                pollLoopActive = isPollLoopActive(),
                currentStatus = _telemetry.value.status,
                configuredAddress = cfg?.obdAddress.orEmpty(),
                configuredMode = cfg?.obdMode ?: ObdConnectionMode.SIMULATION
            )
            if (!accepted) return
            val tempC = intent.getIntExtra(EXTRA_TEMP_C, Int.MIN_VALUE)
            if (tempC !in -40..215) return
            val voltage = intent.getDoubleExtra(EXTRA_VOLTAGE, Double.NaN).takeIf { it.isFinite() && it > 0.0 }
            val now = SystemClock.elapsedRealtime()
            _telemetry.value = ObdTelemetryState(
                coolantTempC = tempC,
                batteryVoltage = voltage,
                status = ObdConnectionStatus.CONNECTED,
                deviceName = "Broadcast Bridge",
                deviceAddress = "INTENT",
                transportLabel = "INTENT",
                lastUpdatedMillis = now,
                batteryVoltageUpdatedMillis = if (voltage != null) now else 0L,
                errorMessage = null,
                isSimulated = false
            )
        }
    }

    @Synchronized
    fun updateConfig(config: CockpitConfig) {
        val previous = cachedConfig
        cachedConfig = config
        trip.setEcoTarget(if (config.ecoEnabled) config.ecoTarget else 0)
        trip.setGpsAssist(config.gpsDistanceAssist)
        if (previous != null && (previous.gasolineEstimate != config.gasolineEstimate ||
                previous.engineCc != config.engineCc || previous.obdAddress != config.obdAddress)
        ) trip.interrupt()
        applyObdSimulationTransition(previous?.obdMode, config.obdMode, _telemetry) {
            disconnectInternal(clearTelemetry = false, resetBackoff = true)
        }
    }

    @Synchronized
    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val ctx = context.applicationContext
        appContext = ctx
        tripPrefs = CockpitPreferences(ctx)
        val initial = tripPrefs.load()
        cachedConfig = initial
        trip.setEcoTarget(if (initial.ecoEnabled) initial.ecoTarget else 0)
        trip.restore(tripPrefs.loadFuelTrip())
        trip.setGpsAssist(initial.gpsDistanceAssist)
        displayOn = ctx.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        trip.setVehicleAwake(displayOn)
        ctx.safeRegisterReceiver(powerReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SHUTDOWN)
        })
        ctx.safeRegisterReceiver(powerReceiver, IntentFilter().apply {
            addAction(ACTION_FYT_ACCOFF)
            addAction(BootAndWakeReceiver.ACTION_FYT_ACCON)
            addAction(BootAndWakeReceiver.ACTION_FYT_WAKEUP)
            addAction(BootAndWakeReceiver.ACTION_QUICKBOOT_POWERON)
        }, exported = true, broadcastPermission = "android.permission.DEVICE_POWER")
        val filter = IntentFilter(ACTION_PASSIVE_OBD_COOLANT)
        ctx.safeRegisterReceiver(passiveReceiver, filter, exported = false)
        ctx.safeRegisterReceiver(btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), exported = true)
        scope.launch {
            while (isActive) {
                delay(1000L)
                val now = SystemClock.elapsedRealtime()
                _telemetry.update { it.expireCoolant(now) }
                trip.expire(now)
                synchronized(this@ObdCoolantManager) {
                    if (!trip.awake) return@synchronized
                    val cfg = cachedConfig ?: CockpitPreferences(ctx).load().also { cachedConfig = it }
                    val hasTransport = gatt != null || sppSocket != null
                    if (shouldTriggerWatchdogReconnect(
                            _telemetry.value,
                            cfg,
                            hasTransport,
                            now,
                            nextReconnectAtMillis,
                            pollLoopActive = isPollLoopActive()
                        )
                    ) {
                        val btReady = hasBluetoothConnectPermission(ctx) && getBluetoothAdapter(ctx)?.isEnabled == true
                        if (!btReady) {
                            scheduleReconnectBackoff(now)
                        } else {
                            connectInternal(ctx, cfg.obdAddress, cfg.obdName, cfg.obdMode, isAutoRetry = true)
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun reconnectIfNeeded(context: Context, config: CockpitConfig) {
        updateConfig(config)
        if (!trip.awake) return
        if (config.obdAddress.isBlank() || config.obdMode == ObdConnectionMode.SIMULATION) return
        val now = SystemClock.elapsedRealtime()
        _telemetry.update { it.expireCoolant(now) }
        val live = _telemetry.value
        val hasTransport = gatt != null || sppSocket != null
        if (isPollLoopActive()) return
        if (shouldSkipReconnect(live, config.obdAddress, hasTransport, now)) return
        nextReconnectAtMillis = 0L
        connectInternal(context, config.obdAddress, config.obdName, config.obdMode, isAutoRetry = true)
    }

    fun hasBluetoothScanPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasBluetoothPermissions(context: Context): Boolean =
        hasBluetoothScanPermission(context) && hasBluetoothConnectPermission(context)

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startScan(context: Context) {
        init(context)
        val ctx = context.applicationContext
        if (!hasBluetoothScanPermission(ctx) || !hasBluetoothConnectPermission(ctx)) {
            _telemetry.update {
                if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
                else it.copy(status = ObdConnectionStatus.ERROR, errorMessage = "블루투스/위치 권한이 필요합니다.")
            }
            return
        }
        val adapter = getBluetoothAdapter(ctx)
        if (adapter == null || !adapter.isEnabled) {
            _telemetry.update {
                if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
                else it.copy(status = ObdConnectionStatus.ERROR, errorMessage = "블루투스가 꺼져 있습니다.")
            }
            return
        }

        val currentMap = linkedMapOf<String, DiscoveredObdDevice>()
        runCatching {
            adapter.bondedDevices?.forEach { dev ->
                val name = runCatching { dev.name }.getOrNull() ?: "Bonded OBD"
                currentMap[dev.address] = DiscoveredObdDevice(
                    address = dev.address,
                    name = name,
                    isBleLikely = dev.type == BluetoothDevice.DEVICE_TYPE_LE || dev.type == BluetoothDevice.DEVICE_TYPE_DUAL,
                    rssi = -50
                )
            }
        }
        _discoveredDevices.value = currentMap.values.toList()

        stopScanInternal(adapter)
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _telemetry.update {
                if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
                else it.copy(
                    status = ObdConnectionStatus.IDLE,
                    errorMessage = "BLE 스캐너를 사용할 수 없어 페어링 기기만 표시합니다."
                )
            }
            return
        }

        _isScanning.value = true
        _telemetry.update {
            if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
            else it.copy(status = ObdConnectionStatus.SCANNING, errorMessage = null)
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val devName = runCatching { dev.name }.getOrNull() ?: result.scanRecord?.deviceName ?: "BLE Device"
                val upper = devName.uppercase(Locale.US)
                val looksLikeObd = upper.contains("OBD") || upper.contains("DUDU") ||
                    upper.contains("ELM") || upper.contains("V-LINK") ||
                    upper.contains("VGATE") || upper.contains("IOS-V") ||
                    result.scanRecord?.serviceUuids?.isNotEmpty() == true
                synchronized(this@ObdCoolantManager) {
                    if (activeScanCallback !== this) return
                    if (!looksLikeObd && !currentMap.containsKey(dev.address)) return
                    currentMap[dev.address] = DiscoveredObdDevice(
                        address = dev.address,
                        name = devName,
                        isBleLikely = true,
                        rssi = result.rssi
                    )
                    _discoveredDevices.value = currentMap.values.sortedByDescending { it.rssi }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(this@ObdCoolantManager) {
                    if (activeScanCallback !== this) return
                    activeScanCallback = null
                    scanJob?.cancel()
                    scanJob = null
                    _isScanning.value = false
                    _telemetry.update {
                        if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
                        else it.copy(status = ObdConnectionStatus.ERROR, errorMessage = "BLE 스캔 실패 (코드 $errorCode)")
                    }
                }
            }
        }

        activeScanCallback = callback
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val scanStarted = runCatching {
            scanner.startScan(null, settings, callback)
            true
        }.getOrDefault(false)
        if (!scanStarted) {
            activeScanCallback = null
            _isScanning.value = false
            _telemetry.update {
                if (it.status == ObdConnectionStatus.CONNECTED || it.status == ObdConnectionStatus.CONNECTING) it
                else it.copy(status = ObdConnectionStatus.ERROR, errorMessage = "BLE 스캔을 시작하지 못했습니다.")
            }
            return
        }

        val jobCallback = callback
        scanJob?.cancel()
        scanJob = scope.launch {
            delay(SCAN_TIMEOUT_MILLIS)
            synchronized(this@ObdCoolantManager) {
                if (!isActive || activeScanCallback !== jobCallback) return@launch
                stopScanInternal(adapter)
                _telemetry.update {
                    if (it.status == ObdConnectionStatus.SCANNING) it.copy(status = ObdConnectionStatus.IDLE) else it
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun connect(
        context: Context,
        address: String,
        name: String,
        mode: ObdConnectionMode
    ) {
        val base = cachedConfig ?: CockpitPreferences(context.applicationContext).load()
        updateConfig(base.copy(obdAddress = address, obdName = name, obdMode = mode))
        reconnectAttempt = 0
        nextReconnectAtMillis = 0L
        connectInternal(context, address, name, mode, isAutoRetry = false)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun connectInternal(
        context: Context,
        address: String,
        name: String,
        mode: ObdConnectionMode,
        isAutoRetry: Boolean
    ) {
        init(context)
        val ctx = context.applicationContext
        if (mode == ObdConnectionMode.SIMULATION) {
            return
        }
        val normalizedAddress = address.trim().uppercase(Locale.US)
        if (normalizedAddress.isBlank()) {
            _telemetry.value = _telemetry.value.copy(
                status = ObdConnectionStatus.ERROR,
                errorMessage = "연결할 DUDU OBD 또는 ELM327 기기를 선택하세요."
            )
            return
        }
        if (!hasBluetoothConnectPermission(ctx)) {
            _telemetry.value = _telemetry.value.copy(
                status = ObdConnectionStatus.ERROR,
                errorMessage = "블루투스 권한 허용 후 다시 시도하세요."
            )
            scheduleReconnectBackoff()
            return
        }

        disconnectInternal(clearTelemetry = !isAutoRetry, resetBackoff = !isAutoRetry)
        val adapter = getBluetoothAdapter(ctx)
        if (adapter == null || !adapter.isEnabled) {
            _telemetry.value = ObdTelemetryState(
                status = ObdConnectionStatus.ERROR,
                deviceName = name.ifBlank { normalizedAddress },
                deviceAddress = normalizedAddress,
                transportLabel = mode.name,
                lastUpdatedMillis = SystemClock.elapsedRealtime(),
                errorMessage = "기기의 블루투스가 꺼져 있습니다."
            )
            scheduleReconnectBackoff()
            return
        }
        stopScanInternal(adapter)

        val device = runCatching { adapter.getRemoteDevice(normalizedAddress) }.getOrNull()
        if (device == null) {
            _telemetry.value = _telemetry.value.copy(
                status = ObdConnectionStatus.ERROR,
                errorMessage = "유효하지 않은 블루투스 주소입니다."
            )
            scheduleReconnectBackoff()
            return
        }

        _telemetry.value = ObdTelemetryState(
            coolantTempC = null,
            status = ObdConnectionStatus.CONNECTING,
            deviceName = name.ifBlank { normalizedAddress },
            deviceAddress = normalizedAddress,
            transportLabel = mode.name,
            lastUpdatedMillis = SystemClock.elapsedRealtime(),
            errorMessage = null
        )

        val id = connectionId.get()
        when (mode) {
            ObdConnectionMode.BLE_GATT -> connectBleGatt(ctx, device, fallbackToSpp = false, id = id)
            ObdConnectionMode.AUTO_BLE_THEN_SPP -> connectBleGatt(ctx, device, fallbackToSpp = true, id = id)
            ObdConnectionMode.CLASSIC_SPP -> connectClassicSpp(device, id)
            ObdConnectionMode.SIMULATION -> Unit
        }
    }

    fun simulateCoolant(tempC: Int?) {
        testCoolantTemp.value = tempC
    }

    @Synchronized
    internal fun requestDiagnosis(clearResult: ObdDiagnosticState.Result? = null) {
        if (pendingDiagnosis != null) return
        // A clear confirmation is valid only for the scan that opened the dialog.
        if (clearResult != null && (_diagnosis.value !== clearResult || clearResult.codes.isEmpty())) return
        if (!_telemetry.value.supportsDiagnosis || cachedConfig?.obdMode == ObdConnectionMode.SIMULATION) {
            _diagnosis.value = ObdDiagnosticState.Message("차량 OBD에 연결한 뒤 다시 조회하세요.")
            return
        }
        pendingDiagnosis = DiagnosticRequest(connectionId.get(), clearResult)
        _diagnosis.value = if (clearResult == null) ObdDiagnosticState.Reading else ObdDiagnosticState.Clearing
    }

    // The active polling loop owns the adapter command stream for both transports.
    private suspend fun runPendingDiagnosis(id: Long, send: suspend (String) -> String?) {
        val request = synchronized(this) { pendingDiagnosis?.takeIf { it.connection == id } } ?: return
        val sendIfCurrent: suspend (String) -> String? = { command ->
            currentCoroutineContext().ensureActive()
            val current = synchronized(this) {
                connectionId.get() == id && pendingDiagnosis === request &&
                    _telemetry.value.supportsDiagnosis && cachedConfig?.obdMode != ObdConnectionMode.SIMULATION
            }
            if (current) send(command) else null
        }
        val result = if (request.clearResult == null) {
            Elm327Diagnostics.read(sendIfCurrent)
        } else {
            Elm327Diagnostics.clear(request.clearResult.usesCan, sendIfCurrent)
        }
        synchronized(this) {
            if (connectionId.get() != id || pendingDiagnosis !== request) return
            pendingDiagnosis = null
            _diagnosis.value = result
        }
    }

    private fun resetDiagnosis() {
        val wasClearing = pendingDiagnosis?.clearResult != null
        pendingDiagnosis = null
        _diagnosis.value = if (wasClearing) {
            ObdDiagnosticState.Message("소거 결과를 확인하지 못했습니다. 다시 연결한 뒤 고장코드를 조회하세요.")
        } else {
            ObdDiagnosticState.Idle
        }
    }

    @Synchronized
    fun disconnect() {
        btRecoveryJob?.cancel()
        btRecoveryJob = null
        disconnectInternal(clearTelemetry = true, resetBackoff = true)
    }

    @Synchronized
    private fun disconnectInternal(
        clearTelemetry: Boolean,
        resetBackoff: Boolean
    ) {
        connectionId.incrementAndGet()
        if (clearTelemetry) testCoolantTemp.value = null
        if (resetBackoff) {
            reconnectAttempt = 0
            nextReconnectAtMillis = 0L
        }
        pollJob?.cancel()
        pollJob = null
        val adapter = appContext?.let { getBluetoothAdapter(it) }
        if (adapter != null) stopScanInternal(adapter)
        closeTransportResources()
        if (clearTelemetry) {
            _telemetry.value = ObdTelemetryState()
        }
    }

    private fun scheduleReconnectBackoff(now: Long = SystemClock.elapsedRealtime()) {
        val backoff = computeReconnectBackoffMillis(reconnectAttempt)
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(10)
        nextReconnectAtMillis = now + backoff
    }

    @SuppressLint("MissingPermission")
    private fun connectBleGatt(context: Context, device: BluetoothDevice, fallbackToSpp: Boolean, id: Long) {
        gattReady = false
        uartChannel = null
        synchronized(bleResponseBuffer) { bleResponseBuffer.clear() }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (connectionId.get() != id) return
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTING) return
                if (status == BluetoothGatt.GATT_SUCCESS &&
                    newState == BluetoothProfile.STATE_CONNECTED &&
                    runCatching { g.discoverServices() }.getOrDefault(false)
                ) return

                val canFallback = fallbackToSpp && _telemetry.value.status == ObdConnectionStatus.CONNECTING
                failBle(device, id, canFallback, "DUDU OBD BLE 연결이 끊겼습니다 ($status).")
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (connectionId.get() != id) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failBle(device, id, fallbackToSpp, "BLE GATT 서비스 검색 실패 ($status)")
                    return
                }
                val channel = BleUartProfileResolver.resolve(g.services)
                val notifEnabled = channel != null && runCatching {
                    g.setCharacteristicNotification(channel.notifyCharacteristic, true)
                }.getOrDefault(false)
                if (channel == null || !notifEnabled) {
                    failBle(device, id, fallbackToSpp, "호환되는 BLE OBD 알림 채널을 열 수 없습니다.")
                    return
                }
                synchronized(this@ObdCoolantManager) {
                    if (connectionId.get() != id) return
                    uartChannel = channel
                }
                val cccd = channel.notifyCharacteristic.getDescriptor(BleUartProfileResolver.CCCD_UUID)
                if (cccd == null) {
                    startBlePollingLoop(device, id, fallbackToSpp)
                    return
                }

                val notifyProps = channel.notifyCharacteristic.properties
                val cccdValue = if ((notifyProps and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                }
                @Suppress("DEPRECATION")
                cccd.value = cccdValue
                @Suppress("DEPRECATION")
                val writing = runCatching { g.writeDescriptor(cccd) }.getOrDefault(false)
                if (!writing) failBle(device, id, fallbackToSpp, "BLE OBD 알림 설정을 시작하지 못했습니다.")
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                if (connectionId.get() != id || descriptor.uuid != BleUartProfileResolver.CCCD_UUID) return
                if (status == BluetoothGatt.GATT_SUCCESS) startBlePollingLoop(device, id, fallbackToSpp)
                else failBle(device, id, fallbackToSpp, "BLE OBD 알림 설정 실패 ($status)")
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (connectionId.get() == id) {
                    bleLastWriteStatus = status
                    bleWriteSeq.incrementAndGet()
                }
            }

            @Deprecated("Deprecated in Android 13; required for Android 10 FYT 7862S")
            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                appendBleChunk(id, bytes)
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                appendBleChunk(id, value)
            }
        }

        gatt = runCatching { device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        if (gatt == null) {
            failBle(device, id, fallbackToSpp, "BLE OBD 연결을 시작하지 못했습니다.")
            return
        }
        bleTimeoutJob?.cancel()
        bleTimeoutJob = scope.launch {
            delay(BLE_HANDSHAKE_TIMEOUT_MILLIS)
            if (connectionId.get() == id && !gattReady) {
                failBle(device, id, fallbackToSpp, "BLE OBD 연결 응답 시간이 초과되었습니다.")
            }
        }
    }

    @Synchronized
    private fun failBle(device: BluetoothDevice, id: Long, fallbackToSpp: Boolean, message: String) {
        if (connectionId.get() != id) return
        bleTimeoutJob?.cancel()
        bleTimeoutJob = null
        val nextId = connectionId.incrementAndGet()
        pollJob?.cancel()
        pollJob = null
        closeTransportResources()
        if (fallbackToSpp) {
            connectClassicSpp(device, nextId)
        } else {
            updateConnectionError(nextId, message)
            scheduleReconnectBackoff()
        }
    }

    @Synchronized
    private fun updateConnectionError(id: Long, message: String) {
        if (connectionId.get() != id) return
        trip.interrupt()
        if (pendingDiagnosis != null || _diagnosis.value is ObdDiagnosticState.Result) resetDiagnosis()
        _telemetry.update { state ->
            if (connectionId.get() != id) state else state.copy(
                coolantTempC = null,
                batteryVoltage = null,
                status = ObdConnectionStatus.ERROR,
                errorMessage = message
            )
        }
    }

    private fun appendBleChunk(id: Long, bytes: ByteArray) {
        synchronized(bleResponseBuffer) {
            if (connectionId.get() != id) return
            val text = String(bytes, StandardCharsets.US_ASCII)
            val room = MAX_RESPONSE_CHARS - bleResponseBuffer.length
            if (room > 0) {
                bleResponseBuffer.append(if (text.length <= room) text else text.substring(0, room))
            }
            if (text.contains(">")) {
                blePromptSeq.incrementAndGet()
            }
        }
    }

    /** Keep the adapter single-threaded. Diagnostics have priority over optional trip PIDs. */
    private suspend fun pollExtras(
        id: Long,
        reader: FuelTripPoller,
        promptReady: Boolean,
        send: suspend (String, Long) -> String?
    ) {
        val cfg: CockpitConfig
        val ticket: Long?
        synchronized(this) {
            if (connectionId.get() != id || !trip.awake) return
            cfg = cachedConfig ?: return
            ticket = if (pendingDiagnosis != null) {
                trip.interrupt()
                null
            } else trip.ticket() ?: return
        }
        if (ticket == null) {
            runPendingDiagnosis(id) { send(it, DIAGNOSTIC_COMMAND_TIMEOUT_MILLIS) }
            return
        }
        if (!promptReady || cfg.obdMode == ObdConnectionMode.SIMULATION) {
            trip.record(ticket, 0L, TripReading.Pause.INCOMPLETE)
            return
        }
        val start = SystemClock.elapsedRealtime()
        val reading = reader.read(start, cfg.gasolineEstimate, cfg.engineCc) { command ->
            currentCoroutineContext().ensureActive()
            val remaining = TRIP_SAMPLE_TIMEOUT_MILLIS - (SystemClock.elapsedRealtime() - start)
            if (connectionId.get() != id || trip.ticket() != ticket || remaining <= 0L) null
            else send(command, minOf(TRIP_QUERY_TIMEOUT_MILLIS, remaining))
        }
        val end = SystemClock.elapsedRealtime()
        if (connectionId.get() != id) return
        val fresh = reader.withinBudget(start, end, TRIP_SAMPLE_TIMEOUT_MILLIS)
        val speedFix = if (fresh && cfg.gpsDistanceAssist && reading is TripReading.Running &&
            reading.speedKph in GpsMatcher.SPEED_RANGE && !trip.state.value.totals.hasDashboardDistance
        ) lastGpsSpeed() else null
        trip.record(ticket, reader.sampledAt, if (fresh) reading else TripReading.Pause.INCOMPLETE,
            speedFix, reader.signals)
    }

    // Reuse a navigation fix if available. Never start GPS, request permission or retain coordinates.
    private fun lastGpsSpeed(): GpsSpeed? {
        val ctx = appContext ?: return null
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return runCatching {
            val fix = ctx.getSystemService(LocationManager::class.java)
                ?.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return null
            if (!fix.hasSpeed() || !fix.hasSpeedAccuracy() || !fix.hasAccuracy()) return null
            GpsSpeed(fix.elapsedRealtimeNanos / 1_000_000L, fix.speed * 3.6, fix.accuracy.toDouble(),
                fix.speedAccuracyMetersPerSecond.toDouble())
        }.getOrNull()
    }

    private fun cycleDelay(start: Long, reader: FuelTripPoller, coolantMisses: Int): Long {
        val running = trip.state.value.reading as? TripReading.Running
        val fast = running != null && running.speedKph > 0 && !reader.promptLost && coolantMisses == 0
        return FuelTripPoller.nextDelay(SystemClock.elapsedRealtime() - start, fast)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun startBlePollingLoop(device: BluetoothDevice, id: Long, fallbackToSpp: Boolean) {
        if (connectionId.get() != id || gattReady) return
        bleTimeoutJob?.cancel()
        bleTimeoutJob = null
        gattReady = true
        pollJob?.cancel()
        pollJob = scope.launch {
            pollLoopConnectionId = id
            pollLoopHeartbeatMillis = SystemClock.elapsedRealtime()
            var receivedAnyResponse = false
            try {
                initElm327OverBle(id)
                markConnected(device, id, "BLE GATT")
                var consecutiveMisses = 0
                var consecutiveSilentCycles = 0
                var consecutiveWriteFailures = 0
                var needsProtocolSearch = true
                val tripReader = FuelTripPoller(SystemClock::elapsedRealtime)
                while (isActive && gattReady && connectionId.get() == id) {
                    val cycleStart = SystemClock.elapsedRealtime()
                    pollLoopHeartbeatMillis = cycleStart
                    if (!trip.awake) {
                        delay(POLL_INTERVAL_MILLIS)
                        continue
                    }
                    val cmdTimeout = if (needsProtocolSearch) FIRST_PID_TIMEOUT_MILLIS else AT_COMMAND_TIMEOUT_MILLIS
                    val coolantRaw = sendBleCommand(id, "0105\r", cmdTimeout)
                    val coolantHasPrompt = coolantRaw?.contains('>') == true
                    if (coolantHasPrompt) receivedAnyResponse = true
                    if (coolantRaw == null) {
                        consecutiveWriteFailures++
                        if (consecutiveWriteFailures >= 2) {
                            failBle(device, id, fallbackToSpp && !receivedAnyResponse, "BLE OBD 연결이 끊겼습니다.")
                            return@launch
                        }
                    } else {
                        consecutiveWriteFailures = 0
                    }
                    val tempC = coolantRaw?.let(Elm327Parser::parseCoolantTempCelsius)
                    // Read the voltage every cycle so it has its own freshness
                    // window. If 0105 timed out without '>', avoid sending ATRV
                    // mid-search and let the adapter return to prompt first.
                    val atrvRaw = if (coolantHasPrompt) sendBleCommand(id, "ATRV\r") else null
                    if (atrvRaw?.contains('>') == true) receivedAnyResponse = true
                    val voltage = atrvRaw?.let(Elm327Parser::parseBatteryVoltage)
                    if (tempC != null) {
                        consecutiveMisses = 0
                        consecutiveSilentCycles = 0
                        needsProtocolSearch = false
                        publishCoolant(id, tempC, voltage, voltageQueried = atrvRaw != null)
                    } else {
                        if (voltage != null) {
                            publishVoltage(id, voltage)
                            consecutiveSilentCycles = 0
                        } else {
                            consecutiveSilentCycles++
                        }
                        consecutiveMisses++
                        if (consecutiveMisses == 2) {
                            sendBleCommand(id, "ATPC\r")
                            delay(150L)
                            initElm327OverBle(id)
                            needsProtocolSearch = true
                        } else if (consecutiveMisses >= 3) {
                            // The vehicle never answers 0105, so stop paying the
                            // long first-PID timeout on every cycle while still
                            // keeping ATRV voltage live.
                            needsProtocolSearch = false
                        }
                        if (consecutiveMisses >= MAX_CONSECUTIVE_MISSES &&
                            consecutiveSilentCycles >= SILENT_ADAPTER_FAIL_CYCLES
                        ) {
                            // Only a silent adapter is a connection failure.
                            // While ATRV still answers, keep the link and the
                            // live voltage and keep retrying the coolant PID.
                            failBle(device, id, fallbackToSpp && !receivedAnyResponse, "수온 응답을 받지 못했습니다.")
                            return@launch
                        }
                    }
                    pollExtras(id, tripReader, atrvRaw?.contains('>') == true && consecutiveMisses != 2) { cmd, timeout ->
                        sendBleCommand(id, cmd, timeout)
                    }
                    delay(cycleDelay(cycleStart, tripReader, consecutiveMisses))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failBle(device, id, fallbackToSpp && !receivedAnyResponse, "BLE OBD 통신 실패: ${error.message ?: "응답 없음"}")
            } finally {
                if (pollLoopConnectionId == id) {
                    pollLoopConnectionId = -1L
                    pollLoopHeartbeatMillis = 0L
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun markConnected(device: BluetoothDevice, id: Long, transport: String) {
        val name = runCatching { device.name }.getOrNull()
        val now = SystemClock.elapsedRealtime()
        _telemetry.update { state ->
            if (connectionId.get() != id) state else state.copy(
                status = ObdConnectionStatus.CONNECTED,
                deviceName = name ?: state.deviceName,
                transportLabel = transport,
                lastUpdatedMillis = now,
                errorMessage = null
            )
        }
    }

    private fun publishCoolant(id: Long, tempC: Int, voltage: Double?, voltageQueried: Boolean) {
        reconnectAttempt = 0
        nextReconnectAtMillis = 0L
        val now = SystemClock.elapsedRealtime()
        _telemetry.update { state ->
            if (connectionId.get() != id) state else state.withLiveReadings(tempC, voltage, voltageQueried, now)
        }
    }

    private fun publishVoltage(id: Long, voltage: Double) {
        reconnectAttempt = 0
        nextReconnectAtMillis = 0L
        val now = SystemClock.elapsedRealtime()
        _telemetry.update { state ->
            if (connectionId.get() != id) state else state.withLiveVoltage(voltage, now)
        }
    }

    private fun isPollLoopActive(): Boolean {
        if (pollLoopConnectionId < 0L || pollLoopConnectionId != connectionId.get()) return false
        return SystemClock.elapsedRealtime() - pollLoopHeartbeatMillis < POLL_LOOP_STALL_MILLIS
    }

    private suspend fun initElm327OverBle(id: Long) {
        sendBleCommand(id, "ATZ\r", ATZ_COMMAND_TIMEOUT_MILLIS)
        delay(ATZ_SETTLE_DELAY_MILLIS)
        val initCommands = listOf("ATE0\r", "ATL0\r", "ATH0\r", "ATSP0\r")
        for (cmd in initCommands) {
            sendBleCommand(id, cmd, AT_COMMAND_TIMEOUT_MILLIS)
            delay(150L)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun sendBleCommand(
        id: Long,
        command: String,
        timeoutMillis: Long = AT_COMMAND_TIMEOUT_MILLIS
    ): String? {
        val (g, channel) = synchronized(this) {
            if (connectionId.get() != id || !trip.awake) return null
            (gatt ?: return null) to (uartChannel ?: return null)
        }
        val beforePrompt = synchronized(bleResponseBuffer) {
            if (connectionId.get() != id) return null
            bleResponseBuffer.clear()
            blePromptSeq.get()
        }
        val payload = command.toByteArray(StandardCharsets.US_ASCII)
        val writeChar = channel.writeCharacteristic
        writeChar.writeType = if (
            (writeChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) == 0 &&
            (writeChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        ) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        @Suppress("DEPRECATION")
        writeChar.value = payload
        val beforeWriteSeq = bleWriteSeq.get()
        bleLastWriteStatus = BluetoothGatt.GATT_SUCCESS
        @Suppress("DEPRECATION")
        val writing = g.writeCharacteristic(writeChar)
        if (!writing) return null

        val start = SystemClock.elapsedRealtime()
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val promptReceived = blePromptSeq.get() != beforePrompt
            if (promptReceived) break
            if (bleWriteSeq.get() != beforeWriteSeq &&
                bleLastWriteStatus != BluetoothGatt.GATT_SUCCESS
            ) {
                return null
            }
            val isSearching = synchronized(bleResponseBuffer) {
                bleResponseBuffer.contains("SEARCHING", ignoreCase = true)
            }
            val effectiveTimeout = if (isSearching) maxOf(timeoutMillis, SEARCHING_COMMAND_TIMEOUT_MILLIS) else timeoutMillis
            if (now - start >= effectiveTimeout) break
            delay(40L)
        }
        // Android's BluetoothGatt keeps mDeviceBusy set until onCharacteristicWrite
        // fires for both default and write-no-response characteristics, so a prompt
        // alone is not enough before the next command is written.
        val settleStart = SystemClock.elapsedRealtime()
        while (bleWriteSeq.get() == beforeWriteSeq &&
            SystemClock.elapsedRealtime() - settleStart < BLE_WRITE_SETTLE_TIMEOUT_MILLIS
        ) {
            delay(20L)
        }
        if (bleWriteSeq.get() != beforeWriteSeq && bleLastWriteStatus != BluetoothGatt.GATT_SUCCESS) {
            return null
        }
        return synchronized(bleResponseBuffer) {
            if (connectionId.get() == id) bleResponseBuffer.toString() else null
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun connectClassicSpp(device: BluetoothDevice, id: Long) {
        if (connectionId.get() != id) return
        _telemetry.update { state ->
            if (connectionId.get() != id) state else state.copy(
                status = ObdConnectionStatus.CONNECTING,
                transportLabel = "RFCOMM SPP",
                lastUpdatedMillis = SystemClock.elapsedRealtime(),
                errorMessage = null
            )
        }
        pollJob?.cancel()
        pollJob = scope.launch {
            var socket: BluetoothSocket? = null
            try {
                val connectedSocket = try {
                    openSppSocket(device.createInsecureRfcommSocketToServiceRecord(BleUartProfileResolver.SPP_UUID), id)
                } catch (_: IOException) {
                    openSppSocket(device.createRfcommSocketToServiceRecord(BleUartProfileResolver.SPP_UUID), id)
                }
                socket = connectedSocket
                // Mark polling active only after the socket is connected. The
                // connect() call itself can block past the 12 s CONNECTING
                // timeout, and the watchdog must still be able to retry then.
                pollLoopConnectionId = id
                pollLoopHeartbeatMillis = SystemClock.elapsedRealtime()
                val outStream = connectedSocket.outputStream
                val inStream = connectedSocket.inputStream

                suspend fun sendSpp(cmd: String, timeoutMillis: Long = AT_COMMAND_TIMEOUT_MILLIS): String {
                    // Drain stale bytes before the new command, but never spin
                    // forever on an adapter that streams without a '>' prompt.
                    var drained = 0
                    val drainDeadline = SystemClock.elapsedRealtime() + SPP_DRAIN_TIMEOUT_MILLIS
                    while (inStream.available() > 0 &&
                        drained < SPP_DRAIN_MAX_BYTES &&
                        SystemClock.elapsedRealtime() < drainDeadline
                    ) {
                        if (inStream.read() < 0) break
                        drained++
                    }
                    if (connectionId.get() != id || !trip.awake) return ""
                    outStream.write(cmd.toByteArray(StandardCharsets.US_ASCII))
                    outStream.flush()
                    val buf = StringBuilder()
                    var sawSearching = false
                    val readStart = SystemClock.elapsedRealtime()
                    while (isActive) {
                        val effectiveTimeout = if (sawSearching) {
                            maxOf(timeoutMillis, SEARCHING_COMMAND_TIMEOUT_MILLIS)
                        } else {
                            timeoutMillis
                        }
                        // Check the timeout on every iteration. An adapter that
                        // keeps streaming bytes without the '>' terminator
                        // would otherwise spin here forever and block recovery.
                        if (SystemClock.elapsedRealtime() - readStart >= effectiveTimeout) break
                        if (inStream.available() > 0) {
                            val b = inStream.read()
                            if (b < 0) break
                            val ch = b.toChar()
                            if (buf.length < MAX_RESPONSE_CHARS) buf.append(ch)
                            // Rescanning the whole buffer on every byte is
                            // quadratic; only check at line/packet boundaries.
                            if (!sawSearching &&
                                (ch == '\r' || ch == '\n' || ch == '.' || buf.length % 16 == 0)
                            ) {
                                sawSearching = buf.contains("SEARCHING", ignoreCase = true)
                            }
                            if (ch == '>') break
                        } else {
                            delay(25L)
                        }
                    }
                    return buf.toString()
                }

                suspend fun initSppElm() {
                    sendSpp("ATZ\r", ATZ_COMMAND_TIMEOUT_MILLIS)
                    delay(ATZ_SETTLE_DELAY_MILLIS)
                    for (cmd in listOf("ATE0\r", "ATL0\r", "ATH0\r", "ATSP0\r")) {
                        sendSpp(cmd, AT_COMMAND_TIMEOUT_MILLIS)
                        delay(150L)
                    }
                }

                initSppElm()
                markConnected(device, id, "RFCOMM SPP")
                var consecutiveMisses = 0
                var consecutiveSilentCycles = 0
                var needsProtocolSearch = true
                val tripReader = FuelTripPoller(SystemClock::elapsedRealtime)
                while (isActive && connectedSocket.isConnected && connectionId.get() == id) {
                    val cycleStart = SystemClock.elapsedRealtime()
                    pollLoopHeartbeatMillis = cycleStart
                    if (!trip.awake) {
                        delay(POLL_INTERVAL_MILLIS)
                        continue
                    }
                    val cmdTimeout = if (needsProtocolSearch) FIRST_PID_TIMEOUT_MILLIS else AT_COMMAND_TIMEOUT_MILLIS
                    val coolantRaw = sendSpp("0105\r", cmdTimeout)
                    val coolantHasPrompt = coolantRaw.contains('>')
                    val tempC = Elm327Parser.parseCoolantTempCelsius(coolantRaw)
                    // Voltage is read every cycle with its own freshness; if 0105
                    // timed out without '>', skip ATRV so we don't abort/desync ELM327.
                    val atrvRaw = if (coolantHasPrompt) sendSpp("ATRV\r") else null
                    val voltage = atrvRaw?.let(Elm327Parser::parseBatteryVoltage)
                    if (tempC != null) {
                        consecutiveMisses = 0
                        consecutiveSilentCycles = 0
                        needsProtocolSearch = false
                        publishCoolant(id, tempC, voltage, voltageQueried = coolantHasPrompt)
                    } else {
                        if (voltage != null) {
                            publishVoltage(id, voltage)
                            consecutiveSilentCycles = 0
                        } else {
                            consecutiveSilentCycles++
                        }
                        consecutiveMisses++
                        if (consecutiveMisses == 2) {
                            sendSpp("ATPC\r")
                            delay(150L)
                            initSppElm()
                            needsProtocolSearch = true
                        } else if (consecutiveMisses >= 3) {
                            // The vehicle never answers 0105, so stop paying the
                            // long first-PID timeout on every cycle while still
                            // keeping ATRV voltage live.
                            needsProtocolSearch = false
                        }
                        if (consecutiveMisses >= MAX_CONSECUTIVE_MISSES &&
                            consecutiveSilentCycles >= SILENT_ADAPTER_FAIL_CYCLES
                        ) {
                            // The adapter answered ATRV: keep the link and the
                            // voltage. Only a silent adapter fails.
                            synchronized(this@ObdCoolantManager) {
                                if (connectionId.get() == id) {
                                    updateConnectionError(id, "수온 응답을 받지 못했습니다.")
                                    scheduleReconnectBackoff()
                                }
                            }
                            return@launch
                        }
                    }
                    pollExtras(id, tripReader, atrvRaw?.contains('>') == true && consecutiveMisses != 2) { cmd, timeout ->
                        sendSpp(cmd, timeout)
                    }
                    delay(cycleDelay(cycleStart, tripReader, consecutiveMisses))
                }
                if (isActive) {
                    synchronized(this@ObdCoolantManager) {
                        if (connectionId.get() == id) {
                            updateConnectionError(id, "클래식 OBD 연결이 끊겼습니다.")
                            scheduleReconnectBackoff()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                synchronized(this@ObdCoolantManager) {
                    if (connectionId.get() == id) {
                        updateConnectionError(id, "OBD 연결 실패: ${error.message ?: "응답 없음"}")
                        scheduleReconnectBackoff()
                    }
                }
            } finally {
                if (pollLoopConnectionId == id) {
                    pollLoopConnectionId = -1L
                    pollLoopHeartbeatMillis = 0L
                }
                socket?.let(::releaseSppSocket)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSppSocket(socket: BluetoothSocket, id: Long): BluetoothSocket {
        try {
            synchronized(this) {
                if (connectionId.get() != id) throw CancellationException()
                sppSocket = socket
            }
            socket.connect()
            return socket
        } catch (error: Exception) {
            releaseSppSocket(socket)
            throw error
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun releaseSppSocket(socket: BluetoothSocket) {
        if (sppSocket === socket) sppSocket = null
        runCatching { socket.close() }
    }

    @SuppressLint("MissingPermission")
    private fun closeTransportResources() {
        trip.interrupt()
        bleTimeoutJob?.cancel()
        bleTimeoutJob = null
        resetDiagnosis()
        gattReady = false
        uartChannel = null
        val currentGatt = gatt
        gatt = null
        runCatching { currentGatt?.disconnect() }
        runCatching { currentGatt?.close() }
        runCatching { sppSocket?.close() }
        sppSocket = null
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun stopScanInternal(adapter: BluetoothAdapter) {
        val cb = activeScanCallback
        if (cb != null) {
            runCatching { adapter.bluetoothLeScanner?.stopScan(cb) }
            activeScanCallback = null
        }
        _isScanning.value = false
        scanJob?.cancel()
        scanJob = null
    }

    private fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }
}
