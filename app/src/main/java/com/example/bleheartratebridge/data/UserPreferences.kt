package com.example.bleheartratebridge.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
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
        val AUTO_RECONNECT_ON_BOOT = booleanPreferencesKey("auto_reconnect_on_boot")

        val BASELINE_DATE = stringPreferencesKey("baseline_date")
        val BASELINE_STEPS = intPreferencesKey("baseline_steps")
        val BASELINE_DISTANCE_METERS = intPreferencesKey("baseline_distance_meters")
        val BASELINE_CALORIES_KCAL = intPreferencesKey("baseline_calories_kcal")
    }

    val configFlow: Flow<BridgeConfig> = context.dataStore.data.map { prefs ->
        BridgeConfig(
            intervalMinutes = (prefs[Keys.INTERVAL_MINUTES] ?: 5).coerceIn(1, 60),
            lastDeviceAddress = prefs[Keys.LAST_DEVICE_ADDRESS] ?: Kw19bProtocol.DEFAULT_DEVICE_MAC,
            lastDeviceName = prefs[Keys.LAST_DEVICE_NAME] ?: Kw19bProtocol.DEFAULT_DEVICE_NAME,
            serviceUuid = prefs[Keys.SERVICE_UUID]
                ?: Kw19bProtocol.SERVICE_FEEA_UUID.toString(),
            characteristicUuid = prefs[Keys.CHARACTERISTIC_UUID]
                ?: Kw19bProtocol.CHAR_FEE3_VITALS_UUID.toString(),
            autoReconnectOnBoot = prefs[Keys.AUTO_RECONNECT_ON_BOOT] ?: true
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

    suspend fun setCustomUuids(serviceUuid: String, characteristicUuid: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVICE_UUID] = serviceUuid.trim()
            prefs[Keys.CHARACTERISTIC_UUID] = characteristicUuid.trim()
        }
    }

    suspend fun resetUuidsToKw19b() {
        setCustomUuids(
            Kw19bProtocol.SERVICE_FEEA_UUID.toString(),
            Kw19bProtocol.CHAR_FEE3_VITALS_UUID.toString()
        )
    }

    suspend fun setAutoReconnectOnBoot(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTO_RECONNECT_ON_BOOT] = enabled
        }
    }

    suspend fun getDailyBaseline(): DailySyncBaseline {
        val prefs = context.dataStore.data.first()
        return DailySyncBaseline(
            dateIso = prefs[Keys.BASELINE_DATE].orEmpty(),
            steps = prefs[Keys.BASELINE_STEPS] ?: 0,
            distanceMeters = prefs[Keys.BASELINE_DISTANCE_METERS] ?: 0,
            caloriesKcal = prefs[Keys.BASELINE_CALORIES_KCAL] ?: 0
        )
    }

    suspend fun saveDailyBaseline(baseline: DailySyncBaseline) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BASELINE_DATE] = baseline.dateIso
            prefs[Keys.BASELINE_STEPS] = baseline.steps
            prefs[Keys.BASELINE_DISTANCE_METERS] = baseline.distanceMeters
            prefs[Keys.BASELINE_CALORIES_KCAL] = baseline.caloriesKcal
        }
    }
}
