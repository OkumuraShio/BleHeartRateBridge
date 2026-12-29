package com.example.bleheartratebridge.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "ble_hr_bridge_prefs")

class UserPreferences(private val context: Context) {

    private object Keys {
        val INTERVAL_MINUTES = intPreferencesKey("interval_minutes")
        val LAST_DEVICE_ADDRESS = stringPreferencesKey("last_device_address")
        val LAST_DEVICE_NAME = stringPreferencesKey("last_device_name")
        val SERVICE_UUID = stringPreferencesKey("service_uuid")
        val CHARACTERISTIC_UUID = stringPreferencesKey("characteristic_uuid")
    }

    val configFlow: Flow<BridgeConfig> = context.dataStore.data.map { prefs ->
        BridgeConfig(
            intervalMinutes = (prefs[Keys.INTERVAL_MINUTES] ?: 5).coerceIn(1, 60),
            lastDeviceAddress = prefs[Keys.LAST_DEVICE_ADDRESS],
            lastDeviceName = prefs[Keys.LAST_DEVICE_NAME],
            serviceUuid = prefs[Keys.SERVICE_UUID]
                ?: BleConstants.HEART_RATE_SERVICE_UUID.toString(),
            characteristicUuid = prefs[Keys.CHARACTERISTIC_UUID]
                ?: BleConstants.HEART_RATE_MEASUREMENT_UUID.toString()
        )
    }

    suspend fun getConfig(): BridgeConfig = configFlow.first()

    suspend fun setIntervalMinutes(minutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.INTERVAL_MINUTES] = minutes.coerceIn(1, 60)
        }
    }

    suspend fun setLastDevice(address: String, name: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LAST_DEVICE_ADDRESS] = address
            prefs[Keys.LAST_DEVICE_NAME] = name
        }
    }

    suspend fun clearLastDevice() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.LAST_DEVICE_ADDRESS)
            prefs.remove(Keys.LAST_DEVICE_NAME)
        }
    }

    suspend fun setCustomUuids(serviceUuid: String, characteristicUuid: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVICE_UUID] = serviceUuid.trim()
            prefs[Keys.CHARACTERISTIC_UUID] = characteristicUuid.trim()
        }
    }

    suspend fun resetUuidsToStandard() {
        setCustomUuids(
            BleConstants.HEART_RATE_SERVICE_UUID.toString(),
            BleConstants.HEART_RATE_MEASUREMENT_UUID.toString()
        )
    }
}
