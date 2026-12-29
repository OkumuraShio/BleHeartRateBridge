package com.example.bleheartratebridge.data

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.example.bleheartratebridge.data.Kw19bProtocol.toHexString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.ArrayDeque
import java.util.UUID

sealed interface BleDataEvent {
    data class RawHexPacket(
        val characteristicLabel: String,
        val hex: String,
        val timestamp: Instant,
        val summary: String? = null
    ) : BleDataEvent

    data class HeartRate(
        val bpm: Int,
        val timestamp: Instant,
        val deviceName: String?,
        val deviceAddress: String
    ) : BleDataEvent

    data class OxygenAndBloodPressure(
        val spo2Percent: Int?,
        val systolicMmHg: Int?,
        val diastolicMmHg: Int?,
        val timestamp: Instant,
        val deviceName: String?,
        val deviceAddress: String
    ) : BleDataEvent

    data class Activity(
        val activity: DailyActivity,
        val timestamp: Instant,
        val deviceName: String?,
        val deviceAddress: String
    ) : BleDataEvent

    data class HistoryOrSleepPacket(
        val commandId: Int,
        val hasNonZeroPayload: Boolean,
        val rawHex: String,
        val timestamp: Instant
    ) : BleDataEvent

    data class BatteryLevel(
        val percent: Int,
        val timestamp: Instant
    ) : BleDataEvent
}

/**
 * Gestor BLE adaptado al protocolo KW19-B (servicio 0xFEEA con características
 * 0xFEE1, 0xFEE2 y 0xFEE3) más lectura de batería estándar (0x180F / 0x2A19)
 * y compatibilidad opcional con el servicio estándar HR (0x180D / 0x2A37).
 */
class BleHeartRateManager(private val context: Context) {

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = _scannedDevices.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _errorEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val errorEvents: SharedFlow<String> = _errorEvents.asSharedFlow()

    private val _dataEvents = MutableSharedFlow<BleDataEvent>(extraBufferCapacity = 64)
    val dataEvents: SharedFlow<BleDataEvent> = _dataEvents.asSharedFlow()

    private val discoveredMap = LinkedHashMap<String, ScannedBleDevice>()

    // Cola secuencial para evitar que Android BLE descarte operaciones GATT simultáneas.
    private val gattQueue = ArrayDeque<() -> Boolean>()
    private var gattBusy = false

    private var activeGatt: BluetoothGatt? = null
    private var fee1Characteristic: BluetoothGattCharacteristic? = null
    private var fee2Characteristic: BluetoothGattCharacteristic? = null
    private var fee3Characteristic: BluetoothGattCharacteristic? = null
    private var batteryCharacteristic: BluetoothGattCharacteristic? = null
    private var standardHrCharacteristic: BluetoothGattCharacteristic? = null

    private var targetServiceUuid: UUID = Kw19bProtocol.SERVICE_FEEA_UUID
    private var targetCharacteristicUuid: UUID = Kw19bProtocol.CHAR_FEE3_VITALS_UUID
    private var activeScanServiceUuid: UUID = Kw19bProtocol.SERVICE_FEEA_UUID

    private var currentDeviceName: String? = null
    private var currentDeviceAddress: String? = null
    private var userRequestedDisconnect = false

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = runCatching {
                result.scanRecord?.deviceName ?: device.name
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Dispositivo BLE"

            val serviceUuids = result.scanRecord?.serviceUuids.orEmpty()
            val matchesTarget = address.equals(Kw19bProtocol.DEFAULT_DEVICE_MAC, ignoreCase = true) ||
                name.contains("KW19", ignoreCase = true) ||
                serviceUuids.any { parcelUuid: ParcelUuid ->
                    parcelUuid.uuid == Kw19bProtocol.SERVICE_FEEA_UUID ||
                        parcelUuid.uuid == BleConstants.HEART_RATE_SERVICE_UUID ||
                        parcelUuid.uuid == activeScanServiceUuid
                }

            synchronized(discoveredMap) {
                val previous = discoveredMap[address]
                val resolvedName = if (name == "Dispositivo BLE" && previous != null) {
                    previous.name
                } else {
                    name
                }
                discoveredMap[address] = ScannedBleDevice(
                    address = address,
                    name = resolvedName,
                    rssi = result.rssi,
                    advertisesHeartRate = matchesTarget || (previous?.advertisesHeartRate == true)
                )
                _scannedDevices.value = discoveredMap.values
                    .sortedWith(
                        compareByDescending<ScannedBleDevice> { it.advertisesHeartRate }
                            .thenByDescending { it.rssi }
                    )
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            val message = "Error al escanear BLE (código $errorCode)"
            Log.e(TAG, message)
            _errorEvents.tryEmit(message)
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(serviceUuid: UUID = Kw19bProtocol.SERVICE_FEEA_UUID) {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _errorEvents.tryEmit("Bluetooth no está disponible o está desactivado.")
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _errorEvents.tryEmit("No se pudo iniciar el escáner BLE.")
            return
        }

        stopScan()
        activeScanServiceUuid = serviceUuid
        synchronized(discoveredMap) {
            discoveredMap.clear()
            _scannedDevices.value = emptyList()
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            scanner.startScan(null, settings, scanCallback)
            _isScanning.value = true
        }.onFailure { error ->
            _isScanning.value = false
            _errorEvents.tryEmit("No se pudo escanear BLE: ${error.localizedMessage ?: "error de permisos"}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!_isScanning.value) return
        runCatching {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        }
        _isScanning.value = false
    }

    @SuppressLint("MissingPermission")
    fun connect(
        address: String,
        displayName: String?,
        serviceUuid: UUID = Kw19bProtocol.SERVICE_FEEA_UUID,
        characteristicUuid: UUID = Kw19bProtocol.CHAR_FEE3_VITALS_UUID
    ) {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit("Activa el Bluetooth para conectar el KW19-B.")
            return
        }

        stopScan()
        disconnectInternal(userInitiated = false)

        targetServiceUuid = serviceUuid
        targetCharacteristicUuid = characteristicUuid
        currentDeviceAddress = address
        currentDeviceName = displayName?.takeIf { it.isNotBlank() } ?: address
        userRequestedDisconnect = false
        _connectionState.value = ConnectionState.CONNECTING

        runCatching {
            val device: BluetoothDevice = adapter.getRemoteDevice(address)
            activeGatt = device.connectGatt(
                context,
                false,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE
            )
        }.onFailure { error ->
            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit("Error al conectar con $address: ${error.localizedMessage}")
        }
    }

    fun disconnect() {
        disconnectInternal(userInitiated = true)
    }

    @SuppressLint("MissingPermission")
    private fun disconnectInternal(userInitiated: Boolean) {
        userRequestedDisconnect = userInitiated
        clearGattQueue()
        fee1Characteristic = null
        fee2Characteristic = null
        fee3Characteristic = null
        batteryCharacteristic = null
        standardHrCharacteristic = null
        activeGatt?.let { gatt ->
            runCatching {
                gatt.disconnect()
                gatt.close()
            }
        }
        activeGatt = null
        if (userInitiated) {
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    /**
     * Solicita lectura inmediata de actividad (0xFEE1), nivel de batería (0x2A19)
     * y lectura estándar (0x2A37 si se usa modo genérico).
     */
    @SuppressLint("MissingPermission")
    fun requestActivityAndBatteryRefresh(): Boolean {
        val gatt = activeGatt ?: return false
        var queued = false

        fee1Characteristic?.let { char ->
            if ((char.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                enqueueGattOperation { runCatching { gatt.readCharacteristic(char) }.getOrDefault(false) }
                queued = true
            }
        }

        batteryCharacteristic?.let { char ->
            if ((char.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                enqueueGattOperation { runCatching { gatt.readCharacteristic(char) }.getOrDefault(false) }
                queued = true
            }
        }

        standardHrCharacteristic?.let { char ->
            if ((char.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                enqueueGattOperation { runCatching { gatt.readCharacteristic(char) }.getOrDefault(false) }
                queued = true
            }
        }

        return queued
    }

    fun hasFee2CommandChannel(): Boolean = activeGatt != null && fee2Characteristic != null

    /**
     * Envía la secuencia de encendido del sensor de frecuencia cardíaca (0x6D):
     * 1) `FE EA 10 06 6D 00` (limpia cualquier medición previa colgada)
     * 2) espera 150 ms
     * 3) `FE EA 10 06 6D FF` (enciende luz verde del pulso)
     */
    suspend fun startHeartRateMeasurement(): Boolean =
        sendCommandSequenceToFee2(
            listOf(Kw19bProtocol.CMD_STOP_HEART_RATE, Kw19bProtocol.CMD_START_HEART_RATE)
        )

    /**
     * Detiene el sensor de frecuencia cardíaca: `FE EA 10 06 6D 00`.
     */
    fun stopHeartRateMeasurement(): Boolean =
        writeCommandToFee2(Kw19bProtocol.CMD_STOP_HEART_RATE)

    /**
     * Envía la secuencia de encendido de SpO₂ + presión arterial (0x69):
     * 1) `FE EA 10 08 69 00 00 00`
     * 2) espera 150 ms
     * 3) `FE EA 10 08 69 FF FF FF`
     */
    suspend fun startSpo2AndBpMeasurement(): Boolean =
        sendCommandSequenceToFee2(
            listOf(Kw19bProtocol.CMD_STOP_SPO2_BP, Kw19bProtocol.CMD_START_SPO2_BP)
        )

    /**
     * Detiene el sensor de SpO₂ + presión arterial: `FE EA 10 08 69 00 00 00`.
     */
    fun stopSpo2AndBpMeasurement(): Boolean =
        writeCommandToFee2(Kw19bProtocol.CMD_STOP_SPO2_BP)

    /**
     * Envía el comando de ping/confirmación (`FE EA 10 05 FA` / `FE EA 10 05 29`).
     */
    suspend fun sendPingConfirm(): Boolean =
        sendCommandSequenceToFee2(listOf(Kw19bProtocol.CMD_PING_FA, Kw19bProtocol.CMD_PING_29))

    /**
     * Envía un comando en bytes a la característica 0xFEE2 del KW19-B.
     */
    @SuppressLint("MissingPermission")
    fun writeCommandToFee2(command: ByteArray): Boolean {
        val gatt = activeGatt ?: return false
        val char = fee2Characteristic ?: return false
        val writeType = if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }

        enqueueGattOperation {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(char, command, writeType) == BluetoothGatt.GATT_SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    char.writeType = writeType
                    @Suppress("DEPRECATION")
                    char.value = command
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(char)
                }
            }.getOrDefault(false)
        }
        return true
    }

    /**
     * Envía una lista de comandos a 0xFEE2 respetando una pausa de ~150 ms entre comandos.
     */
    suspend fun sendCommandSequenceToFee2(
        commands: List<ByteArray>,
        delayMs: Long = Kw19bProtocol.COMMAND_DELAY_MS
    ): Boolean {
        if (activeGatt == null || fee2Characteristic == null) {
            _errorEvents.tryEmit("El reloj KW19-B no está conectado o no expone 0xFEE2.")
            return false
        }
        commands.forEachIndexed { index, cmd ->
            writeCommandToFee2(cmd)
            if (index < commands.lastIndex) {
                delay(delayMs)
            }
        }
        return true
    }

    private fun enqueueGattOperation(operation: () -> Boolean) {
        synchronized(gattQueue) {
            gattQueue.addLast(operation)
            if (!gattBusy) {
                runNextGattOperationLocked()
            }
        }
    }

    private fun completeCurrentGattOperation() {
        synchronized(gattQueue) {
            gattBusy = false
            runNextGattOperationLocked()
        }
    }

    private fun runNextGattOperationLocked() {
        while (gattQueue.isNotEmpty()) {
            val next = gattQueue.removeFirst()
            val started = runCatching { next() }.getOrDefault(false)
            if (started) {
                gattBusy = true
                return
            }
        }
        gattBusy = false
    }

    private fun clearGattQueue() {
        synchronized(gattQueue) {
            gattQueue.clear()
            gattBusy = false
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "Conectado a ${gatt.device.address}, descubriendo servicios…")
                    _connectionState.value = ConnectionState.DISCOVERING_SERVICES
                    clearGattQueue()
                    runCatching {
                        currentDeviceName = currentDeviceName ?: gatt.device.name ?: gatt.device.address
                        gatt.discoverServices()
                    }.onFailure {
                        _connectionState.value = ConnectionState.ERROR
                        _errorEvents.tryEmit("No se pudieron descubrir servicios GATT.")
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    clearGattQueue()
                    fee1Characteristic = null
                    fee2Characteristic = null
                    fee3Characteristic = null
                    batteryCharacteristic = null
                    standardHrCharacteristic = null
                    runCatching { gatt.close() }
                    if (activeGatt == gatt) activeGatt = null

                    _connectionState.value = ConnectionState.DISCONNECTED
                    if (!userRequestedDisconnect) {
                        Log.w(TAG, "Desconexión inesperada (status=$status)")
                        _errorEvents.tryEmit("Se perdió la conexión con el smartwatch (status=$status).")
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _connectionState.value = ConnectionState.ERROR
                _errorEvents.tryEmit("Fallo al descubrir servicios GATT (status=$status).")
                return
            }

            // 1. Buscar servicio de batería estándar (0x180F / 0x2A19)
            batteryCharacteristic = gatt.getService(Kw19bProtocol.BATTERY_SERVICE_UUID)
                ?.getCharacteristic(Kw19bProtocol.BATTERY_LEVEL_CHAR_UUID)

            // 2. Buscar servicio propietario KW19-B (0xFEEA)
            val feeaService = gatt.getService(Kw19bProtocol.SERVICE_FEEA_UUID)
            if (feeaService != null) {
                fee1Characteristic = feeaService.getCharacteristic(Kw19bProtocol.CHAR_FEE1_ACTIVITY_UUID)
                fee2Characteristic = feeaService.getCharacteristic(Kw19bProtocol.CHAR_FEE2_COMMAND_UUID)
                fee3Characteristic = feeaService.getCharacteristic(Kw19bProtocol.CHAR_FEE3_VITALS_UUID)

                var subscribedAny = false
                fee1Characteristic?.let { char ->
                    queueEnableNotifications(gatt, char)
                    subscribedAny = true
                }
                fee3Characteristic?.let { char ->
                    queueEnableNotifications(gatt, char)
                    subscribedAny = true
                }

                if (!subscribedAny) {
                    _connectionState.value = ConnectionState.ERROR
                    _errorEvents.tryEmit("El servicio 0xFEEA no contiene 0xFEE1 ni 0xFEE3.")
                    return
                }

                // Lectura inicial de actividad diaria (0xFEE1) y batería (0x2A19)
                fee1Characteristic?.let { char ->
                    if ((char.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                        enqueueGattOperation {
                            runCatching { gatt.readCharacteristic(char) }.getOrDefault(false)
                        }
                    }
                }
                batteryCharacteristic?.let { char ->
                    enqueueGattOperation {
                        runCatching { gatt.readCharacteristic(char) }.getOrDefault(false)
                    }
                }

                _connectionState.value = ConnectionState.CONNECTED
                Log.i(
                    TAG,
                    "KW19-B listo: FEE1=${fee1Characteristic != null}, " +
                        "FEE2=${fee2Characteristic != null}, FEE3=${fee3Characteristic != null}, " +
                        "Batería=${batteryCharacteristic != null}"
                )
                return
            }

            // 3. Fallback: servicio estándar HR (0x180D / 0x2A37) o UUID personalizado
            val customService = gatt.getService(targetServiceUuid)
            val customChar = customService?.getCharacteristic(targetCharacteristicUuid)
            if (customChar != null) {
                standardHrCharacteristic = customChar
                queueEnableNotifications(gatt, customChar)
                batteryCharacteristic?.let { char ->
                    enqueueGattOperation {
                        runCatching { gatt.readCharacteristic(char) }.getOrDefault(false)
                    }
                }
                _connectionState.value = ConnectionState.CONNECTED
                return
            }

            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit(
                "El reloj no expone el servicio 0xFEEA ni $targetServiceUuid."
            )
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "Error escribiendo CCCD en ${descriptor.characteristic.uuid} (status=$status)")
            } else {
                Log.i(TAG, "Notificaciones activadas en ${descriptor.characteristic.uuid}")
            }
            completeCurrentGattOperation()
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "Error escribiendo ${characteristic.uuid} (status=$status)")
            }
            completeCurrentGattOperation()
        }

        // API 33+
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncomingValue(gatt, characteristic.uuid, value)
        }

        // API 26–32
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                handleIncomingValue(gatt, characteristic.uuid, characteristic.value)
            }
        }

        // API 33+
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handleIncomingValue(gatt, characteristic.uuid, value)
            }
            completeCurrentGattOperation()
        }

        // API 26–32
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                status == BluetoothGatt.GATT_SUCCESS
            ) {
                @Suppress("DEPRECATION")
                handleIncomingValue(gatt, characteristic.uuid, characteristic.value)
            }
            completeCurrentGattOperation()
        }
    }

    @SuppressLint("MissingPermission")
    private fun queueEnableNotifications(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ) {
        val props = characteristic.properties
        val supportsNotify = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
        val supportsIndicate = (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        if (!supportsNotify && !supportsIndicate) return

        val notifyEnabled = runCatching {
            gatt.setCharacteristicNotification(characteristic, true)
        }.getOrDefault(false)
        if (!notifyEnabled) return

        val cccd = characteristic.getDescriptor(BleConstants.CCCD_UUID) ?: return
        val value = if (supportsNotify) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }

        enqueueGattOperation {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, value) == BluetoothGatt.GATT_SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = value
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }.getOrDefault(false)
        }
    }

    private fun handleIncomingValue(gatt: BluetoothGatt, uuid: UUID, rawValue: ByteArray?) {
        if (rawValue == null || rawValue.isEmpty()) return
        val now = Instant.now()
        val address = currentDeviceAddress ?: gatt.device.address
        val name = currentDeviceName ?: Kw19bProtocol.DEFAULT_DEVICE_NAME

        when (uuid) {
            Kw19bProtocol.CHAR_FEE1_ACTIVITY_UUID -> {
                val hex = rawValue.toHexString()
                val activity = Kw19bProtocol.parseDailyActivity(rawValue)
                val summary = if (activity != null) {
                    "Pasos=${activity.steps}, Dist=${activity.distanceMeters}m, Cal=${activity.caloriesKcal}kcal"
                } else {
                    "Paquete nulo/ignorado"
                }
                _dataEvents.tryEmit(
                    BleDataEvent.RawHexPacket(
                        characteristicLabel = "0xFEE1",
                        hex = hex,
                        timestamp = now,
                        summary = summary
                    )
                )
                if (activity != null) {
                    _dataEvents.tryEmit(
                        BleDataEvent.Activity(
                            activity = activity,
                            timestamp = now,
                            deviceName = name,
                            deviceAddress = address
                        )
                    )
                }
            }

            Kw19bProtocol.CHAR_FEE3_VITALS_UUID -> {
                val hex = rawValue.toHexString()
                val decoded = Kw19bProtocol.parseVitalsPacket(rawValue)
                val summary = when (decoded) {
                    is Kw19bVitalsPacket.HeartRate -> "FC=${decoded.bpm} BPM"
                    is Kw19bVitalsPacket.OxygenAndBloodPressure -> buildString {
                        decoded.spo2Percent?.let { append("SpO₂=${it}% ") }
                        if (decoded.systolicMmHg != null && decoded.diastolicMmHg != null) {
                            append("PA=${decoded.systolicMmHg}/${decoded.diastolicMmHg} mmHg")
                        }
                    }.trim()
                    is Kw19bVitalsPacket.HistoryOrSleepPayload ->
                        "Cmd=0x${decoded.commandId.toString(16).uppercase()}" +
                            if (decoded.hasNonZeroPayload) " (payload)" else " (estado)"
                    is Kw19bVitalsPacket.UnknownOrStatus ->
                        decoded.commandId?.let { "Estado 0x${it.toString(16).uppercase()}" }
                            ?: "Sin encabezado FE EA 10"
                }
                _dataEvents.tryEmit(
                    BleDataEvent.RawHexPacket(
                        characteristicLabel = "0xFEE3",
                        hex = hex,
                        timestamp = now,
                        summary = summary
                    )
                )

                when (decoded) {
                    is Kw19bVitalsPacket.HeartRate -> {
                        _dataEvents.tryEmit(
                            BleDataEvent.HeartRate(
                                bpm = decoded.bpm,
                                timestamp = now,
                                deviceName = name,
                                deviceAddress = address
                            )
                        )
                    }

                    is Kw19bVitalsPacket.OxygenAndBloodPressure -> {
                        _dataEvents.tryEmit(
                            BleDataEvent.OxygenAndBloodPressure(
                                spo2Percent = decoded.spo2Percent,
                                systolicMmHg = decoded.systolicMmHg,
                                diastolicMmHg = decoded.diastolicMmHg,
                                timestamp = now,
                                deviceName = name,
                                deviceAddress = address
                            )
                        )
                    }

                    is Kw19bVitalsPacket.HistoryOrSleepPayload -> {
                        _dataEvents.tryEmit(
                            BleDataEvent.HistoryOrSleepPacket(
                                commandId = decoded.commandId,
                                hasNonZeroPayload = decoded.hasNonZeroPayload,
                                rawHex = decoded.rawHex,
                                timestamp = now
                            )
                        )
                    }

                    is Kw19bVitalsPacket.UnknownOrStatus -> Unit
                }
            }

            Kw19bProtocol.BATTERY_LEVEL_CHAR_UUID -> {
                val percent = (rawValue[0].toInt() and 0xFF).coerceIn(0, 100)
                _dataEvents.tryEmit(BleDataEvent.BatteryLevel(percent = percent, timestamp = now))
            }

            BleConstants.HEART_RATE_MEASUREMENT_UUID,
            targetCharacteristicUuid -> {
                val bpm = parseStandardHeartRateBpm(rawValue)
                if (bpm != null && bpm in VALID_BPM_RANGE) {
                    _dataEvents.tryEmit(
                        BleDataEvent.RawHexPacket(
                            characteristicLabel = "0x2A37",
                            hex = rawValue.toHexString(),
                            timestamp = now,
                            summary = "FC=$bpm BPM"
                        )
                    )
                    _dataEvents.tryEmit(
                        BleDataEvent.HeartRate(
                            bpm = bpm,
                            timestamp = now,
                            deviceName = name,
                            deviceAddress = address
                        )
                    )
                }
            }
        }
    }

    private fun parseStandardHeartRateBpm(data: ByteArray): Int? {
        if (data.isEmpty()) return null
        return if (data.size >= 2) {
            val flags = data[0].toInt() and 0xFF
            val is16Bit = (flags and 0x01) != 0
            if (is16Bit) {
                if (data.size < 3) return null
                (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
            } else {
                data[1].toInt() and 0xFF
            }
        } else {
            data[0].toInt() and 0xFF
        }
    }

    fun release() {
        stopScan()
        disconnectInternal(userInitiated = true)
    }

    companion object {
        private const val TAG = "BleHeartRateManager"
        val VALID_BPM_RANGE = 25..240
    }
}
