package com.example.bleheartratebridge.ui.screens

import android.widget.Toast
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
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.bleheartratebridge.data.BridgeConfig
import com.example.bleheartratebridge.data.BridgeRuntimeState
import com.example.bleheartratebridge.data.ConnectionState
import com.example.bleheartratebridge.data.HealthConnectStatus
import com.example.bleheartratebridge.data.HexMonitorEntry
import com.example.bleheartratebridge.ui.HealthConnectUiState
import com.example.bleheartratebridge.ui.components.IntervalPickerCard
import com.example.bleheartratebridge.ui.theme.HealthTeal
import com.example.bleheartratebridge.ui.theme.StatusAmber
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
    onMeasureHeartRateOnly: () -> Unit,
    onMeasureSpo2BpOnly: () -> Unit,
    onRequestHistoryAndSleep: () -> Unit,
    onToggleService: () -> Unit,
    onRequestHealthPermissions: () -> Unit,
    onInstallOrUpdateHealthConnect: () -> Unit,
    onRefreshHealthStatus: () -> Unit
) {
    val snapshot = healthConnectState.snapshot
    val displayedBpm = runtimeState.latestBpm ?: snapshot.lastBpm
    val displayedSpo2 = runtimeState.latestSpo2Percent ?: snapshot.lastSpo2Percent
    val displayedSys = runtimeState.latestSystolicMmHg ?: snapshot.lastSystolicMmHg
    val displayedDia = runtimeState.latestDiastolicMmHg ?: snapshot.lastDiastolicMmHg
    val displayedSteps = runtimeState.latestSteps ?: snapshot.todaySteps?.toInt()
    val displayedDistance = runtimeState.latestDistanceMeters ?: snapshot.todayDistanceMeters?.toInt()
    val displayedCalories = runtimeState.latestCaloriesKcal ?: snapshot.todayCaloriesKcal?.toInt()
    val displayedSyncTime = runtimeState.lastSyncTime ?: snapshot.lastBpmTime

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("KW19-B → Health Connect") },
                actions = {
                    TextButton(onClick = onOpenScanner) {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("BLE")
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Conexión del reloj + batería estándar (0x180F / 0x2A19)
            ConnectionAndBatteryCard(
                connectionState = runtimeState.connectionState,
                deviceName = runtimeState.connectedDeviceName ?: config.lastDeviceName,
                deviceAddress = runtimeState.connectedDeviceAddress ?: config.lastDeviceAddress,
                batteryPercent = runtimeState.batteryPercent,
                onOpenScanner = onOpenScanner
            )

            // 2. Estado de Health Connect y permisos
            HealthConnectStatusCard(
                state = healthConnectState,
                lastSyncTime = displayedSyncTime,
                nextSyncTime = runtimeState.nextScheduledSyncTime,
                onRequestPermissions = onRequestHealthPermissions,
                onInstallOrUpdate = onInstallOrUpdateHealthConnect,
                onRefresh = onRefreshHealthStatus
            )

            // 3. Tarjeta destacada: Frecuencia cardíaca
            HeartRateHeroCard(
                bpm = displayedBpm,
                readingTime = runtimeState.latestReadingTime ?: snapshot.lastBpmTime,
                isConnected = runtimeState.connectionState == ConnectionState.CONNECTED,
                isMeasuring = runtimeState.isMeasuringNow
            )

            // 4. SpO₂ y Presión Arterial
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTileCard(
                    title = "SpO₂",
                    value = displayedSpo2?.let { "$it%" } ?: "--",
                    subtitle = runtimeState.latestSpo2Time?.let { formatInstant(it) } ?: "Cmd 0x69",
                    icon = Icons.Rounded.Air,
                    accent = HealthTeal,
                    modifier = Modifier.weight(1f)
                )
                MetricTileCard(
                    title = "Presión arterial",
                    value = if (displayedSys != null && displayedDia != null) {
                        "$displayedSys/$displayedDia"
                    } else {
                        "--/--"
                    },
                    subtitle = if (displayedSys != null && displayedDia != null) {
                        "mmHg"
                    } else {
                        "Cmd 0x69"
                    },
                    icon = Icons.Rounded.MonitorHeart,
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
            }

            // 5. Actividad diaria (0xFEE1): Pasos, Distancia, Calorías
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTileCard(
                    title = "Pasos",
                    value = displayedSteps?.toString() ?: "--",
                    subtitle = "Hoy",
                    icon = Icons.Rounded.DirectionsWalk,
                    accent = Color(0xFF1565C0),
                    modifier = Modifier.weight(1f)
                )
                MetricTileCard(
                    title = "Distancia",
                    value = displayedDistance?.let { formatDistance(it) } ?: "--",
                    subtitle = "0xFEE1",
                    icon = Icons.Rounded.Route,
                    accent = Color(0xFF00838F),
                    modifier = Modifier.weight(1f)
                )
                MetricTileCard(
                    title = "Calorías",
                    value = displayedCalories?.let { "$it" } ?: "--",
                    subtitle = "kcal",
                    icon = Icons.Rounded.LocalFireDepartment,
                    accent = StatusAmber,
                    modifier = Modifier.weight(1f)
                )
            }

            // 6. Tarjeta de Sueño
            SleepCard(
                sleepDurationMinutes = snapshot.lastSleepDurationMinutes,
                sleepStatusText = runtimeState.sleepStatusText
            )

            // 7. Botones principales de acción
            Button(
                onClick = {
                    if (!healthConnectState.hasPermissions &&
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
                    .height(52.dp)
            ) {
                if (runtimeState.isMeasuringNow) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(runtimeState.measuringLabel ?: "Midiendo y sincronizando…")
                } else {
                    Icon(Icons.Rounded.Sync, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Medir y sincronizar ahora", style = MaterialTheme.typography.titleMedium)
                }
            }

            // Botones individuales opcionales para disparar cada sensor por separado
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (!healthConnectState.hasPermissions &&
                            healthConnectState.status == HealthConnectStatus.AVAILABLE
                        ) {
                            onRequestHealthPermissions()
                        } else {
                            onMeasureHeartRateOnly()
                        }
                    },
                    enabled = !runtimeState.isMeasuringNow,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Medir FC")
                }

                OutlinedButton(
                    onClick = {
                        if (!healthConnectState.hasPermissions &&
                            healthConnectState.status == HealthConnectStatus.AVAILABLE
                        ) {
                            onRequestHealthPermissions()
                        } else {
                            onMeasureSpo2BpOnly()
                        }
                    },
                    enabled = !runtimeState.isMeasuringNow,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Air,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Medir SpO₂ / Presión")
                }
            }

            FilledTonalButton(
                onClick = onRequestHistoryAndSleep,
                enabled = !runtimeState.isRequestingHistory,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                if (runtimeState.isRequestingHistory) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Enviando 9 comandos (150 ms)…")
                } else {
                    Icon(Icons.Rounded.History, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pedir historial / sueño")
                }
            }

            OutlinedButton(
                onClick = onToggleService,
                modifier = Modifier.fillMaxWidth(),
                colors = if (runtimeState.isServiceRunning) {
                    ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.outlinedButtonColors()
                }
            ) {
                Icon(
                    imageVector = if (runtimeState.isServiceRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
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

            // 8. Selector de intervalo (1 a 60 minutos)
            IntervalPickerCard(
                intervalMinutes = config.intervalMinutes,
                onIntervalChange = onIntervalChange
            )

            // 9. Mensajes de estado o error
            runtimeState.errorMessage?.let { error ->
                MessageBanner(text = error, isError = true)
            } ?: runtimeState.statusMessage?.let { info ->
                MessageBanner(text = info, isError = false)
            }

            // 10. Monitor hexadecimal en vivo (0xFEE1 y 0xFEE3) con botón Copiar
            HexMonitorCard(
                lastFee1Hex = runtimeState.lastFee1Hex,
                lastFee1Time = runtimeState.lastFee1Time,
                lastFee3Hex = runtimeState.lastFee3Hex,
                lastFee3Time = runtimeState.lastFee3Time,
                hexLog = runtimeState.hexLog
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectionAndBatteryCard(
    connectionState: ConnectionState,
    deviceName: String?,
    deviceAddress: String?,
    batteryPercent: Int?,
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
                .padding(14.dp),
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
                    text = "${deviceName ?: "KW19-B"} · ${deviceAddress ?: "--"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.BatteryStd,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if ((batteryPercent ?: 100) <= 20) {
                            MaterialTheme.colorScheme.error
                        } else {
                            HealthTeal
                        }
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = batteryPercent?.let { "Batería: $it%" } ?: "Batería: --",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            FilledTonalButton(onClick = onOpenScanner) {
                Text("Cambiar")
            }
        }
    }
}

@Composable
private fun HealthConnectStatusCard(
    state: HealthConnectUiState,
    lastSyncTime: Instant?,
    nextSyncTime: Instant?,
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
                .padding(12.dp),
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
                            "Health Connect listo (7 métricas)"
                        else ->
                            "Faltan permisos de Health Connect"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = lastSyncTime?.let { "Últ. sinc.: ${formatInstant(it)}" }
                        ?: "Sin sincronización registrada aún",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (nextSyncTime != null) {
                    Text(
                        text = "Próxima auto: ${formatInstant(nextSyncTime)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = HealthTeal
                    )
                }
            }

            when {
                state.status != HealthConnectStatus.AVAILABLE -> {
                    TextButton(onClick = onInstallOrUpdate) { Text("Instalar") }
                }
                !state.hasPermissions -> {
                    TextButton(onClick = onRequestPermissions) { Text("Conceder") }
                }
                else -> {
                    TextButton(onClick = onRefresh) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Actualizar",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeartRateHeroCard(
    bpm: Int?,
    readingTime: Instant?,
    isConnected: Boolean,
    isMeasuring: Boolean
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isConnected || isMeasuring) 1.14f else 1f,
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(24.dp)
                            .scale(pulseScale)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Frecuencia cardíaca",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = readingTime?.let { "Lectura: ${formatInstant(it)}" } ?: "Cmd 0x6D en 0xFEE3",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = bpm?.toString() ?: "--",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "BPM",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun MetricTileCard(
    title: String,
    value: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier
) {
    ElevatedCard(
        modifier = modifier,
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SleepCard(
    sleepDurationMinutes: Long?,
    sleepStatusText: String
) {
    val formattedDuration = sleepDurationMinutes?.let { mins ->
        val h = mins / 60
        val m = mins % 60
        "${h}h ${m}m"
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Bedtime,
                contentDescription = null,
                tint = Color(0xFF5E35B1),
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Sueño",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = sleepStatusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = formattedDuration ?: "--",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF5E35B1)
            )
        }
    }
}

@Composable
private fun HexMonitorCard(
    lastFee1Hex: String?,
    lastFee1Time: Instant?,
    lastFee3Hex: String?,
    lastFee3Time: Instant?,
    hexLog: List<HexMonitorEntry>
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    fun buildCopyText(): String = buildString {
        appendLine("KW19-B Monitor Hexadecimal")
        appendLine("0xFEE1 (${lastFee1Time?.let(::formatInstant) ?: "--"}): ${lastFee1Hex ?: "--"}")
        appendLine("0xFEE3 (${lastFee3Time?.let(::formatInstant) ?: "--"}): ${lastFee3Hex ?: "--"}")
        if (hexLog.isNotEmpty()) {
            appendLine("--- Historial reciente ---")
            hexLog.forEach { entry ->
                val summarySuffix = entry.summary?.let { " | $it" } ?: ""
                appendLine("[${formatInstant(entry.timestamp)}] ${entry.characteristicLabel}: ${entry.hex}$summarySuffix")
            }
        }
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Monitor hexadecimal en vivo",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(buildCopyText()))
                        Toast.makeText(context, "Paquetes hex copiados", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copiar")
                }
            }

            HexSnapshotRow(
                label = "0xFEE1 (Actividad)",
                time = lastFee1Time,
                hex = lastFee1Hex
            )
            HexSnapshotRow(
                label = "0xFEE3 (Vitales/Estado)",
                time = lastFee3Time,
                hex = lastFee3Hex
            )

            if (hexLog.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "Últimos paquetes (${hexLog.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        hexLog.take(8).forEach { entry ->
                            val summary = entry.summary?.let { " ($it)" } ?: ""
                            Text(
                                text = "${formatInstant(entry.timestamp)} ${entry.characteristicLabel}: ${entry.hex}$summary",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HexSnapshotRow(
    label: String,
    time: Instant?,
    hex: String?
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = time?.let { formatInstant(it) } ?: "--",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = hex ?: "Esperando datos…",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium
            )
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

private fun formatDistance(meters: Int): String {
    return if (meters >= 1000) {
        String.format(Locale.getDefault(), "%.2f km", meters / 1000.0)
    } else {
        "$meters m"
    }
}
