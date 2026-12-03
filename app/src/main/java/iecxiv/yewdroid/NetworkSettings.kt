package iecxiv.yewdroid

import android.content.Context
import android.net.ConnectivityManager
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

/** Network options the downloads read: whether they may use mobile data. */
object NetPrefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("yewdroid_net", Context.MODE_PRIVATE)

    /** Whether downloads of videos and audio are only started on an unmetered network such as Wi-Fi (off by default). */
    fun downloadsWifiOnly(ctx: Context): Boolean = prefs(ctx).getBoolean("downloads_wifi_only", false)

    fun setDownloadsWifiOnly(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("downloads_wifi_only", on).apply()
    }

    /** True when the active network is metered (mobile data, or a Wi-Fi marked as metered). */
    fun onMetered(ctx: Context): Boolean = try {
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    } catch (_: Exception) {
        false
    }
}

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

/** What the app may send over the network: search suggestions as you type, and downloads on mobile data. */
@Composable
internal fun NetworkSettings() {
    val ctx = LocalContext.current
    var suggestions by remember { mutableStateOf(SearchSuggestions.enabled(ctx)) }
    var wifiOnly by remember { mutableStateOf(AppUpdater.wifiOnly(ctx)) }
    var downloadsWifi by remember { mutableStateOf(NetPrefs.downloadsWifiOnly(ctx)) }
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
        NetSwitchRow(
            stringResource(R.string.net_downloads_wifi),
            stringResource(R.string.net_downloads_wifi_desc),
            downloadsWifi
        ) {
            downloadsWifi = !downloadsWifi
            NetPrefs.setDownloadsWifiOnly(ctx, downloadsWifi)
        }
    }
}
