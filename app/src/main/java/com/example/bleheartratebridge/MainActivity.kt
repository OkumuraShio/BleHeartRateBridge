package com.example.bleheartratebridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.bleheartratebridge.ui.MainViewModel
import com.example.bleheartratebridge.ui.screens.BleScannerScreen
import com.example.bleheartratebridge.ui.screens.HomeScreen
import com.example.bleheartratebridge.ui.theme.BleHeartRateBridgeTheme

private object Routes {
    const val HOME = "home"
    const val SCANNER = "scanner"
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            BleHeartRateBridgeTheme {
                val navController = rememberNavController()
                val viewModel: MainViewModel = viewModel()

                val config by viewModel.config.collectAsStateWithLifecycle()
                val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
                val healthConnectState by viewModel.healthConnectState.collectAsStateWithLifecycle()
                val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
                val scannedDevices by viewModel.scannedDevices.collectAsStateWithLifecycle()
                val scannerError by viewModel.scannerError.collectAsStateWithLifecycle()

                // Contrato oficial de Health Connect para solicitar permisos de lectura/escritura
                val healthPermissionsLauncher = rememberLauncherForActivityResult(
                    contract = PermissionController.createRequestPermissionResultContract()
                ) {
                    viewModel.refreshHealthConnectStatus()
                }

                // Lanzador para habilitar el adaptador Bluetooth si está apagado
                val enableBluetoothLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    if (viewModel.isBluetoothEnabled()) {
                        viewModel.startBleScan()
                    }
                }

                // Solicitud de permisos BLE y notificaciones en tiempo de ejecución
                val runtimePermissionsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    val bleGranted = requiredBlePermissions().all { perm ->
                        results[perm] == true || hasPermission(perm)
                    }
                    if (!bleGranted) {
                        Toast.makeText(
                            this,
                            "Se requieren permisos de Bluetooth para escanear y conectar el reloj.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                LaunchedEffect(Unit) {
                    val missing = requiredRuntimePermissions().filterNot(::hasPermission)
                    if (missing.isNotEmpty()) {
                        runtimePermissionsLauncher.launch(missing.toTypedArray())
                    }
                }

                fun ensureBleReadyAndScan() {
                    val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                    if (missingBle.isNotEmpty()) {
                        runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                        return
                    }
                    if (!viewModel.isBluetoothEnabled()) {
                        enableBluetoothLauncher.launch(
                            Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                        )
                        return
                    }
                    viewModel.startBleScan()
                }

                NavHost(
                    navController = navController,
                    startDestination = Routes.HOME
                ) {
                    composable(Routes.HOME) {
                        HomeScreen(
                            config = config,
                            runtimeState = runtimeState,
                            healthConnectState = healthConnectState,
                            onOpenScanner = { navController.navigate(Routes.SCANNER) },
                            onIntervalChange = viewModel::updateIntervalMinutes,
                            onMeasureAndSyncNow = {
                                val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                if (missingBle.isNotEmpty()) {
                                    runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                } else {
                                    viewModel.measureAndSyncNow()
                                }
                            },
                            onMeasureHeartRateOnly = {
                                val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                if (missingBle.isNotEmpty()) {
                                    runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                } else {
                                    viewModel.measureHeartRateOnly()
                                }
                            },
                            onMeasureSpo2BpOnly = {
                                val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                if (missingBle.isNotEmpty()) {
                                    runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                } else {
                                    viewModel.measureSpo2AndBpOnly()
                                }
                            },
                            onRequestHistoryAndSleep = {
                                val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                if (missingBle.isNotEmpty()) {
                                    runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                } else {
                                    viewModel.requestHistoryAndSleep()
                                }
                            },
                            onToggleService = {
                                if (runtimeState.isServiceRunning) {
                                    viewModel.stopService()
                                } else {
                                    val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                    if (missingBle.isNotEmpty()) {
                                        runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                    } else {
                                        viewModel.startOrReconnectService()
                                    }
                                }
                            },
                            onRequestHealthPermissions = {
                                healthPermissionsLauncher.launch(viewModel.requiredHealthPermissions)
                            },
                            onInstallOrUpdateHealthConnect = {
                                runCatching {
                                    startActivity(viewModel.getHealthConnectInstallIntent())
                                }.onFailure {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Abre Google Play Store para instalar Health Connect.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            },
                            onRefreshHealthStatus = viewModel::refreshHealthConnectStatus
                        )
                    }

                    composable(Routes.SCANNER) {
                        BleScannerScreen(
                            config = config,
                            isScanning = isScanning,
                            devices = scannedDevices,
                            scannerError = scannerError,
                            onBack = { navController.popBackStack() },
                            onStartScan = { ensureBleReadyAndScan() },
                            onStopScan = viewModel::stopBleScan,
                            onSaveCustomUuids = viewModel::saveCustomUuids,
                            onResetUuidsToStandard = viewModel::resetUuidsToStandard,
                            onSelectDevice = { device ->
                                val missingBle = requiredBlePermissions().filterNot(::hasPermission)
                                if (missingBle.isNotEmpty()) {
                                    runtimePermissionsLauncher.launch(missingBle.toTypedArray())
                                } else {
                                    viewModel.connectToDevice(device)
                                    navController.popBackStack()
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun requiredBlePermissions(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }
    }

    private fun requiredRuntimePermissions(): List<String> {
        return buildList {
            addAll(requiredBlePermissions())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }
}
