package com.example.bleheartratebridge.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class StoredHeartRateSummary(
    val bpm: Int,
    val time: Instant
)

/**
 * Repositorio para interactuar con Google Health a través de Health Connect
 * (`androidx.health.connect:connect-client`).
 */
class HealthConnectRepository(private val context: Context) {

    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class)
    )

    private val client: HealthConnectClient?
        get() = if (checkAvailability() == HealthConnectStatus.AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }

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

    /**
     * Escribe inmediatamente un valor válido de BPM como [HeartRateRecord] en Health Connect.
     */
    suspend fun writeHeartRate(
        bpm: Int,
        timestamp: Instant = Instant.now(),
        deviceName: String? = null
    ): Result<Instant> = runCatching {
        require(bpm in 1..300) { "BPM fuera de rango válido: $bpm" }

        val hc = client ?: error("Health Connect no está disponible en este dispositivo.")
        val granted = hc.permissionController.getGrantedPermissions()
        if (!granted.contains(HealthPermission.getWritePermission(HeartRateRecord::class))) {
            error("Falta el permiso de escritura de frecuencia cardíaca en Health Connect.")
        }

        val zoneOffset = ZoneId.systemDefault().rules.getOffset(timestamp)
        val endTime = timestamp.plusSeconds(1)

        val record = HeartRateRecord(
            startTime = timestamp,
            startZoneOffset = zoneOffset,
            endTime = endTime,
            endZoneOffset = zoneOffset,
            samples = listOf(
                HeartRateRecord.Sample(
                    time = timestamp,
                    beatsPerMinute = bpm.toLong()
                )
            ),
            metadata = Metadata.automaticallyRecorded(
                device = Device(
                    type = Device.TYPE_WATCH,
                    manufacturer = "BLE Generic",
                    model = deviceName?.takeIf { it.isNotBlank() } ?: "Smartwatch BLE"
                )
            )
        )

        hc.insertRecords(listOf(record))
        timestamp
    }

    /**
     * Lee el último registro de frecuencia cardíaca guardado en Health Connect
     * durante las últimas 24 horas.
     */
    suspend fun readLatestHeartRate(): Result<StoredHeartRateSummary?> = runCatching {
        val hc = client ?: return@runCatching null
        val granted = hc.permissionController.getGrantedPermissions()
        if (!granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            return@runCatching null
        }

        val now = Instant.now()
        val request = ReadRecordsRequest(
            recordType = HeartRateRecord::class,
            timeRangeFilter = TimeRangeFilter.between(
                startTime = now.minus(24, ChronoUnit.HOURS),
                endTime = now.plus(1, ChronoUnit.MINUTES)
            ),
            ascendingOrder = false,
            pageSize = 10
        )

        val response = hc.readRecords(request)
        val latestSample = response.records
            .flatMap { it.samples }
            .maxByOrNull { it.time }

        latestSample?.let {
            StoredHeartRateSummary(
                bpm = it.beatsPerMinute.toInt(),
                time = it.time
            )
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
