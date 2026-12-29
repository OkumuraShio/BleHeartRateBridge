package com.example.bleheartratebridge.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.bleheartratebridge.BleHeartRateApp
import com.example.bleheartratebridge.data.BleConstants
import com.example.bleheartratebridge.data.BleHeartRateManager
import com.example.bleheartratebridge.data.BridgeConfig
import com.example.bleheartratebridge.data.BridgeRuntimeState
import com.example.bleheartratebridge.data.HealthConnectStatus
import com.example.bleheartratebridge.data.ScannedBleDevice
import com.example.bleheartratebridge.service.HeartRateSyncService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

data class HealthConnectUiState(
    val status: HealthConnectStatus = HealthConnectStatus.UNAVAILABLE,
    val hasPermissions: Boolean = false,
    val storedLastBpm: Int? = null,
    val storedLastTime: Instant? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as BleHeartRateApp
    private val preferences = app.userPreferences
    private val healthConnectRepository = app.healthConnectRepository
    private val scannerManager = BleHeartRateManager(application)

    val config: StateFlow<BridgeConfig> = preferences.configFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = BridgeConfig()
        )

    val runtimeState: StateFlow<BridgeRuntimeState> = HeartRateSyncService.runtimeState

    val isScanning: StateFlow<Boolean> = scannerManager.isScanning
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = scannerManager.scannedDevices

    private val _scannerError = MutableStateFlow<String?>(null)
    val scannerError: StateFlow<String?> = _scannerError.asStateFlow()

    private val _healthConnectState = MutableStateFlow(HealthConnectUiState())
    val healthConnectState: StateFlow<HealthConnectUiState> = _healthConnectState.asStateFlow()

    val requiredHealthPermissions: Set<String>
        get() = healthConnectRepository.requiredPermissions

    init {
        viewModelScope.launch {
            scannerManager.errorEvents.collect { error ->
                _scannerError.value = error
            }
        }
        refreshHealthConnectStatus()
    }

    fun refreshHealthConnectStatus() {
        viewModelScope.launch {
            val availability = healthConnectRepository.checkAvailability()
            val hasPerms = if (availability == HealthConnectStatus.AVAILABLE) {
                healthConnectRepository.hasAllPermissions()
            } else {
                false
            }
            val latestStored = if (hasPerms) {
                healthConnectRepository.readLatestHeartRate().getOrNull()
            } else {
                null
            }

            _healthConnectState.update {
                it.copy(
                    status = availability,
                    hasPermissions = hasPerms,
                    storedLastBpm = latestStored?.bpm,
                    storedLastTime = latestStored?.time
                )
            }
        }
    }

    fun getHealthConnectInstallIntent() = healthConnectRepository.getInstallOrUpdateIntent()

    fun updateIntervalMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(1, 60)
        viewModelScope.launch {
            preferences.setIntervalMinutes(clamped)
            HeartRateSyncService.updateInterval(getApplication(), clamped)
        }
    }

    fun startBleScan() {
        _scannerError.value = null
        val targetUuid = BleConstants.parseUuidOrNull(config.value.serviceUuid)
            ?: BleConstants.HEART_RATE_SERVICE_UUID
        scannerManager.startScan(targetUuid)
    }

    fun stopBleScan() {
        scannerManager.stopScan()
    }

    fun isBluetoothEnabled(): Boolean = scannerManager.isBluetoothEnabled()

    fun saveCustomUuids(serviceUuidRaw: String, characteristicUuidRaw: String): String? {
        val parsedService = BleConstants.parseUuidOrNull(serviceUuidRaw)
            ?: return "UUID de servicio inválido. Usa formato 180D o UUID de 128 bits."
        val parsedChar = BleConstants.parseUuidOrNull(characteristicUuidRaw)
            ?: return "UUID de característica inválido. Usa formato 2A37 o UUID de 128 bits."

        viewModelScope.launch {
            preferences.setCustomUuids(parsedService.toString(), parsedChar.toString())
        }
        return null
    }

    fun resetUuidsToStandard() {
        viewModelScope.launch {
            preferences.resetUuidsToStandard()
        }
    }

    fun connectToDevice(device: ScannedBleDevice) {
        stopBleScan()
        val currentConfig = config.value
        viewModelScope.launch {
            preferences.setLastDevice(device.address, device.name)
            HeartRateSyncService.startAndConnect(
                context = getApplication(),
                deviceAddress = device.address,
                deviceName = device.name,
                serviceUuid = currentConfig.serviceUuid,
                characteristicUuid = currentConfig.characteristicUuid,
                intervalMinutes = currentConfig.intervalMinutes
            )
        }
    }

    fun startOrReconnectService() {
        val currentConfig = config.value
        HeartRateSyncService.startAndConnect(
            context = getApplication(),
            deviceAddress = currentConfig.lastDeviceAddress,
            deviceName = currentConfig.lastDeviceName,
            serviceUuid = currentConfig.serviceUuid,
            characteristicUuid = currentConfig.characteristicUuid,
            intervalMinutes = currentConfig.intervalMinutes
        )
    }

    fun stopService() {
        HeartRateSyncService.stop(getApplication())
    }

    fun measureAndSyncNow() {
        val currentConfig = config.value
        val state = runtimeState.value
        if (!state.isServiceRunning) {
            // startAndConnect ya establece awaitingSync = true y sincroniza al recibir el primer BPM.
            HeartRateSyncService.startAndConnect(
                context = getApplication(),
                deviceAddress = currentConfig.lastDeviceAddress,
                deviceName = currentConfig.lastDeviceName,
                serviceUuid = currentConfig.serviceUuid,
                characteristicUuid = currentConfig.characteristicUuid,
                intervalMinutes = currentConfig.intervalMinutes
            )
        } else {
            HeartRateSyncService.measureAndSyncNow(getApplication())
        }
    }

    fun clearScannerError() {
        _scannerError.value = null
    }

    override fun onCleared() {
        scannerManager.release()
        super.onCleared()
    }
}
