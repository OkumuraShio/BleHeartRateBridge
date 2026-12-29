package com.example.bleheartratebridge

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.example.bleheartratebridge.data.HealthConnectRepository
import com.example.bleheartratebridge.data.UserPreferences
import com.example.bleheartratebridge.service.HeartRateSyncService

class BleHeartRateApp : Application() {

    lateinit var userPreferences: UserPreferences
        private set

    lateinit var healthConnectRepository: HealthConnectRepository
        private set

    override fun onCreate() {
        super.onCreate()
        userPreferences = UserPreferences(this)
        healthConnectRepository = HealthConnectRepository(this)
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                HeartRateSyncService.NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }
}
