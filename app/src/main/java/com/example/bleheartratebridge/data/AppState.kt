package com.example.bleheartratebridge.data

import java.time.Instant
import java.util.UUID

/**
 * Constantes estándar y del protocolo KW19-B para Bluetooth Low Energy.
 */
object BleConstants {
    const val STANDARD_HR_SERVICE_SHORT = "FEEA"
    const val STANDARD_HR_MEASUREMENT_SHORT = "FEE3"

    val HEART_RATE_SERVICE_UUID: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    val HEART_RATE_MEASUREMENT_UUID: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

    /**
     * Convierte un UUID corto de 16 bits (ej. "FEEA" o "0xFEEA"), de 32 bits,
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
    val lastDeviceAddress: String? = Kw19bProtocol.DEFAULT_DEVICE_MAC,
    val lastDeviceName: String? = Kw19bProtocol.DEFAULT_DEVICE_NAME,
    val serviceUuid: String = Kw19bProtocol.SERVICE_FEEA_UUID.toString(),
    val characteristicUuid: String = Kw19bProtocol.CHAR_FEE3_VITALS_UUID.toString(),
    val autoReconnectOnBoot: Boolean = true
)

/**
 * Baseline diario persistido para calcular deltas incrementales de pasos,
 * distancia y calorías antes de escribir en Health Connect.
 */
data class DailySyncBaseline(
    val dateIso: String = "",
    val steps: Int = 0,
    val distanceMeters: Int = 0,
    val caloriesKcal: Int = 0
)

/**
 * Entrada del monitor hexadecimal en vivo.
 */
data class HexMonitorEntry(
    val characteristicLabel: String,
    val hex: String,
    val timestamp: Instant,
    val summary: String? = null
)

/**
 * Estado compartido entre [com.example.bleheartratebridge.service.HeartRateSyncService]
 * y la interfaz Compose.
 */
data class BridgeRuntimeState(
    val isServiceRunning: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectedDeviceName: String? = Kw19bProtocol.DEFAULT_DEVICE_NAME,
    val connectedDeviceAddress: String? = Kw19bProtocol.DEFAULT_DEVICE_MAC,
    val batteryPercent: Int? = null,
    val latestBpm: Int? = null,
    val latestReadingTime: Instant? = null,
    val latestSpo2Percent: Int? = null,
    val latestSpo2Time: Instant? = null,
    val latestSystolicMmHg: Int? = null,
    val latestDiastolicMmHg: Int? = null,
    val latestBpTime: Instant? = null,
    val latestSteps: Int? = null,
    val latestDistanceMeters: Int? = null,
    val latestCaloriesKcal: Int? = null,
    val latestActivityTime: Instant? = null,
    val sleepStatusText: String = "Sin datos de sueño recibidos aún",
    val lastHistoryPacketCount: Int = 0,
    val lastSyncedBpm: Int? = null,
    val lastSyncTime: Instant? = null,
    val nextScheduledSyncTime: Instant? = null,
    val isMeasuringNow: Boolean = false,
    val measuringLabel: String? = null,
    val isRequestingHistory: Boolean = false,
    val lastFee1Hex: String? = null,
    val lastFee1Time: Instant? = null,
    val lastFee3Hex: String? = null,
    val lastFee3Time: Instant? = null,
    val hexLog: List<HexMonitorEntry> = emptyList(),
    val activeServiceUuid: String = Kw19bProtocol.SERVICE_FEEA_UUID.toString(),
    val activeCharacteristicUuid: String = Kw19bProtocol.CHAR_FEE3_VITALS_UUID.toString(),
    val intervalMinutes: Int = 5,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)
