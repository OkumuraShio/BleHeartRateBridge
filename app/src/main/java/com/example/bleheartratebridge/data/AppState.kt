package com.example.bleheartratebridge.data

import java.time.Instant
import java.util.UUID

/**
 * Constantes estándar de Bluetooth SIG para el servicio de frecuencia cardíaca.
 */
object BleConstants {
    const val STANDARD_HR_SERVICE_SHORT = "180D"
    const val STANDARD_HR_MEASUREMENT_SHORT = "2A37"

    val HEART_RATE_SERVICE_UUID: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    val HEART_RATE_MEASUREMENT_UUID: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    /**
     * Convierte un UUID corto de 16 bits (ej. "180D" o "0x180D"), de 32 bits,
     * o un UUID completo de 128 bits a [UUID]. Devuelve null si el formato es inválido.
     */
    fun parseUuidOrNull(raw: String): UUID? {
        val cleaned = raw.trim().removePrefix("0x").removePrefix("0X")
        if (cleaned.isEmpty()) return null

        return runCatching {
            when {
                cleaned.length == 4 && cleaned.all { it.isHexDigit() } ->
                    UUID.fromString("0000${cleaned.lowercase()}$BASE_UUID_SUFFIX")

                cleaned.length == 8 && cleaned.all { it.isHexDigit() } ->
                    UUID.fromString("${cleaned.lowercase()}$BASE_UUID_SUFFIX")

                else -> UUID.fromString(cleaned)
            }
        }.getOrNull()
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

/**
 * Estado de la conexión GATT con el smartwatch BLE.
 */
enum class ConnectionState(val label: String) {
    DISCONNECTED("Desconectado"),
    CONNECTING("Conectando…"),
    DISCOVERING_SERVICES("Buscando servicios…"),
    CONNECTED("Conectado"),
    RECONNECTING("Reconectando…"),
    ERROR("Error de conexión")
}

/**
 * Disponibilidad de Health Connect en el dispositivo.
 */
enum class HealthConnectStatus {
    AVAILABLE,
    UPDATE_REQUIRED,
    UNAVAILABLE
}

/**
 * Dispositivo encontrado durante el escaneo BLE.
 */
data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val advertisesHeartRate: Boolean
)

/**
 * Configuración persistida del usuario.
 */
data class BridgeConfig(
    val intervalMinutes: Int = 5,
    val lastDeviceAddress: String? = null,
    val lastDeviceName: String? = null,
    val serviceUuid: String = BleConstants.HEART_RATE_SERVICE_UUID.toString(),
    val characteristicUuid: String = BleConstants.HEART_RATE_MEASUREMENT_UUID.toString()
)

/**
 * Estado compartido entre [com.example.bleheartratebridge.service.HeartRateSyncService]
 * y la interfaz Compose.
 */
data class BridgeRuntimeState(
    val isServiceRunning: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDeviceName: String? = null,
    val connectedDeviceAddress: String? = null,
    val latestBpm: Int? = null,
    val latestReadingTime: Instant? = null,
    val lastSyncedBpm: Int? = null,
    val lastSyncTime: Instant? = null,
    val nextScheduledSyncTime: Instant? = null,
    val isMeasuringNow: Boolean = false,
    val activeServiceUuid: String = BleConstants.HEART_RATE_SERVICE_UUID.toString(),
    val activeCharacteristicUuid: String = BleConstants.HEART_RATE_MEASUREMENT_UUID.toString(),
    val intervalMinutes: Int = 5,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)
