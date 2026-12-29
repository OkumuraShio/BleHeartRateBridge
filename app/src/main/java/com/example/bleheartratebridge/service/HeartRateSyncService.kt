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
import com.example.bleheartratebridge.data.BleHeartRateManager
import com.example.bleheartratebridge.data.BridgeRuntimeState
import com.example.bleheartratebridge.data.ConnectionState
import com.example.bleheartratebridge.data.HeartRateMeasurement
import com.example.bleheartratebridge.data.HealthConnectRepository
import com.example.bleheartratebridge.data.UserPreferences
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
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * ForegroundService encargado de:
 * 1. Mantener la conexión BLE activa con el smartwatch.
 * 2. Ejecutar un temporizador por intervalo (1 a 60 minutos) incluso con la pantalla apagada
 *    usando [AlarmManager.setAndAllowWhileIdle] + un [PowerManager.WakeLock] parcial breve.
 * 3. Escribir inmediatamente cada valor válido de BPM en Health Connect usando HeartRateRecord.
 */
class HeartRateSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var bleManager: BleHeartRateManager
    private lateinit var healthConnectRepository: HealthConnectRepository
    private lateinit var userPreferences: UserPreferences
    private lateinit var alarmManager: AlarmManager
    private lateinit var notificationManager: NotificationManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var measureTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    private var intervalMinutes: Int = 5
    private var targetAddress: String? = null
    private var targetName: String? = null
    private var targetServiceUuid: UUID = BleConstants.HEART_RATE_SERVICE_UUID
    private var targetCharacteristicUuid: UUID = BleConstants.HEART_RATE_MEASUREMENT_UUID

    private var awaitingSync: Boolean = false
    private var lastSyncedInstant: Instant? = null
    private var latestMeasurement: HeartRateMeasurement? = null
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
                    targetAddress = address ?: saved.lastDeviceAddress
                    targetName = name ?: saved.lastDeviceName
                    targetServiceUuid = BleConstants.parseUuidOrNull(serviceUuidRaw ?: saved.serviceUuid)
                        ?: BleConstants.HEART_RATE_SERVICE_UUID
                    targetCharacteristicUuid =
                        BleConstants.parseUuidOrNull(characteristicUuidRaw ?: saved.characteristicUuid)
                            ?: BleConstants.HEART_RATE_MEASUREMENT_UUID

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

                    // Primer valor válido se sincronizará inmediatamente al llegar.
                    awaitingSync = true

                    if (!targetAddress.isNullOrBlank()) {
                        reconnectAttempts = 0
                        connectToTarget()
                        scheduleNextTick()
                    } else {
                        _runtimeState.update {
                            it.copy(statusMessage = "Selecciona un smartwatch BLE para comenzar.")
                        }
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
                triggerMeasurementAndSync(isManual = true)
            }

            ACTION_SCHEDULED_SYNC_TICK -> {
                Log.i(TAG, "Tick programado recibido (intervalo=${intervalMinutes}m)")
                triggerMeasurementAndSync(isManual = false)
                scheduleNextTick()
            }

            ACTION_DISCONNECT_AND_STOP -> {
                stoppingByUser = true
                cancelScheduledTick()
                reconnectJob?.cancel()
                measureTimeoutJob?.cancel()
                bleManager.disconnect()
                releaseWakeLockSafely()
                _runtimeState.update {
                    it.copy(
                        isServiceRunning = false,
                        connectionState = ConnectionState.DISCONNECTED,
                        isMeasuringNow = false,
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
                // Reintento defensivo si faltara algún permiso de tipo específico.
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
                            statusMessage = "Suscrito a frecuencia cardíaca (${shortUuidLabel(targetCharacteristicUuid)}).",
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
            bleManager.measurements.collect { measurement ->
                latestMeasurement = measurement
                _runtimeState.update {
                    it.copy(
                        latestBpm = measurement.bpm,
                        latestReadingTime = measurement.timestamp,
                        errorMessage = null
                    )
                }

                val intervalElapsed = lastSyncedInstant == null ||
                    Duration.between(lastSyncedInstant, measurement.timestamp) >=
                    Duration.ofMinutes(intervalMinutes.toLong())

                if (awaitingSync || intervalElapsed) {
                    syncMeasurementToHealthConnect(measurement)
                } else {
                    updateNotification()
                }
            }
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
                    statusMessage = "Reconectando en ${delayMs / 1000} s…"
                )
            }
            updateNotification()
            delay(delayMs)
            if (!stoppingByUser && !targetAddress.isNullOrBlank()) {
                connectToTarget()
            }
        }
    }

    private fun triggerMeasurementAndSync(isManual: Boolean) {
        acquireWakeLock(timeoutMs = MEASURE_TIMEOUT_MS + 10_000L)
        awaitingSync = true
        measureTimeoutJob?.cancel()

        _runtimeState.update {
            it.copy(
                isMeasuringNow = true,
                statusMessage = if (isManual) {
                    "Solicitando lectura y sincronizando con Health Connect…"
                } else {
                    "Ejecutando sincronización programada…"
                }
            )
        }
        updateNotification()

        // Si el reloj se desconectó, intenta reconectar automáticamente.
        if (bleManager.connectionState.value != ConnectionState.CONNECTED && !targetAddress.isNullOrBlank()) {
            connectToTarget()
        } else {
            bleManager.requestImmediateRead()
        }

        // Espera hasta 15 s por una nueva notificación del reloj.
        measureTimeoutJob = serviceScope.launch {
            delay(MEASURE_TIMEOUT_MS)
            if (awaitingSync) {
                val recent = latestMeasurement
                val isRecentFresh = recent != null &&
                    Duration.between(recent.timestamp, Instant.now()) <= Duration.ofSeconds(30)

                if (isRecentFresh && recent != null) {
                    syncMeasurementToHealthConnect(recent)
                } else {
                    awaitingSync = false
                    _runtimeState.update {
                        it.copy(
                            isMeasuringNow = false,
                            errorMessage = "Sin respuesta de BPM del reloj en ${MEASURE_TIMEOUT_MS / 1000} s. Verifica que esté puesto y conectado."
                        )
                    }
                    releaseWakeLockSafely()
                    updateNotification()
                }
            }
        }
    }

    private suspend fun syncMeasurementToHealthConnect(measurement: HeartRateMeasurement) {
        val result = healthConnectRepository.writeHeartRate(
            bpm = measurement.bpm,
            timestamp = measurement.timestamp,
            deviceName = measurement.deviceName ?: targetName
        )

        measureTimeoutJob?.cancel()
        awaitingSync = false

        result.onSuccess { syncedAt ->
            lastSyncedInstant = syncedAt
            val formattedTime = formatTime(syncedAt)
            _runtimeState.update {
                it.copy(
                    isMeasuringNow = false,
                    lastSyncedBpm = measurement.bpm,
                    lastSyncTime = syncedAt,
                    statusMessage = "Sincronizado ${measurement.bpm} BPM a las $formattedTime",
                    errorMessage = null
                )
            }
            Log.i(TAG, "HeartRateRecord guardado: ${measurement.bpm} BPM @ $syncedAt")
        }.onFailure { error ->
            _runtimeState.update {
                it.copy(
                    isMeasuringNow = false,
                    errorMessage = "Error al escribir en Health Connect: ${error.localizedMessage}"
                )
            }
            Log.e(TAG, "Error escribiendo HeartRateRecord", error)
        }

        releaseWakeLockSafely()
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
        val syncText = state.lastSyncTime?.let { "Últ. sinc.: ${formatTime(it)}" } ?: "Sin sincronizar"
        val title = "${state.connectionState.label} · $bpmText"
        val content = "Cada $intervalMinutes min · $syncText"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_heart_notification)
            .setContentTitle(title)
            .setContentText(content)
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
                if (!wl.isHeld) {
                    wl.acquire(timeoutMs)
                }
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

    private fun shortUuidLabel(uuid: UUID): String {
        val text = uuid.toString()
        return if (text.startsWith("0000") && text.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x${text.substring(4, 8).uppercase()}"
        } else {
            text.take(8) + "…"
        }
    }

    override fun onDestroy() {
        cancelScheduledTick()
        reconnectJob?.cancel()
        measureTimeoutJob?.cancel()
        releaseWakeLockSafely()
        bleManager.release()
        serviceScope.cancel()
        _runtimeState.update { it.copy(isServiceRunning = false) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "HeartRateSyncService"
        const val NOTIFICATION_CHANNEL_ID = "heart_rate_sync_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TICK_REQUEST_CODE = 2001
        private const val MEASURE_TIMEOUT_MS = 15_000L

        const val ACTION_START_AND_CONNECT =
            "com.example.bleheartratebridge.action.START_AND_CONNECT"
        const val ACTION_UPDATE_INTERVAL =
            "com.example.bleheartratebridge.action.UPDATE_INTERVAL"
        const val ACTION_MEASURE_AND_SYNC_NOW =
            "com.example.bleheartratebridge.action.MEASURE_AND_SYNC_NOW"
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

        fun stop(context: Context) {
            val intent = Intent(context, HeartRateSyncService::class.java).apply {
                action = ACTION_DISCONNECT_AND_STOP
            }
            context.startService(intent)
        }
    }
}
