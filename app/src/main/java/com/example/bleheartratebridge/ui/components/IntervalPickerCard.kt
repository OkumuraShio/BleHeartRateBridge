package com.example.bleheartratebridge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Selector numérico (1 a 60 minutos) para configurar cada cuánto tiempo
 * el ForegroundService mide y sincroniza el pulso con Health Connect.
 */
@Composable
fun IntervalPickerCard(
    intervalMinutes: Int,
    onIntervalChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    var textValue by remember { mutableStateOf(intervalMinutes.toString()) }

    LaunchedEffect(intervalMinutes) {
        if (textValue.toIntOrNull() != intervalMinutes) {
            textValue = intervalMinutes.toString()
        }
    }

    fun applyTextValue() {
        val parsed = textValue.toIntOrNull()
        if (parsed != null) {
            val clamped = parsed.coerceIn(1, 60)
            textValue = clamped.toString()
            onIntervalChange(clamped)
        } else {
            textValue = intervalMinutes.toString()
        }
        focusManager.clearFocus()
    }

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Intervalo de sincronización",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Se ejecuta en segundo plano incluso con la pantalla apagada (1 a 60 min).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalIconButton(
                    onClick = { onIntervalChange((intervalMinutes - 1).coerceAtLeast(1)) },
                    enabled = intervalMinutes > 1
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Disminuir un minuto")
                }

                Spacer(modifier = Modifier.width(12.dp))

                OutlinedTextField(
                    value = textValue,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(2)
                        textValue = digits
                        digits.toIntOrNull()?.let { parsed ->
                            if (parsed in 1..60) {
                                onIntervalChange(parsed)
                            }
                        }
                    },
                    modifier = Modifier.width(96.dp),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
                    suffix = { Text("min") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { applyTextValue() })
                )

                Spacer(modifier = Modifier.width(12.dp))

                FilledTonalIconButton(
                    onClick = { onIntervalChange((intervalMinutes + 1).coerceAtMost(60)) },
                    enabled = intervalMinutes < 60
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Aumentar un minuto")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Slider(
                value = intervalMinutes.toFloat(),
                onValueChange = { onIntervalChange(it.roundToInt().coerceIn(1, 60)) },
                valueRange = 1f..60f,
                steps = 58
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("1 min", style = MaterialTheme.typography.labelMedium)
                Text("Cada $intervalMinutes min", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("60 min", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
