package com.example.bleheartratebridge.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.bleheartratebridge.BleHeartRateApp
import com.example.bleheartratebridge.MainActivity
import com.example.bleheartratebridge.R
import com.example.bleheartratebridge.data.BleConstants
import com.example.bleheartratebridge.data.BleDataEvent
import com.example.bleheartratebridge.data.BleHeartRateManager
import com.example.bleheartratebridge.data.BridgeRuntimeState
import com.example.bleheartratebridge.data.ConnectionState
import com.example.bleheartratebridge.data.DailySyncBaseline
import com.example.bleheartratebridge.data.HealthConnectRepository
import com.example.bleheartratebridge.data.HexMonitorEntry
import com.example.bleheartratebridge.data.Kw19bProtocol
import com.example.bleheartratebridge.data.UserPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * ForegroundService para el KW19-B:
 * 1. Mantiene la conexión BLE (servicio 0xFEEA + batería 0x180F/0x2A19).
 * 2. Ejecuta un temporizador por intervalo (1 a 60 min) incluso con la pantalla apagada
 *    usando [AlarmManager.setAndAllowWhileIdle] + un [PowerManager.WakeLock] parcial breve.
 * 3. Sincroniza inmediatamente signos vitales (FC, SpO₂, PA) y deltas de actividad diaria
 *    (pasos, distancia, calorías) en Health Connect usando `Metadata.autoRecorded`.
 * 4. Envía la secuencia de comandos de historial y sueño a 0xFEE2 con 150 ms de separación.
 */
class HeartRateSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var bleManager: BleHeartRateManager
    private lateinit var healthConnectRepository: HealthConnectRepository
    private lateinit var userPreferences: UserPreferences
    private lateinit var alarmManager: AlarmManager
    private lateinit var notificationManager: NotificationManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var measurementJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    private var pendingHrDeferred: CompletableDeferred<BleDataEvent.HeartRate>? = null
    private var pendingSpo2BpDeferred: CompletableDeferred<BleDataEvent.OxygenAndBloodPressure>? = null

    private var intervalMinutes: Int = 5
    private var targetAddress: String? = Kw19bProtocol.DEFAULT_DEVICE_MAC
    private var targetName: String? = Kw19bProtocol.DEFAULT_DEVICE_NAME
    private var targetServiceUuid: UUID = Kw19bProtocol.SERVICE_FEEA_UUID
    private var targetCharacteristicUuid: UUID = Kw19bProtocol.CHAR_FEE3_VITALS_UUID

    private var awaitingSync: Boolean = false
    private var lastSyncedHrInstant: Instant? = null
    private var latestHrEvent: BleDataEvent.HeartRate? = null
    private var serviceStartedForeground = false
    private var stoppingByUser = false

    override fun onCreate() {
        super.onCreate()
        val app = application as BleHeartRateApp
        healthConnectRepository = app.healthConnectRepository
        userPreferences = app.userPreferences
        bleManager = BleHeartRateManager(this)
        alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "BleHeartRateBridge::SyncWakeLock"
        ).apply {
            setReferenceCounted(false)
        }

        observeBleFlows()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()

        when (intent?.action) {
            ACTION_START_AND_CONNECT -> {
                stoppingByUser = false
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                val name = intent.getStringExtra(EXTRA_DEVICE_NAME)
                val serviceUuidRaw = intent.getStringExtra(EXTRA_SERVICE_UUID)
                val characteristicUuidRaw = intent.getStringExtra(EXTRA_CHARACTERISTIC_UUID)
                val intervalExtra = intent.getIntExtra(EXTRA_INTERVAL_MINUTES, -1)

                serviceScope.launch {
                    val saved = userPreferences.getConfig()
                    intervalMinutes = if (intervalExtra in 1..60) intervalExtra else saved.intervalMinutes
                    targetAddress = address ?: saved.lastDeviceAddress ?: Kw19bProtocol.DEFAULT_DEVICE_MAC
                    targetName = name ?: saved.lastDeviceName ?: Kw19bProtocol.DEFAULT_DEVICE_NAME
                    targetServiceUuid = BleConstants.parseUuidOrNull(serviceUuidRaw ?: saved.serviceUuid)
                        ?: Kw19bProtocol.SERVICE_FEEA_UUID
                    targetCharacteristicUuid =
                        BleConstants.parseUuidOrNull(characteristicUuidRaw ?: saved.characteristicUuid)
                            ?: Kw19bProtocol.CHAR_FEE3_VITALS_UUID

                    _runtimeState.update {
                        it.copy(
                            isServiceRunning = true,
                            intervalMinutes = intervalMinutes,
                            connectedDeviceAddress = targetAddress,
                            connectedDeviceName = targetName,
                            activeServiceUuid = targetServiceUuid.toString(),
                            activeCharacteristicUuid = targetCharacteristicUuid.toString(),
                            errorMessage = null
                        )
                    }

                    awaitingSync = true
                    if (!targetAddress.isNullOrBlank()) {
                        reconnectAttempts = 0
                        connectToTarget()
                        scheduleNextTick()
                    }
                    updateNotification()
                }
            }

            ACTION_UPDATE_INTERVAL -> {
                val updated = intent.getIntExtra(EXTRA_INTERVAL_MINUTES, intervalMinutes).coerceIn(1, 60)
                intervalMinutes = updated
                _runtimeState.update {
                    it.copy(
                        intervalMinutes = updated,
                        statusMessage = "Intervalo actualizado a $updated min."
                    )
                }
                scheduleNextTick()
                updateNotification()
            }

            ACTION_MEASURE_AND_SYNC_NOW -> {
                startSensorMeasurement(mode = MeasurementMode.FULL, isManual = true)
            }

            ACTION_MEASURE_HEART_RATE_ONLY -> {
                startSensorMeasurement(mode = MeasurementMode.HEART_RATE_ONLY, isManual = true)
            }

            ACTION_MEASURE_SPO2_BP_ONLY -> {
                startSensorMeasurement(mode = MeasurementMode.SPO2_BP_ONLY, isManual = true)
            }

            ACTION_REQUEST_HISTORY_AND_SLEEP -> {
                requestHistoryAndSleepSequence()
            }

            ACTION_SCHEDULED_SYNC_TICK -> {
                Log.i(TAG, "Tick programado recibido (intervalo=${intervalMinutes}m)")
                startSensorMeasurement(mode = MeasurementMode.FULL, isManual = false)
                scheduleNextTick()
            }

            ACTION_DISCONNECT_AND_STOP -> {
                stoppingByUser = true
                cancelScheduledTick()
                reconnectJob?.cancel()
                measurementJob?.cancel()
                pendingHrDeferred?.cancel()
                pendingSpo2BpDeferred?.cancel()
                bleManager.disconnect()
                releaseWakeLockSafely()
                _runtimeState.update {
                    it.copy(
                        isServiceRunning = false,
                        connectionState = ConnectionState.DISCONNECTED,
                        isMeasuringNow = false,
                        measuringLabel = null,
                        isRequestingHistory = false,
                        nextScheduledSyncTime = null,
                        statusMessage = "Monitoreo en segundo plano detenido."
                    )
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_STICKY
    }

    private fun ensureForeground() {
        val notification = buildNotification()
        if (!serviceStartedForeground) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }

            runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            }.onFailure { error ->
                Log.e(TAG, "Fallo startForeground con tipo=$fgsType", error)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                        )
                    }.onFailure {
                        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
                    }
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
            serviceStartedForeground = true
        } else {
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun observeBleFlows() {
        serviceScope.launch {
            bleManager.connectionState.collect { state ->
                _runtimeState.update {
                    it.copy(
                        connectionState = state,
                        connectedDeviceName = targetName,
                        connectedDeviceAddress = targetAddress
                    )
                }

                if (state == ConnectionState.CONNECTED) {
                    reconnectAttempts = 0
                    reconnectJob?.cancel()
                    _runtimeState.update {
                        it.copy(
                            statusMessage = "KW19-B conectado (0xFEE1/0xFEE3 activos).",
                            errorMessage = null
                        )
                    }
                } else if (state == ConnectionState.DISCONNECTED && !stoppingByUser && !targetAddress.isNullOrBlank()) {
                    scheduleReconnect()
                }
                updateNotification()
            }
        }

        serviceScope.launch {
            bleManager.errorEvents.collect { error ->
                _runtimeState.update { it.copy(errorMessage = error) }
                updateNotification()
            }
        }

        serviceScope.launch {
            bleManager.dataEvents.collect { event ->
                when (event) {
                    is BleDataEvent.RawHexPacket -> handleRawHexPacket(event)
                    is BleDataEvent.HeartRate -> handleHeartRateEvent(event)
                    is BleDataEvent.OxygenAndBloodPressure -> handleSpo2AndBpEvent(event)
                    is BleDataEvent.Activity -> handleActivityEvent(event)
                    is BleDataEvent.HistoryOrSleepPacket -> handleHistoryOrSleepPacket(event)
                    is BleDataEvent.BatteryLevel -> {
                        _runtimeState.update { it.copy(batteryPercent = event.percent) }
                        updateNotification()
                    }
                }
            }
        }
    }

    private fun handleRawHexPacket(event: BleDataEvent.RawHexPacket) {
        val entry = HexMonitorEntry(
            characteristicLabel = event.characteristicLabel,
            hex = event.hex,
            timestamp = event.timestamp,
            summary = event.summary
        )
        _runtimeState.update { current ->
            val updatedLog = (listOf(entry) + current.hexLog).take(MAX_HEX_LOG_ENTRIES)
            when (event.characteristicLabel) {
                "0xFEE1" -> current.copy(
                    lastFee1Hex = event.hex,
                    lastFee1Time = event.timestamp,
                    hexLog = updatedLog
                )
                "0xFEE3" -> current.copy(
                    lastFee3Hex = event.hex,
                    lastFee3Time = event.timestamp,
                    hexLog = updatedLog
                )
                else -> current.copy(hexLog = updatedLog)
            }
        }
    }

    private suspend fun handleHeartRateEvent(event: BleDataEvent.HeartRate) {
        latestHrEvent = event
        _runtimeState.update {
            it.copy(
                latestBpm = event.bpm,
                latestReadingTime = event.timestamp,
                errorMessage = null
            )
        }

        val intervalElapsed = lastSyncedHrInstant == null ||
            Duration.between(lastSyncedHrInstant, event.timestamp) >=
            Duration.ofMinutes(intervalMinutes.toLong())

        pendingHrDeferred?.complete(event)

        if (awaitingSync || intervalElapsed) {
            syncHeartRate(event)
        } else {
            updateNotification()
        }
    }

    private suspend fun handleSpo2AndBpEvent(event: BleDataEvent.OxygenAndBloodPressure) {
        _runtimeState.update { current ->
            current.copy(
                latestSpo2Percent = event.spo2Percent ?: current.latestSpo2Percent,
                latestSpo2Time = if (event.spo2Percent != null) event.timestamp else current.latestSpo2Time,
                latestSystolicMmHg = event.systolicMmHg ?: current.latestSystolicMmHg,
                latestDiastolicMmHg = event.diastolicMmHg ?: current.latestDiastolicMmHg,
                latestBpTime = if (event.systolicMmHg != null && event.diastolicMmHg != null) {
                    event.timestamp
                } else {
                    current.latestBpTime
                }
            )
        }

        val syncedParts = mutableListOf<String>()
        var lastError: String? = null

        event.spo2Percent?.let { spo2 ->
            healthConnectRepository.writeOxygenSaturation(
                spo2Percent = spo2,
                timestamp = event.timestamp,
                deviceName = event.deviceName ?: targetName
            ).onSuccess {
                syncedParts.add("SpO₂ $spo2%")
            }.onFailure { err ->
                lastError = err.localizedMessage
            }
        }

        if (event.systolicMmHg != null && event.diastolicMmHg != null) {
            healthConnectRepository.writeBloodPressure(
                systolicMmHg = event.systolicMmHg,
                diastolicMmHg = event.diastolicMmHg,
                timestamp = event.timestamp,
                deviceName = event.deviceName ?: targetName
            ).onSuccess {
                syncedParts.add("PA ${event.systolicMmHg}/${event.diastolicMmHg}")
            }.onFailure { err ->
                lastError = err.localizedMessage
            }
        }

        pendingSpo2BpDeferred?.complete(event)

        if (syncedParts.isNotEmpty()) {
            _runtimeState.update {
                it.copy(
                    lastSyncTime = event.timestamp,
                    statusMessage = "Sincronizado: ${syncedParts.joinToString(" · ")}",
                    errorMessage = lastError
                )
            }
        } else if (lastError != null) {
            _runtimeState.update { it.copy(errorMessage = "Error HC (0x69): $lastError") }
        }
        updateNotification()
    }

    private suspend fun handleActivityEvent(event: BleDataEvent.Activity) {
        val activity = event.activity
        _runtimeState.update {
            it.copy(
                latestSteps = activity.steps,
                latestDistanceMeters = activity.distanceMeters,
                latestCaloriesKcal = activity.caloriesKcal,
                latestActivityTime = event.timestamp
            )
        }

        val todayIso = LocalDate.now(ZoneId.systemDefault()).toString()
        val stored = userPreferences.getDailyBaseline()
        val baseline = if (stored.dateIso != todayIso || activity.steps < stored.steps) {
            // Cambio de día o reinicio del contador del reloj
            DailySyncBaseline(dateIso = todayIso, steps = 0, distanceMeters = 0, caloriesKcal = 0)
        } else {
            stored
        }

        val deltaSteps = (activity.steps - baseline.steps).coerceAtLeast(0)
        val deltaDistance = (activity.distanceMeters - baseline.distanceMeters).coerceAtLeast(0)
        val deltaCalories = (activity.caloriesKcal - baseline.caloriesKcal).coerceAtLeast(0)

        if (deltaSteps == 0 && deltaDistance == 0 && deltaCalories == 0) {
            return
        }

        healthConnectRepository.writeActivityDeltas(
            deltaSteps = deltaSteps,
            deltaDistanceMeters = deltaDistance,
            deltaCaloriesKcal = deltaCalories,
            endTime = event.timestamp,
            deviceName = event.deviceName ?: targetName
        ).onSuccess { syncedAt ->
            userPreferences.saveDailyBaseline(
                DailySyncBaseline(
                    dateIso = todayIso,
                    steps = maxOf(baseline.steps, activity.steps),
                    distanceMeters = maxOf(baseline.distanceMeters, activity.distanceMeters),
                    caloriesKcal = maxOf(baseline.caloriesKcal, activity.caloriesKcal)
                )
            )
            _runtimeState.update {
                it.copy(
                    lastSyncTime = syncedAt,
                    statusMessage = "Actividad sincronizada (+$deltaSteps pasos, +${deltaDistance}m, +${deltaCalories} kcal)"
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "Error sincronizando actividad 0xFEE1", err)
            _runtimeState.update {
                it.copy(errorMessage = "Error HC (actividad): ${err.localizedMessage}")
            }
        }
    }

    private fun handleHistoryOrSleepPacket(event: BleDataEvent.HistoryOrSleepPacket) {
        val cmdHex = "0x${event.commandId.toString(16).uppercase()}"
        _runtimeState.update { current ->
            val count = current.lastHistoryPacketCount + 1
            val label = if (event.hasNonZeroPayload) {
                "Respuesta $cmdHex con datos (#$count) · ver monitor hex"
            } else {
                "Paquete de estado $cmdHex ignorado para guardado (#$count)"
            }
            current.copy(
                lastHistoryPacketCount = count,
                sleepStatusText = label
            )
        }
    }

    private fun connectToTarget() {
        val address = targetAddress ?: return
        bleManager.connect(
            address = address,
            displayName = targetName,
            serviceUuid = targetServiceUuid,
            characteristicUuid = targetCharacteristicUuid
        )
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true || stoppingByUser) return
        val delayMs = when (reconnectAttempts) {
            0 -> 5_000L
            1 -> 15_000L
            else -> 30_000L
        }
        reconnectAttempts++
        reconnectJob = serviceScope.launch {
            _runtimeState.update {
                it.copy(
                    connectionState = ConnectionState.RECONNECTING,
                    statusMessage = "Reconectando con KW19-B en ${delayMs / 1000} s…"
                )
            }
            updateNotification()
            delay(delayMs)
            if (!stoppingByUser && !targetAddress.isNullOrBlank()) {
                connectToTarget()
            }
        }
    }

    private enum class MeasurementMode {
        FULL,
        HEART_RATE_ONLY,
        SPO2_BP_ONLY
    }

    /**
     * Enciende realmente los sensores del KW19-B mediante comandos en 0xFEE2:
     * - FC (0x6D): `6D 00` -> 150 ms -> `6D FF` -> espera `0x6D` (timeout 15 s) -> `6D 00`
     * - SpO₂ + PA (0x69): `69 00 00 00` -> 150 ms -> `69 FF FF FF` -> espera `0x69` (timeout 20 s) -> `69 00 00 00`
     */
    private fun startSensorMeasurement(mode: MeasurementMode, isManual: Boolean) {
        if (measurementJob?.isActive == true) {
            Log.i(TAG, "Ya hay una medición en curso, ignorando solicitud duplicada.")
            return
        }

        measurementJob = serviceScope.launch {
            if (!_runtimeState.value.isServiceRunning) {
                val saved = userPreferences.getConfig()
                intervalMinutes = saved.intervalMinutes
                targetAddress = saved.lastDeviceAddress ?: Kw19bProtocol.DEFAULT_DEVICE_MAC
                targetName = saved.lastDeviceName ?: Kw19bProtocol.DEFAULT_DEVICE_NAME
                targetServiceUuid = BleConstants.parseUuidOrNull(saved.serviceUuid)
                    ?: Kw19bProtocol.SERVICE_FEEA_UUID
                targetCharacteristicUuid = BleConstants.parseUuidOrNull(saved.characteristicUuid)
                    ?: Kw19bProtocol.CHAR_FEE3_VITALS_UUID
                _runtimeState.update {
                    it.copy(
                        isServiceRunning = true,
                        intervalMinutes = intervalMinutes,
                        connectedDeviceAddress = targetAddress,
                        connectedDeviceName = targetName
                    )
                }
                scheduleNextTick()
            }
            acquireWakeLock(timeoutMs = 50_000L)
            try {
                // Si el reloj no está conectado, intenta reconectar y espera hasta 8 s
                if (bleManager.connectionState.value != ConnectionState.CONNECTED) {
                    if (!targetAddress.isNullOrBlank()) {
                        _runtimeState.update {
                            it.copy(
                                isMeasuringNow = true,
                                measuringLabel = "Conectando con KW19-B…",
                                statusMessage = "Conectando con KW19-B para iniciar medición…"
                            )
                        }
                        updateNotification()
                        connectToTarget()
                        val connected = waitForConnected(timeoutMs = 8_000L)
                        if (!connected) {
                            _runtimeState.update {
                                it.copy(
                                    errorMessage = "No se pudo conectar al KW19-B para iniciar la medición."
                                )
                            }
                            return@launch
                        }
                    } else {
                        _runtimeState.update {
                            it.copy(errorMessage = "No hay reloj configurado.")
                        }
                        return@launch
                    }
                }

                // Refresca también actividad (0xFEE1) y batería (0x2A19)
                bleManager.requestActivityAndBatteryRefresh()

                var hrResult: BleDataEvent.HeartRate? = null
                var spo2BpResult: BleDataEvent.OxygenAndBloodPressure? = null

                // Paso 1: Frecuencia cardíaca (0x6D)
                if (mode == MeasurementMode.FULL || mode == MeasurementMode.HEART_RATE_ONLY) {
                    val hrDeferred = CompletableDeferred<BleDataEvent.HeartRate>()
                    pendingHrDeferred = hrDeferred
                    awaitingSync = true

                    _runtimeState.update {
                        it.copy(
                            isMeasuringNow = true,
                            measuringLabel = "Midiendo FC (0x6D)…",
                            statusMessage = if (isManual) {
                                "Encendiendo sensor de pulso (6D FF)… espera hasta 15 s"
                            } else {
                                "Medición programada de FC (6D FF)…"
                            },
                            errorMessage = null
                        )
                    }
                    updateNotification()

                    if (bleManager.hasFee2CommandChannel()) {
                        bleManager.startHeartRateMeasurement()
                    }

                    hrResult = withTimeoutOrNull(Kw19bProtocol.HR_MEASUREMENT_TIMEOUT_MS) {
                        hrDeferred.await()
                    }
                    pendingHrDeferred = null
                    awaitingSync = false

                    // Siempre apaga el sensor de FC al terminar o vencer timeout
                    if (bleManager.hasFee2CommandChannel()) {
                        bleManager.stopHeartRateMeasurement()
                    }
                }

                // Paso 2: SpO₂ + Presión arterial (0x69)
                if (mode == MeasurementMode.FULL || mode == MeasurementMode.SPO2_BP_ONLY) {
                    if (mode == MeasurementMode.FULL) {
                        delay(Kw19bProtocol.COMMAND_DELAY_MS)
                    }

                    val spo2Deferred = CompletableDeferred<BleDataEvent.OxygenAndBloodPressure>()
                    pendingSpo2BpDeferred = spo2Deferred

                    _runtimeState.update {
                        it.copy(
                            isMeasuringNow = true,
                            measuringLabel = "Midiendo SpO₂ / PA (0x69)…",
                            statusMessage = "Iniciando SpO₂ y presión arterial (69 FF FF FF)… espera hasta 20 s",
                            errorMessage = null
                        )
                    }
                    updateNotification()

                    if (bleManager.hasFee2CommandChannel()) {
                        bleManager.startSpo2AndBpMeasurement()
                    }

                    spo2BpResult = withTimeoutOrNull(Kw19bProtocol.SPO2_BP_MEASUREMENT_TIMEOUT_MS) {
                        spo2Deferred.await()
                    }
                    pendingSpo2BpDeferred = null

                    // Siempre apaga el sensor de SpO₂/PA al terminar o vencer timeout
                    if (bleManager.hasFee2CommandChannel()) {
                        bleManager.stopSpo2AndBpMeasurement()
                    }
                }

                // Resumen final claro para el usuario
                val summaryParts = buildList {
                    hrResult?.let { add("FC ${it.bpm} BPM") }
                    spo2BpResult?.spo2Percent?.let { add("SpO₂ $it%") }
                    if (spo2BpResult?.systolicMmHg != null && spo2BpResult.diastolicMmHg != null) {
                        add("PA ${spo2BpResult.systolicMmHg}/${spo2BpResult.diastolicMmHg} mmHg")
                    }
                }

                _runtimeState.update {
                    it.copy(
                        statusMessage = if (summaryParts.isNotEmpty()) {
                            "Medición completada y enviada a Health Connect: ${summaryParts.joinToString(" · ")}"
                        } else {
                            "Tiempo agotado sin nueva lectura del KW19-B. Verifica que esté ajustado en la muñeca."
                        }
                    )
                }
            } finally {
                pendingHrDeferred = null
                pendingSpo2BpDeferred = null
                awaitingSync = false
                _runtimeState.update {
                    it.copy(
                        isMeasuringNow = false,
                        measuringLabel = null
                    )
                }
                releaseWakeLockSafely()
                updateNotification()
            }
        }
    }

    private suspend fun waitForConnected(timeoutMs: Long): Boolean {
        val started = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - started < timeoutMs) {
            if (bleManager.connectionState.value == ConnectionState.CONNECTED) return true
            delay(250L)
        }
        return bleManager.connectionState.value == ConnectionState.CONNECTED
    }

    private fun requestHistoryAndSleepSequence() {
        serviceScope.launch {
            acquireWakeLock(timeoutMs = 15_000L)
            if (bleManager.connectionState.value != ConnectionState.CONNECTED && !targetAddress.isNullOrBlank()) {
                connectToTarget()
                _runtimeState.update {
                    it.copy(errorMessage = "Reconectando al KW19-B. Intenta pedir historial/sueño al conectar.")
                }
                releaseWakeLockSafely()
                return@launch
            }

            _runtimeState.update {
                it.copy(
                    isRequestingHistory = true,
                    statusMessage = "Enviando secuencia de 9 comandos a 0xFEE2 (150 ms)…"
                )
            }

            val sent = bleManager.sendCommandSequenceToFee2(
                commands = Kw19bProtocol.HISTORY_AND_SLEEP_COMMANDS,
                delayMs = Kw19bProtocol.COMMAND_DELAY_MS
            )

            _runtimeState.update {
                it.copy(
                    isRequestingHistory = false,
                    statusMessage = if (sent) {
                        "Secuencia de historial/sueño enviada a 0xFEE2. Revisa el monitor hexadecimal."
                    } else {
                        it.statusMessage
                    }
                )
            }
            releaseWakeLockSafely()
        }
    }

    private suspend fun syncHeartRate(event: BleDataEvent.HeartRate) {
        val result = healthConnectRepository.writeHeartRate(
            bpm = event.bpm,
            timestamp = event.timestamp,
            deviceName = event.deviceName ?: targetName
        )

        result.onSuccess { syncedAt ->
            lastSyncedHrInstant = syncedAt
            _runtimeState.update {
                it.copy(
                    lastSyncedBpm = event.bpm,
                    lastSyncTime = syncedAt,
                    statusMessage = "Sincronizado ${event.bpm} BPM a las ${formatTime(syncedAt)}",
                    errorMessage = null
                )
            }
        }.onFailure { error ->
            _runtimeState.update {
                it.copy(
                    errorMessage = "Error al escribir FC en Health Connect: ${error.localizedMessage}"
                )
            }
        }

        updateNotification()
    }

    private fun scheduleNextTick() {
        cancelScheduledTick()
        val intervalMs = intervalMinutes.coerceIn(1, 60) * 60_000L
        val triggerAtElapsed = SystemClock.elapsedRealtime() + intervalMs
        val nextWallTime = Instant.now().plusMillis(intervalMs)

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            triggerAtElapsed,
            buildScheduledTickPendingIntent()
        )

        _runtimeState.update {
            it.copy(nextScheduledSyncTime = nextWallTime)
        }
    }

    private fun cancelScheduledTick() {
        alarmManager.cancel(buildScheduledTickPendingIntent())
    }

    private fun buildScheduledTickPendingIntent(): PendingIntent {
        val intent = Intent(this, HeartRateSyncService::class.java).apply {
            action = ACTION_SCHEDULED_SYNC_TICK
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, TICK_REQUEST_CODE, intent, flags)
        } else {
            PendingIntent.getService(this, TICK_REQUEST_CODE, intent, flags)
        }
    }

    private fun buildNotification(): Notification {
        val state = _runtimeState.value
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val measureNowIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HeartRateSyncService::class.java).apply {
                action = ACTION_MEASURE_AND_SYNC_NOW
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, HeartRateSyncService::class.java).apply {
                action = ACTION_DISCONNECT_AND_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bpmText = state.latestBpm?.let { "$it BPM" } ?: "-- BPM"
        val batteryText = state.batteryPercent?.let { " · Bat $it%" } ?: ""
        val syncText = state.lastSyncTime?.let { "Últ. sinc.: ${formatTime(it)}" } ?: "Sin sincronizar"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_heart_notification)
            .setContentTitle("${state.connectionState.label} · $bpmText$batteryText")
            .setContentText("Cada $intervalMinutes min · $syncText")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Medir ahora", measureNowIntent)
            .addAction(0, "Detener", stopIntent)
            .build()
    }

    private fun updateNotification() {
        if (serviceStartedForeground) {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        runCatching {
            wakeLock?.let { wl ->
                if (!wl.isHeld) wl.acquire(timeoutMs)
            }
        }
    }

    private fun releaseWakeLockSafely() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) wl.release()
            }
        }
    }

    private fun formatTime(instant: Instant): String =
        TIME_FORMATTER.format(instant.atZone(ZoneId.systemDefault()))

    override fun onDestroy() {
        cancelScheduledTick()
        reconnectJob?.cancel()
        measurementJob?.cancel()
        pendingHrDeferred?.cancel()
        pendingSpo2BpDeferred?.cancel()
        releaseWakeLockSafely()
        bleManager.release()
        serviceScope.cancel()
        _runtimeState.update {
            it.copy(
                isServiceRunning = false,
                isMeasuringNow = false,
                measuringLabel = null
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "HeartRateSyncService"
        const val NOTIFICATION_CHANNEL_ID = "heart_rate_sync_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TICK_REQUEST_CODE = 2001
        private const val MAX_HEX_LOG_ENTRIES = 20

        const val ACTION_START_AND_CONNECT =
            "com.example.bleheartratebridge.action.START_AND_CONNECT"
        const val ACTION_UPDATE_INTERVAL =
            "com.example.bleheartratebridge.action.UPDATE_INTERVAL"
        const val ACTION_MEASURE_AND_SYNC_NOW =
            "com.example.bleheartratebridge.action.MEASURE_AND_SYNC_NOW"
        const val ACTION_MEASURE_HEART_RATE_ONLY =
            "com.example.bleheartratebridge.action.MEASURE_HEART_RATE_ONLY"
        const val ACTION_MEASURE_SPO2_BP_ONLY =
            "com.example.bleheartratebridge.action.MEASURE_SPO2_BP_ONLY"
        const val ACTION_REQUEST_HISTORY_AND_SLEEP =
            "com.example.bleheartratebridge.action.REQUEST_HISTORY_AND_SLEEP"
        const val ACTION_SCHEDULED_SYNC_TICK =
            "com.example.bleheartratebridge.action.SCHEDULED_SYNC_TICK"
        const val ACTION_DISCONNECT_AND_STOP =
            "com.example.bleheartratebridge.action.DISCONNECT_AND_STOP"

        const val EXTRA_DEVICE_ADDRESS = "extra_device_address"
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        const val EXTRA_SERVICE_UUID = "extra_service_uuid"
        const val EXTRA_CHARACTERISTIC_UUID = "extra_characteristic_uuid"
        const val EXTRA_INTERVAL_MINUTES = "extra_interval_minutes"

        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        private val _runtimeState = MutableStateFlow(BridgeRuntimeState())
        val runtimeState: StateFlow<BridgeRuntimeState> = _runtimeState.asStateFlow()

        fun startAndConnect(
            context: Context,
            deviceAddress: String? = null,
            deviceName: String? = null,
            serviceUuid: String? = null,
            characteristicUuid: String? = null,
            intervalMinutes: Int? = null
        ) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_START_AND_CONNECT
                putExtra(EXTRA_DEVICE_ADDRESS, deviceAddress)
                putExtra(EXTRA_DEVICE_NAME, deviceName)
                putExtra(EXTRA_SERVICE_UUID, serviceUuid)
                putExtra(EXTRA_CHARACTERISTIC_UUID, characteristicUuid)
                intervalMinutes?.let { putExtra(EXTRA_INTERVAL_MINUTES, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun updateInterval(context: Context, minutes: Int) {
            if (!_runtimeState.value.isServiceRunning) {
                _runtimeState.update { it.copy(intervalMinutes = minutes.coerceIn(1, 60)) }
                return
            }
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_UPDATE_INTERVAL
                putExtra(EXTRA_INTERVAL_MINUTES, minutes.coerceIn(1, 60))
            }
            context.startService(intent)
        }

        fun measureAndSyncNow(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_MEASURE_AND_SYNC_NOW
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun measureHeartRateOnly(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_MEASURE_HEART_RATE_ONLY
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun measureSpo2AndBpOnly(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_MEASURE_SPO2_BP_ONLY
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun requestHistoryAndSleep(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_REQUEST_HISTORY_AND_SLEEP
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_DISCONNECT_AND_STOP
            }
            context.startService(intent)
        }
    }
}
