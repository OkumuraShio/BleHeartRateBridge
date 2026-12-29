package com.example.bleheartratebridge.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.bleheartratebridge.BleHeartRateApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Reinicia automáticamente el ForegroundService de reconexión BLE con el KW19-B
 * después de reiniciar el teléfono o actualizar la app.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val pendingResult = goAsync()
        val app = context.applicationContext as? BleHeartRateApp
        if (app == null) {
            pendingResult.finish()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val config = app.userPreferences.getConfig()
                if (config.autoReconnectOnBoot && !config.lastDeviceAddress.isNullOrBlank()) {
                    Log.i(TAG, "Reanudando monitoreo BLE tras $action para ${config.lastDeviceAddress}")
                    HeartRateSyncService.startAndConnect(
                        context = context.applicationContext,
                        deviceAddress = config.lastDeviceAddress,
                        deviceName = config.lastDeviceName,
                        serviceUuid = config.serviceUuid,
                        characteristicUuid = config.characteristicUuid,
                        intervalMinutes = config.intervalMinutes
                    )
                }
            }.onFailure { error ->
                Log.e(TAG, "No se pudo reiniciar HeartRateSyncService tras boot", error)
            }
            pendingResult.finish()
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}
