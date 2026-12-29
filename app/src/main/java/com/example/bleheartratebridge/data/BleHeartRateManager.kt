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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.UUID

data class HeartRateMeasurement(
    val bpm: Int,
    val timestamp: Instant,
    val deviceName: String?,
    val deviceAddress: String
)

/**
 * Encapsula el escaneo BLE, la conexión GATT, la suscripción a notificaciones
 * del servicio 0x180D / característica 0x2A37 (o UUIDs personalizados) y la
 * lectura/decodificación de valores BPM.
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

    private val _errorEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errorEvents: SharedFlow<String> = _errorEvents.asSharedFlow()

    private val _measurements = MutableSharedFlow<HeartRateMeasurement>(extraBufferCapacity = 16)
    val measurements: SharedFlow<HeartRateMeasurement> = _measurements.asSharedFlow()

    private val discoveredMap = LinkedHashMap<String, ScannedBleDevice>()

    private var activeGatt: BluetoothGatt? = null
    private var targetCharacteristic: BluetoothGattCharacteristic? = null
    private var targetServiceUuid: UUID = BleConstants.HEART_RATE_SERVICE_UUID
    private var targetCharacteristicUuid: UUID = BleConstants.HEART_RATE_MEASUREMENT_UUID
    private var currentDeviceName: String? = null
    private var currentDeviceAddress: String? = null
    private var userRequestedDisconnect = false

    fun isBluetoothSupported(): Boolean = bluetoothAdapter != null

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    private var activeScanServiceUuid: UUID = BleConstants.HEART_RATE_SERVICE_UUID

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val name = runCatching {
                result.scanRecord?.deviceName ?: device.name
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Dispositivo BLE"

            val serviceUuids = result.scanRecord?.serviceUuids.orEmpty()
            val advertisesHr = serviceUuids.any { parcelUuid: ParcelUuid ->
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
                    advertisesHeartRate = advertisesHr || (previous?.advertisesHeartRate == true)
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
    fun startScan(serviceUuid: UUID = BleConstants.HEART_RATE_SERVICE_UUID) {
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

        // Escaneo abierto (sin filtro estricto) para mostrar también relojes genéricos
        // que no anuncian 0x180D en el paquete de advertising.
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
        serviceUuid: UUID,
        characteristicUuid: UUID
    ) {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit("Activa el Bluetooth para conectar el smartwatch.")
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
        targetCharacteristic = null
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
     * Intenta una lectura directa (GATT Read) de la característica si el reloj
     * la soporta. Si solo soporta notificaciones, devuelve false y se espera a la
     * siguiente notificación entrante.
     */
    @SuppressLint("MissingPermission")
    fun requestImmediateRead(): Boolean {
        val gatt = activeGatt ?: return false
        val characteristic = targetCharacteristic ?: return false
        val supportsRead = (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0
        if (!supportsRead) return false

        return runCatching {
            gatt.readCharacteristic(characteristic)
        }.getOrDefault(false)
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "Conectado a ${gatt.device.address}, descubriendo servicios…")
                    _connectionState.value = ConnectionState.DISCOVERING_SERVICES
                    runCatching {
                        currentDeviceName = currentDeviceName ?: gatt.device.name ?: gatt.device.address
                        gatt.discoverServices()
                    }.onFailure {
                        _connectionState.value = ConnectionState.ERROR
                        _errorEvents.tryEmit("No se pudieron descubrir servicios GATT.")
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    targetCharacteristic = null
                    runCatching { gatt.close() }
                    if (activeGatt == gatt) activeGatt = null

                    if (userRequestedDisconnect) {
                        _connectionState.value = ConnectionState.DISCONNECTED
                    } else {
                        Log.w(TAG, "Desconexión inesperada (status=$status)")
                        _connectionState.value = ConnectionState.DISCONNECTED
                        _errorEvents.tryEmit(
                            "Se perdió la conexión con el smartwatch (status=$status)."
                        )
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

            val service = gatt.getService(targetServiceUuid)
            if (service == null) {
                _connectionState.value = ConnectionState.ERROR
                _errorEvents.tryEmit(
                    "El reloj no expone el servicio ${targetServiceUuid}. " +
                        "Prueba configurando un UUID personalizado."
                )
                return
            }

            val characteristic = service.getCharacteristic(targetCharacteristicUuid)
            if (characteristic == null) {
                _connectionState.value = ConnectionState.ERROR
                _errorEvents.tryEmit(
                    "No se encontró la característica $targetCharacteristicUuid en el servicio."
                )
                return
            }

            targetCharacteristic = characteristic
            subscribeToCharacteristic(gatt, characteristic)
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid == BleConstants.CCCD_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    Log.i(TAG, "Suscrito correctamente a notificaciones de frecuencia cardíaca")
                    _connectionState.value = ConnectionState.CONNECTED
                } else {
                    _connectionState.value = ConnectionState.ERROR
                    _errorEvents.tryEmit("No se pudo habilitar notificaciones CCCD (status=$status).")
                }
            }
        }

        // API 33+
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleCharacteristicValue(gatt, characteristic.uuid, value)
        }

        // API 26–32
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                handleCharacteristicValue(gatt, characteristic.uuid, characteristic.value)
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
                handleCharacteristicValue(gatt, characteristic.uuid, value)
            }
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
                handleCharacteristicValue(gatt, characteristic.uuid, characteristic.value)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun subscribeToCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ) {
        val props = characteristic.properties
        val supportsNotify = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
        val supportsIndicate = (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        val supportsRead = (props and BluetoothGattCharacteristic.PROPERTY_READ) != 0

        if (!supportsNotify && !supportsIndicate) {
            if (supportsRead) {
                _connectionState.value = ConnectionState.CONNECTED
                gatt.readCharacteristic(characteristic)
            } else {
                _connectionState.value = ConnectionState.ERROR
                _errorEvents.tryEmit(
                    "La característica seleccionada no permite notificaciones ni lectura."
                )
            }
            return
        }

        val notifySet = gatt.setCharacteristicNotification(characteristic, true)
        if (!notifySet) {
            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit("No se pudo activar setCharacteristicNotification.")
            return
        }

        val cccd = characteristic.getDescriptor(BleConstants.CCCD_UUID)
        if (cccd == null) {
            // Algunos dispositivos genéricos envían notificaciones sin descriptor CCCD explícito.
            _connectionState.value = ConnectionState.CONNECTED
            return
        }

        val descriptorValue = if (supportsNotify) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }

        val writeStarted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, descriptorValue) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = descriptorValue
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }

        if (!writeStarted) {
            _connectionState.value = ConnectionState.ERROR
            _errorEvents.tryEmit("No se pudo escribir el descriptor CCCD para notificaciones.")
        }
    }

    private fun handleCharacteristicValue(
        gatt: BluetoothGatt,
        uuid: UUID,
        rawValue: ByteArray?
    ) {
        if (uuid != targetCharacteristicUuid || rawValue == null || rawValue.isEmpty()) return
        val bpm = parseHeartRateBpm(rawValue, uuid == BleConstants.HEART_RATE_MEASUREMENT_UUID)
        if (bpm != null && bpm in VALID_BPM_RANGE) {
            val measurement = HeartRateMeasurement(
                bpm = bpm,
                timestamp = Instant.now(),
                deviceName = currentDeviceName,
                deviceAddress = currentDeviceAddress ?: gatt.device.address
            )
            _measurements.tryEmit(measurement)
        } else {
            Log.d(TAG, "Valor BPM inválido descartado: bytes=${rawValue.contentToString()}")
        }
    }

    /**
     * Decodifica el payload de la característica Heart Rate Measurement (0x2A37)
     * según la especificación de Bluetooth SIG:
     * - Bit 0 del byte de flags: 0 -> UInt8 en offset 1; 1 -> UInt16 LE en offset 1..2.
     *
     * Para UUIDs personalizados que devuelven directamente 1 byte sin cabecera,
     * se acepta el valor crudo sin signo como fallback.
     */
    private fun parseHeartRateBpm(data: ByteArray, isStandardCharacteristic: Boolean): Int? {
        if (data.isEmpty()) return null

        return if (isStandardCharacteristic || data.size >= 2) {
            val flags = data[0].toInt() and 0xFF
            val is16Bit = (flags and 0x01) != 0
            if (is16Bit) {
                if (data.size < 3) return null
                (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
            } else {
                if (data.size < 2) return null
                data[1].toInt() and 0xFF
            }
        } else {
            // UUID personalizado que envía un único byte directo de BPM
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
