package iecxiv.yewdroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val BG = Color(0xFF0C0C0C)
private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)

private fun hzLabel(hz: Int): String = if (hz >= 1000) "%.1f kHz".format(hz / 1000f) else "$hz Hz"

/** The equalizer: a switch, the presets of the device and one slider per band. */
@Composable
fun EqualizerDialog(onDismiss: () -> Unit) {
    val state by AudioEq.state.collectAsState()
    val body = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = FG)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1B1B1B),
        title = {
            Text(
                stringResource(R.string.eq_title),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = FG)
            )
        },
        text = {
            val current = state
            if (current == null) {
                Text(stringResource(R.string.eq_unavailable), style = body)
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        Modifier.fillMaxWidth().clickable { AudioEq.setEnabled(!current.enabled) }.padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.eq_enabled), style = body, modifier = Modifier.weight(1f))
                        Switch(
                            checked = current.enabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = BG,
                                checkedTrackColor = ACCENT,
                                checkedBorderColor = ACCENT,
                                uncheckedThumbColor = FG,
                                uncheckedTrackColor = Color(0xFF2A2A2A),
                                uncheckedBorderColor = Color(0xFF555555)
                            )
                        )
                    }
                    if (current.presets.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            current.presets.forEachIndexed { index, name ->
                                TextButton(
                                    onClick = { AudioEq.usePreset(index) },
                                    enabled = current.enabled,
                                    colors = ButtonDefaults.textButtonColors(contentColor = ACCENT, disabledContentColor = MUTED)
                                ) { Text(name) }
                            }
                        }
                    }
                    current.bands.forEachIndexed { index, band ->
                        Text(
                            hzLabel(band.hz) + "  " + "%+.1f dB".format(band.level / 100f),
                            style = body.copy(fontSize = 12.sp, color = if (current.enabled) FG else MUTED),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        Slider(
                            value = band.level.toFloat(),
                            onValueChange = { AudioEq.setBand(index, it.toInt()) },
                            valueRange = current.min.toFloat()..current.max.toFloat(),
                            enabled = current.enabled,
                            colors = SliderDefaults.colors(
                                thumbColor = ACCENT,
                                activeTrackColor = ACCENT,
                                inactiveTrackColor = Color(0x55FFFFFF),
                                disabledThumbColor = Color(0x55FFFFFF),
                                disabledActiveTrackColor = Color(0x55FFFFFF),
                                disabledInactiveTrackColor = Color(0x33FFFFFF)
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
            ) { Text(stringResource(R.string.eq_close)) }
        }
    )
}
