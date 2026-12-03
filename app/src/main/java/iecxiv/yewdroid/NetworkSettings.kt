package iecxiv.yewdroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val BG = Color(0xFF0C0C0C)
private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)

@Composable
private fun NetSwitchRow(title: String, description: String, checked: Boolean, onToggle: () -> Unit) {
    val body = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = FG)
    val note = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.Gray)
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = body)
            Text(description, style = note)
        }
        Switch(
            checked = checked,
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
}

/** What the app may send over the network: search suggestions as you type, and the app update on mobile data. */
@Composable
internal fun NetworkSettings() {
    val ctx = LocalContext.current
    var suggestions by remember { mutableStateOf(SearchSuggestions.enabled(ctx)) }
    var wifiOnly by remember { mutableStateOf(AppUpdater.wifiOnly(ctx)) }
    SettingsSection(stringResource(R.string.net_section)) {
        NetSwitchRow(
            stringResource(R.string.net_suggestions),
            stringResource(R.string.net_suggestions_desc),
            suggestions
        ) {
            suggestions = !suggestions
            SearchSuggestions.setEnabled(ctx, suggestions)
        }
        NetSwitchRow(
            stringResource(R.string.net_update_wifi),
            stringResource(R.string.net_update_wifi_desc),
            wifiOnly
        ) {
            wifiOnly = !wifiOnly
            AppUpdater.setWifiOnly(ctx, wifiOnly)
        }
    }
}
