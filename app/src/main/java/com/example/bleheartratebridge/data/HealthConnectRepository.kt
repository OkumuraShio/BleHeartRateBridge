package com.example.bleheartratebridge.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class HealthConnectSnapshot(
    val lastBpm: Int? = null,
    val lastBpmTime: Instant? = null,
    val lastSpo2Percent: Int? = null,
    val lastSpo2Time: Instant? = null,
    val lastSystolicMmHg: Int? = null,
    val lastDiastolicMmHg: Int? = null,
    val lastBpTime: Instant? = null,
    val todaySteps: Long? = null,
    val todayDistanceMeters: Double? = null,
    val todayCaloriesKcal: Double? = null,
    val lastSleepDurationMinutes: Long? = null
)

/**
 * Repositorio para leer y escribir métricas del KW19-B en Google Health / Health Connect.
 *
 * CRÍTICO: Todos los registros usan exclusivamente `Metadata.autoRecorded(device = Device(...))`.
 */
class HealthConnectRepository(private val context: Context) {

    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(BloodPressureRecord::class),
        HealthPermission.getWritePermission(BloodPressureRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getWritePermission(DistanceRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class)
    )

    private val client: HealthConnectClient?
        get() = if (checkAvailability() == HealthConnectStatus.AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }

    private fun watchDevice(deviceName: String?): Device = Device(
        type = Device.TYPE_WATCH,
        manufacturer = "KW19-B",
        model = deviceName?.takeIf { it.isNotBlank() } ?: Kw19bProtocol.DEFAULT_DEVICE_NAME
    )

    private fun autoMetadata(deviceName: String?): Metadata =
        Metadata.autoRecorded(device = watchDevice(deviceName))

    fun checkAvailability(): HealthConnectStatus {
        return when (HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE_NAME)) {
            HealthConnectClient.SDK_AVAILABLE -> HealthConnectStatus.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                HealthConnectStatus.UPDATE_REQUIRED
            else -> HealthConnectStatus.UNAVAILABLE
        }
    }

    suspend fun hasAllPermissions(): Boolean {
        val hc = client ?: return false
        return runCatching {
            val granted = hc.permissionController.getGrantedPermissions()
            granted.containsAll(requiredPermissions)
        }.getOrDefault(false)
    }

    suspend fun writeHeartRate(
        bpm: Int,
        timestamp: Instant = Instant.now(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        require(bpm in 1..300) { "BPM fuera de rango válido: $bpm" }
        val hc = client ?: error("Health Connect no está disponible.")
        ensureWritePermission(hc, HeartRateRecord::class, "frecuencia cardíaca")

        val zoneOffset = ZoneId.systemDefault().rules.getOffset(timestamp)
        val record = HeartRateRecord(
            startTime = timestamp,
            startZoneOffset = zoneOffset,
            endTime = timestamp.plusSeconds(1),
            endZoneOffset = zoneOffset,
            samples = listOf(
                HeartRateRecord.Sample(
                    time = timestamp,
                    beatsPerMinute = bpm.toLong()
                )
            ),
            metadata = autoMetadata(deviceName)
        )
        hc.insertRecords(listOf(record))
        timestamp
    }

    suspend fun writeOxygenSaturation(
        spo2Percent: Int,
        timestamp: Instant = Instant.now(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        require(spo2Percent in 1..100) { "SpO₂ fuera de rango válido: $spo2Percent" }
        val hc = client ?: error("Health Connect no está disponible.")
        ensureWritePermission(hc, OxygenSaturationRecord::class, "SpO₂")

        val zoneOffset = ZoneId.systemDefault().rules.getOffset(timestamp)
        val record = OxygenSaturationRecord(
            time = timestamp,
            zoneOffset = zoneOffset,
            percentage = Percentage(spo2Percent.toDouble()),
            metadata = autoMetadata(deviceName)
        )
        hc.insertRecords(listOf(record))
        timestamp
    }

    suspend fun writeBloodPressure(
        systolicMmHg: Int,
        diastolicMmHg: Int,
        timestamp: Instant = Instant.now(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        require(systolicMmHg in 20..300 && diastolicMmHg in 10..200) {
            "Presión arterial fuera de rango válido: $systolicMmHg/$diastolicMmHg"
        }
        val hc = client ?: error("Health Connect no está disponible.")
        ensureWritePermission(hc, BloodPressureRecord::class, "presión arterial")

        val zoneOffset = ZoneId.systemDefault().rules.getOffset(timestamp)
        val record = BloodPressureRecord(
            time = timestamp,
            zoneOffset = zoneOffset,
            systolic = Pressure.millimetersOfMercury(systolicMmHg.toDouble()),
            diastolic = Pressure.millimetersOfMercury(diastolicMmHg.toDouble()),
            bodyPosition = BloodPressureRecord.BODY_POSITION_UNKNOWN,
            measurementLocation = BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST,
            metadata = autoMetadata(deviceName)
        )
        hc.insertRecords(listOf(record))
        timestamp
    }

    suspend fun writeActivityDeltas(
        deltaSteps: Int,
        deltaDistanceMeters: Int,
        deltaCaloriesKcal: Int,
        endTime: Instant = Instant.now(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        val hc = client ?: error("Health Connect no está disponible.")
        val granted = hc.permissionController.getGrantedPermissions()
        val zoneOffset = ZoneId.systemDefault().rules.getOffset(endTime)
        val startTime = endTime.minusSeconds(60)
        val recordsToInsert = mutableListOf<androidx.health.connect.client.records.Record>()

        if (deltaSteps > 0 &&
            granted.contains(HealthPermission.getWritePermission(StepsRecord::class))
        ) {
            recordsToInsert.add(
                StepsRecord(
                    count = deltaSteps.toLong(),
                    startTime = startTime,
                    startZoneOffset = zoneOffset,
                    endTime = endTime,
                    endZoneOffset = zoneOffset,
                    metadata = autoMetadata(deviceName)
                )
            )
        }

        if (deltaDistanceMeters > 0 &&
            granted.contains(HealthPermission.getWritePermission(DistanceRecord::class))
        ) {
            recordsToInsert.add(
                DistanceRecord(
                    distance = Length.meters(deltaDistanceMeters.toDouble()),
                    startTime = startTime,
                    startZoneOffset = zoneOffset,
                    endTime = endTime,
                    endZoneOffset = zoneOffset,
                    metadata = autoMetadata(deviceName)
                )
            )
        }

        if (deltaCaloriesKcal > 0 &&
            granted.contains(HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class))
        ) {
            recordsToInsert.add(
                TotalCaloriesBurnedRecord(
                    energy = Energy.kilocalories(deltaCaloriesKcal.toDouble()),
                    startTime = startTime,
                    startZoneOffset = zoneOffset,
                    endTime = endTime,
                    endZoneOffset = zoneOffset,
                    metadata = autoMetadata(deviceName)
                )
            )
        }

        if (recordsToInsert.isNotEmpty()) {
            hc.insertRecords(recordsToInsert)
        }
        endTime
    }

    suspend fun writeSleepSession(
        startTime: Instant,
        endTime: Instant,
        stages: List<SleepSessionRecord.Stage> = emptyList(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        require(startTime.isBefore(endTime)) { "startTime debe ser anterior a endTime." }
        val hc = client ?: error("Health Connect no está disponible.")
        ensureWritePermission(hc, SleepSessionRecord::class, "sueño")

        val zone = ZoneId.systemDefault().rules
        val record = SleepSessionRecord(
            startTime = startTime,
            startZoneOffset = zone.getOffset(startTime),
            endTime = endTime,
            endZoneOffset = zone.getOffset(endTime),
            stages = stages,
            metadata = autoMetadata(deviceName)
        )
        hc.insertRecords(listOf(record))
        endTime
    }

    suspend fun readSnapshot(): Result<HealthConnectSnapshot> = runCatching {
        val hc = client ?: return@runCatching HealthConnectSnapshot()
        val granted = hc.permissionController.getGrantedPermissions()
        val now = Instant.now()
        val startOfDay = LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
        val last24h = TimeRangeFilter.between(now.minus(24, ChronoUnit.HOURS), now.plus(1, ChronoUnit.MINUTES))
        val todayRange = TimeRangeFilter.between(startOfDay, now.plus(1, ChronoUnit.MINUTES))

        val latestHr = if (granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = HeartRateRecord::class,
                        timeRangeFilter = last24h,
                        ascendingOrder = false,
                        pageSize = 10
                    )
                ).records.flatMap { it.samples }.maxByOrNull { it.time }
            }.getOrNull()
        } else null

        val latestSpo2 = if (granted.contains(HealthPermission.getReadPermission(OxygenSaturationRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = OxygenSaturationRecord::class,
                        timeRangeFilter = last24h,
                        ascendingOrder = false,
                        pageSize = 5
                    )
                ).records.maxByOrNull { it.time }
            }.getOrNull()
        } else null

        val latestBp = if (granted.contains(HealthPermission.getReadPermission(BloodPressureRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = BloodPressureRecord::class,
                        timeRangeFilter = last24h,
                        ascendingOrder = false,
                        pageSize = 5
                    )
                ).records.maxByOrNull { it.time }
            }.getOrNull()
        } else null

        val todaySteps = if (granted.contains(HealthPermission.getReadPermission(StepsRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = StepsRecord::class,
                        timeRangeFilter = todayRange
                    )
                ).records.sumOf { it.count }
            }.getOrNull()
        } else null

        val todayDistance = if (granted.contains(HealthPermission.getReadPermission(DistanceRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = DistanceRecord::class,
                        timeRangeFilter = todayRange
                    )
                ).records.sumOf { it.distance.inMeters }
            }.getOrNull()
        } else null

        val todayCalories = if (granted.contains(HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = TotalCaloriesBurnedRecord::class,
                        timeRangeFilter = todayRange
                    )
                ).records.sumOf { it.energy.inKilocalories }
            }.getOrNull()
        } else null

        val lastSleepMinutes = if (granted.contains(HealthPermission.getReadPermission(SleepSessionRecord::class))) {
            runCatching {
                hc.readRecords(
                    ReadRecordsRequest(
                        recordType = SleepSessionRecord::class,
                        timeRangeFilter = last24h,
                        ascendingOrder = false,
                        pageSize = 1
                    )
                ).records.firstOrNull()?.let { session ->
                    Duration.between(session.startTime, session.endTime).toMinutes()
                }
            }.getOrNull()
        } else null

        HealthConnectSnapshot(
            lastBpm = latestHr?.beatsPerMinute?.toInt(),
            lastBpmTime = latestHr?.time,
            lastSpo2Percent = latestSpo2?.percentage?.value?.toInt(),
            lastSpo2Time = latestSpo2?.time,
            lastSystolicMmHg = latestBp?.systolic?.inMillimetersOfMercury?.toInt(),
            lastDiastolicMmHg = latestBp?.diastolic?.inMillimetersOfMercury?.toInt(),
            lastBpTime = latestBp?.time,
            todaySteps = todaySteps,
            todayDistanceMeters = todayDistance,
            todayCaloriesKcal = todayCalories,
            lastSleepDurationMinutes = lastSleepMinutes
        )
    }

    private suspend fun <T : androidx.health.connect.client.records.Record> ensureWritePermission(
        hc: HealthConnectClient,
        recordClass: kotlin.reflect.KClass<T>,
        label: String
    ) {
        val granted = hc.permissionController.getGrantedPermissions()
        if (!granted.contains(HealthPermission.getWritePermission(recordClass))) {
            error("Falta permiso de escritura para $label en Health Connect.")
        }
    }

    fun getInstallOrUpdateIntent(): Intent {
        val uriString =
            "market://details?id=$PROVIDER_PACKAGE_NAME&url=healthconnect%3A%2F%2Fonboarding"
        return Intent(Intent.ACTION_VIEW).apply {
            setPackage("com.android.vending")
            data = Uri.parse(uriString)
            putExtra("overlay", true)
            putExtra("callerId", context.packageName)
        }
    }

    companion object {
        const val PROVIDER_PACKAGE_NAME = "com.google.android.apps.healthdata"
    }
}
