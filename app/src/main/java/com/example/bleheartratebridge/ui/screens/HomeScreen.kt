package com.example.bleheartratebridge.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.bleheartratebridge.data.BridgeConfig
import com.example.bleheartratebridge.data.BridgeRuntimeState
import com.example.bleheartratebridge.data.ConnectionState
import com.example.bleheartratebridge.data.HealthConnectStatus
import com.example.bleheartratebridge.ui.HealthConnectUiState
import com.example.bleheartratebridge.ui.components.IntervalPickerCard
import com.example.bleheartratebridge.ui.theme.HealthTeal
import com.example.bleheartratebridge.ui.theme.StatusAmber
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    config: BridgeConfig,
    runtimeState: BridgeRuntimeState,
    healthConnectState: HealthConnectUiState,
    onOpenScanner: () -> Unit,
    onIntervalChange: (Int) -> Unit,
    onMeasureAndSyncNow: () -> Unit,
    onToggleService: () -> Unit,
    onRequestHealthPermissions: () -> Unit,
    onInstallOrUpdateHealthConnect: () -> Unit,
    onRefreshHealthStatus: () -> Unit
) {
    val displayedBpm = runtimeState.latestBpm ?: healthConnectState.storedLastBpm
    val displayedSyncTime = runtimeState.lastSyncTime ?: healthConnectState.storedLastTime
    val hasWatchConfigured = !config.lastDeviceAddress.isNullOrBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("BLE HR Bridge") },
                actions = {
                    TextButton(onClick = onOpenScanner) {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reloj BLE")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Tarjeta de estado de conexión del smartwatch BLE
            ConnectionStatusCard(
                connectionState = runtimeState.connectionState,
                deviceName = runtimeState.connectedDeviceName ?: config.lastDeviceName,
                deviceAddress = runtimeState.connectedDeviceAddress ?: config.lastDeviceAddress,
                serviceUuid = config.serviceUuid,
                characteristicUuid = config.characteristicUuid,
                onOpenScanner = onOpenScanner
            )

            // 2. Estado de Health Connect / solicitud de permisos
            HealthConnectStatusCard(
                state = healthConnectState,
                onRequestPermissions = onRequestHealthPermissions,
                onInstallOrUpdate = onInstallOrUpdateHealthConnect,
                onRefresh = onRefreshHealthStatus
            )

            // 3. Lectura principal: Último BPM y hora de última sincronización exitosa
            HeartRateSummaryCard(
                bpm = displayedBpm,
                latestReadingTime = runtimeState.latestReadingTime,
                lastSyncTime = displayedSyncTime,
                lastSyncedBpm = runtimeState.lastSyncedBpm ?: healthConnectState.storedLastBpm,
                nextSyncTime = runtimeState.nextScheduledSyncTime,
                isConnected = runtimeState.connectionState == ConnectionState.CONNECTED,
                isMeasuring = runtimeState.isMeasuringNow
            )

            // 4. Botón principal: "Medir y sincronizar ahora"
            Button(
                onClick = {
                    if (!hasWatchConfigured) {
                        onOpenScanner()
                    } else if (!healthConnectState.hasPermissions &&
                        healthConnectState.status == HealthConnectStatus.AVAILABLE
                    ) {
                        onRequestHealthPermissions()
                    } else {
                        onMeasureAndSyncNow()
                    }
                },
                enabled = !runtimeState.isMeasuringNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                if (runtimeState.isMeasuringNow) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Midiendo y sincronizando…")
                } else {
                    Icon(Icons.Rounded.Sync, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (hasWatchConfigured) {
                            "Medir y sincronizar ahora"
                        } else {
                            "Buscar smartwatch BLE"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            // 5. Botón secundario para iniciar / detener el ForegroundService
            if (hasWatchConfigured) {
                OutlinedButton(
                    onClick = onToggleService,
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (runtimeState.isServiceRunning) {
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    } else {
                        ButtonDefaults.outlinedButtonColors()
                    }
                ) {
                    Icon(
                        imageVector = if (runtimeState.isServiceRunning) {
                            Icons.Rounded.Stop
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (runtimeState.isServiceRunning) {
                            "Detener monitoreo en segundo plano"
                        } else {
                            "Iniciar monitoreo en segundo plano"
                        }
                    )
                }
            }

            // 6. Control numérico de intervalo (1 a 60 minutos)
            IntervalPickerCard(
                intervalMinutes = config.intervalMinutes,
                onIntervalChange = onIntervalChange
            )

            // 7. Mensajes de estado o error
            runtimeState.errorMessage?.let { error ->
                MessageBanner(text = error, isError = true)
            } ?: runtimeState.statusMessage?.let { info ->
                MessageBanner(text = info, isError = false)
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ConnectionStatusCard(
    connectionState: ConnectionState,
    deviceName: String?,
    deviceAddress: String?,
    serviceUuid: String,
    characteristicUuid: String,
    onOpenScanner: () -> Unit
) {
    val (icon, tint) = when (connectionState) {
        ConnectionState.CONNECTED -> Icons.Rounded.BluetoothConnected to HealthTeal
        ConnectionState.CONNECTING,
        ConnectionState.DISCOVERING_SERVICES,
        ConnectionState.RECONNECTING -> Icons.Rounded.Bluetooth to StatusAmber
        ConnectionState.ERROR -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
        ConnectionState.DISCONNECTED -> Icons.Rounded.BluetoothDisabled to MaterialTheme.colorScheme.onSurfaceVariant
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = tint)
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = connectionState.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = tint
                )
                Text(
                    text = deviceName ?: "Ningún reloj seleccionado",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!deviceAddress.isNullOrBlank()) {
                    Text(
                        text = "$deviceAddress · ${shortUuid(serviceUuid)}/${shortUuid(characteristicUuid)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FilledTonalButton(onClick = onOpenScanner) {
                Text(if (deviceAddress.isNullOrBlank()) "Buscar" else "Cambiar")
            }
        }
    }
}

@Composable
private fun HealthConnectStatusCard(
    state: HealthConnectUiState,
    onRequestPermissions: () -> Unit,
    onInstallOrUpdate: () -> Unit,
    onRefresh: () -> Unit
) {
    val isReady = state.status == HealthConnectStatus.AVAILABLE && state.hasPermissions
    val containerColor = if (isReady) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = containerColor,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isReady) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (isReady) HealthTeal else MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        state.status == HealthConnectStatus.UNAVAILABLE ->
                            "Health Connect no disponible"
                        state.status == HealthConnectStatus.UPDATE_REQUIRED ->
                            "Actualización de Health Connect requerida"
                        state.hasPermissions ->
                            "Health Connect conectado (lectura y escritura)"
                        else ->
                            "Faltan permisos de Health Connect"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }

            when {
                state.status != HealthConnectStatus.AVAILABLE -> {
                    TextButton(onClick = onInstallOrUpdate) {
                        Text("Instalar")
                    }
                }
                !state.hasPermissions -> {
                    TextButton(onClick = onRequestPermissions) {
                        Text("Conceder")
                    }
                }
                else -> {
                    TextButton(onClick = onRefresh) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Actualizar estado de Health Connect",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeartRateSummaryCard(
    bpm: Int?,
    latestReadingTime: Instant?,
    lastSyncTime: Instant?,
    lastSyncedBpm: Int?,
    nextSyncTime: Instant?,
    isConnected: Boolean,
    isMeasuring: Boolean
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isConnected || isMeasuring) 1.15f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "heartScale"
    )

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(28.dp)
                        .scale(pulseScale)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Último BPM registrado",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = bpm?.toString() ?: "--",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "BPM",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            if (latestReadingTime != null) {
                Text(
                    text = "Lectura BLE: ${formatInstant(latestReadingTime)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = MaterialTheme.shapes.small
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Última sincronización en Health Connect:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (lastSyncTime != null) {
                            val bpmSuffix = lastSyncedBpm?.let { " ($it BPM)" } ?: ""
                            "${formatInstant(lastSyncTime)}$bpmSuffix"
                        } else {
                            "Aún no hay registros sincronizados"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (nextSyncTime != null) {
                        Text(
                            text = "Próxima lectura automática: ${formatInstant(nextSyncTime)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = HealthTeal
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBanner(text: String, isError: Boolean) {
    val bg = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
    }
    val fg = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = bg,
        shape = MaterialTheme.shapes.medium
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(12.dp)
        )
    }
}

private fun formatInstant(instant: Instant): String =
    DATE_TIME_FORMATTER.format(instant.atZone(ZoneId.systemDefault()))

private fun shortUuid(uuid: String): String {
    return if (uuid.startsWith("0000") && uuid.endsWith("-0000-1000-8000-00805f9b34fb")) {
        "0x${uuid.substring(4, 8).uppercase()}"
    } else {
        uuid.take(8)
    }
}
