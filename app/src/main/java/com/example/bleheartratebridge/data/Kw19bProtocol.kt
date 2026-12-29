package com.example.bleheartratebridge.data

import java.util.UUID

/**
 * Constantes y decodificadores del protocolo BLE propietario del smartwatch KW19-B.
 */
object Kw19bProtocol {
    const val DEFAULT_DEVICE_NAME = "KW19-B"
    const val DEFAULT_DEVICE_MAC = "FF:C0:CC:19:25:C3"

    // Servicio propietario KW19-B
    const val SERVICE_FEEA_SHORT = "FEEA"
    val SERVICE_FEEA_UUID: UUID = UUID.fromString("0000feea-0000-1000-8000-00805f9b34fb")
    val CHAR_FEE1_ACTIVITY_UUID: UUID = UUID.fromString("0000fee1-0000-1000-8000-00805f9b34fb") // NOTIFY, READ
    val CHAR_FEE2_COMMAND_UUID: UUID = UUID.fromString("0000fee2-0000-1000-8000-00805f9b34fb")  // WRITE (handle 0x003a)
    val CHAR_FEE3_VITALS_UUID: UUID = UUID.fromString("0000fee3-0000-1000-8000-00805f9b34fb")   // NOTIFY

    // Servicio estándar de batería
    val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val BATTERY_LEVEL_CHAR_UUID: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    // Encabezado fijo de paquetes de respuesta en 0xFEE3
    private const val HEADER_0 = 0xFE
    private const val HEADER_1 = 0xEA
    private const val HEADER_2 = 0x10

    // IDs de comando en byte 4 de 0xFEE3
    const val CMD_HEART_RATE = 0x6D
    const val CMD_SPO2_BP = 0x69
    const val CMD_EXTRA_6B = 0x6B
    const val CMD_HISTORY_33 = 0x33
    const val CMD_SLEEP_B6 = 0xB6
    const val CMD_STATUS_64 = 0x64
    const val CMD_STATUS_29 = 0x29

    // Retraso recomendado entre comandos enviados en secuencia por 0xFEE2
    const val COMMAND_DELAY_MS = 150L
    const val HR_MEASUREMENT_TIMEOUT_MS = 15_000L
    const val SPO2_BP_MEASUREMENT_TIMEOUT_MS = 20_000L

    // Comandos reales capturados con tshark para encender/apagar sensores (escribir en 0xFEE2)
    val CMD_START_HEART_RATE: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x6D, 0xFF.toByte())
    val CMD_STOP_HEART_RATE: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x6D, 0x00)

    val CMD_START_SPO2_BP: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x08, 0x69, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
    val CMD_STOP_SPO2_BP: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x08, 0x69, 0x00, 0x00, 0x00)

    val CMD_START_EXTRA_6B: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x6B, 0xFF.toByte())
    val CMD_STOP_EXTRA_6B: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x6B, 0x00)

    // Comandos ping/confirmación
    val CMD_PING_FA: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x05, 0xFA.toByte())
    val CMD_PING_29: ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x05, 0x29)

    /**
     * Secuencia real capturada con tshark para solicitar historial y sueño en 0xFEE2.
     */
    val HISTORY_AND_SLEEP_COMMANDS: List<ByteArray> = listOf(
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x33, 0x02),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x33, 0x03),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x06, 0x33, 0x04),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x07, 0xB6.toByte(), 0x00, 0x02),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x07, 0xB6.toByte(), 0x01, 0x02),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x07, 0xB6.toByte(), 0x00, 0x03),
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x10, 0x07, 0xB6.toByte(), 0x01, 0x03),
        CMD_PING_FA,
        CMD_PING_29
    )

    /**
     * Comando de lectura/estado para solicitar última sincronización en 0xFEE2.
     */
    val REQUEST_STATUS_COMMAND: ByteArray = CMD_PING_29

    /**
     * Decodifica el paquete de 9 bytes de actividad diaria en tiempo real desde 0xFEE1.
     *
     * Ejemplo real: `23-00-00-1C-00-00-01-00-00`
     * - Bytes 0..2 (UInt24 LE): pasos (35)
     * - Bytes 3..5 (UInt24 LE): distancia en metros (28 m)
     * - Bytes 6..8 (UInt24 LE): calorías activas en kcal (1 kcal)
     *
     * Devuelve null si el paquete tiene menos de 9 bytes o si los 9 bytes son `00`.
     */
    fun parseDailyActivity(data: ByteArray): DailyActivity? {
        if (data.size < 9) return null
        val allZero = (0 until 9).all { data[it].toInt() == 0 }
        if (allZero) return null

        val steps = readUInt24LE(data, 0)
        val distanceMeters = readUInt24LE(data, 3)
        val caloriesKcal = readUInt24LE(data, 6)

        return DailyActivity(
            steps = steps,
            distanceMeters = distanceMeters,
            caloriesKcal = caloriesKcal
        )
    }

    /**
     * Decodifica paquetes de signos vitales desde 0xFEE3 con encabezado fijo `FE EA 10`.
     *
     * - Byte 0..2: encabezado `FE EA 10`
     * - Byte 3: longitud total
     * - Byte 4: ID de comando
     *   - `0x6D` (6 bytes, ej. `FE-EA-10-06-6D-5D`): byte 5 = BPM (93)
     *   - `0x69` (8 bytes, ej. `FE-EA-10-08-69-63-8A-52`):
     *     byte 5 = SpO₂ % (99), byte 6 = sistólica mmHg (138), byte 7 = diastólica mmHg (82)
     */
    fun parseVitalsPacket(data: ByteArray): Kw19bVitalsPacket {
        if (data.size < 5) return Kw19bVitalsPacket.UnknownOrStatus(commandId = null)

        val b0 = data[0].toInt() and 0xFF
        val b1 = data[1].toInt() and 0xFF
        val b2 = data[2].toInt() and 0xFF
        if (b0 != HEADER_0 || b1 != HEADER_1 || b2 != HEADER_2) {
            return Kw19bVitalsPacket.UnknownOrStatus(commandId = null)
        }

        val totalLength = data[3].toInt() and 0xFF
        val commandId = data[4].toInt() and 0xFF

        return when (commandId) {
            CMD_HEART_RATE -> {
                if (data.size >= 6 && totalLength >= 6) {
                    val bpm = data[5].toInt() and 0xFF
                    if (bpm in 25..240) {
                        Kw19bVitalsPacket.HeartRate(bpm = bpm)
                    } else {
                        Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
                    }
                } else {
                    Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
                }
            }

            CMD_SPO2_BP -> {
                if (data.size >= 8 && totalLength >= 8) {
                    val spo2 = data[5].toInt() and 0xFF
                    val systolic = data[6].toInt() and 0xFF
                    val diastolic = data[7].toInt() and 0xFF
                    val validSpo2 = spo2 in 50..100
                    val validBp = systolic in 50..260 && diastolic in 30..180 && systolic > diastolic
                    if (validSpo2 || validBp) {
                        Kw19bVitalsPacket.OxygenAndBloodPressure(
                            spo2Percent = if (validSpo2) spo2 else null,
                            systolicMmHg = if (validBp) systolic else null,
                            diastolicMmHg = if (validBp) diastolic else null
                        )
                    } else {
                        Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
                    }
                } else {
                    Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
                }
            }

            CMD_HISTORY_33, CMD_SLEEP_B6 -> {
                // Los paquetes de estado cortos (ej. FE-EA-10-06-33-03 / 33-04) o sin payload útil
                // no se guardan automáticamente, pero se notifican para el monitor hex y estado de sueño.
                val hasPayload = data.size > 6 && !isAllZeroSlice(data, 6, data.size)
                Kw19bVitalsPacket.HistoryOrSleepPayload(
                    commandId = commandId,
                    hasNonZeroPayload = hasPayload,
                    rawHex = data.toHexString()
                )
            }

            CMD_STATUS_64, CMD_STATUS_29 -> {
                Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
            }

            else -> Kw19bVitalsPacket.UnknownOrStatus(commandId = commandId)
        }
    }

    private fun isAllZeroSlice(data: ByteArray, fromInclusive: Int, toExclusive: Int): Boolean {
        for (i in fromInclusive until toExclusive) {
            if (data[i].toInt() != 0) return false
        }
        return true
    }

    private fun readUInt24LE(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16)
    }

    fun ByteArray.toHexString(separator: String = "-"): String =
        joinToString(separator = separator) { byte ->
            "%02X".format(byte.toInt() and 0xFF)
        }
}

data class DailyActivity(
    val steps: Int,
    val distanceMeters: Int,
    val caloriesKcal: Int
)

sealed interface Kw19bVitalsPacket {
    data class HeartRate(val bpm: Int) : Kw19bVitalsPacket

    data class OxygenAndBloodPressure(
        val spo2Percent: Int?,
        val systolicMmHg: Int?,
        val diastolicMmHg: Int?
    ) : Kw19bVitalsPacket

    data class HistoryOrSleepPayload(
        val commandId: Int,
        val hasNonZeroPayload: Boolean,
        val rawHex: String
    ) : Kw19bVitalsPacket

    data class UnknownOrStatus(val commandId: Int?) : Kw19bVitalsPacket
}
