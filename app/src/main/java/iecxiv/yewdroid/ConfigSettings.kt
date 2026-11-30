package iecxiv.yewdroid

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

data class ConfigOption(val key: String, val kind: String, val flag: Boolean, val value: String, val options: List<String>)
data class EncoderPreset(val index: Int, val name: String, val ext: String)
data class ConfigState(val options: List<ConfigOption>, val encoders: List<EncoderPreset>, val encoder: Int, val ffmpeg: Boolean)

fun parseConfigState(raw: String): ConfigState {
    val root = JSONObject(raw)
    val options = root.optJSONArray("options") ?: JSONArray()
    val encoders = root.optJSONArray("encoders") ?: JSONArray()
    return ConfigState(List(options.length()) { index ->
        val item = options.getJSONObject(index)
        val values = item.optJSONArray("options") ?: JSONArray()
        ConfigOption(item.optString("key"), item.optString("kind"), item.optBoolean("flag"),
            item.optString("value"), List(values.length()) { values.getString(it) })
    }, List(encoders.length()) { index ->
        val item = encoders.getJSONObject(index)
        EncoderPreset(item.optInt("index"), item.optString("name"), item.optString("ext"))
    }, root.optInt("encoder"), root.optBoolean("ffmpeg"))
}

/** Legacy session is used only for the first options export; native file reads do not require it. */
suspend fun ensureNativeSettings(context: Context): Boolean = NativeSettingsStore.initialize(context) {
    TerminalHub.ensureStarted(context.applicationContext, 100, 24)
    withTimeout(60_000L) { TerminalHub.client.first { it.ready } }
    withContext(Dispatchers.IO) {
        Python.getInstance().getModule("android_settings").callAttr("snapshot").toString()
    }
}

private val LABELS = mapOf(
    "AUDIO_FORMAT" to (R.string.cfgui_audio_format to R.string.cfgui_audio_format_desc),
    "VIDEO_FORMAT" to (R.string.cfgui_video_format to R.string.cfgui_video_format_desc),
    "MAX_RES" to (R.string.cfgui_max_res to R.string.cfgui_max_res_desc),
    "ORDER" to (R.string.cfgui_order to R.string.cfgui_order_desc),
    "COLUMNS" to (R.string.cfgui_columns to R.string.cfgui_columns_desc),
    "SHOW_VIDEO" to (R.string.cfgui_show_video to R.string.cfgui_show_video_desc),
    "ALWAYS_REPEAT" to (R.string.cfgui_always_repeat to R.string.cfgui_always_repeat_desc),
    "HISTORY" to (R.string.cfgui_history to R.string.cfgui_history_desc))

@Composable
internal fun ConfigSettings(resumes: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val options by NativeSettingsStore.options.collectAsState()
    val storeError by NativeSettingsStore.error.collectAsState()
    val client by TerminalHub.client.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var encoding by remember { mutableStateOf<ConfigState?>(null) }
    var editing by remember { mutableStateOf<ConfigOption?>(null) }
    var keep by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var editingLowRes by remember { mutableStateOf(false) }
    val fg = Color(0xFFDCDFE4)
    val accent = Color(0xFF98C379)

    LaunchedEffect(resumes, retry) {
        busy = true
        error = null
        try {
            if (!ensureNativeSettings(ctx.applicationContext)) error = NativeSettingsStore.error.value
        } catch (cancelled: CancellationException) {
            if (cancelled is kotlinx.coroutines.TimeoutCancellationException) error = "No se pudo importar. Reintenta."
            else throw cancelled
        } catch (failure: Exception) { error = failure.message }
        finally { busy = false }
    }
    LaunchedEffect(client.ready, resumes, retry) {
        if (client.ready) withContext(Dispatchers.IO) {
            try {
                val current = parseConfigState(Python.getInstance().getModule("android_settings").callAttr("snapshot").toString())
                val original = Python.getInstance().getModule("android_dl_encode").callAttr("keep_original").toBoolean()
                withContext(Dispatchers.Main) { encoding = current; keep = original }
            } catch (failure: Exception) { withContext(Dispatchers.Main) { error = failure.message } }
        }
    }
    fun change(key: String, value: String) {
        scope.launch {
            if (NativeSettingsStore.set(key, value)) {
                if (key == "ALWAYS_REPEAT") {
                    val enabled = NativeSettingsStore.flag(key) == true
                    if (enabled && TerminalHub.repeat.value == 0) TerminalHub.cycleRepeat()
                    else if (!enabled && TerminalHub.repeat.value == 1) { TerminalHub.cycleRepeat(); TerminalHub.cycleRepeat() }
                }
            }
        }
    }
    fun resetAll() {
        scope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    val module = Python.getInstance().getModule("android_settings")
                    module.callAttr("reset")
                    module.callAttr("snapshot").toString()
                }
                if (NativeSettingsStore.replace(raw)) retry++ else error = NativeSettingsStore.error.value
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) { error = failure.message }
        }
    }
    SettingsSection(stringResource(R.string.cfgui_section)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
        (error ?: storeError)?.let {
            Text(it, color = Color(0xFFE06C75))
            TextButton(onClick = { retry++ }, enabled = !busy) { Text("Reintentar") }
        }
        if (options == null) Text(stringResource(R.string.cfgui_wait), color = fg)
        options?.forEach { option ->
            val label = LABELS[option.key] ?: return@forEach
            Row(Modifier.fillMaxWidth().clickable {
                if (option.kind == "bool") change(option.key, if (option.flag) "0" else "1") else editing = option
            }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(label.first), color = fg)
                    Text(stringResource(label.second), color = Color.Gray)
                    if (option.kind != "bool") Text(option.value, color = accent)
                }
                if (option.kind == "bool") Switch(option.flag, onCheckedChange = { change(option.key, if (it) "1" else "0") })
            }
            if (option.key == "MAX_RES") options?.firstOrNull { it.key == "LOWRES" }?.let { lowRes ->
                Row(Modifier.fillMaxWidth().clickable { editingLowRes = true }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.lowres_title), color = fg)
                        Text(stringResource(R.string.lowres_desc), color = Color.Gray)
                        Text(stringResource(if (lowRes.value == "audio") R.string.lowres_audio else R.string.lowres_up), color = accent)
                    }
                }
            }
        }
        Text("Orden: ordena los resultados ya cargados. «date» es aproximado y «rating» no está disponible.", color = Color.Gray)
        TextButton(onClick = { confirmReset = true }, enabled = options != null && client.ready) { Text("Restablecer ajustes") }
    }
    encoding?.let { current ->
        SettingsSection(stringResource(R.string.cfgui_encoding_section)) {
            Text(stringResource(R.string.cfgui_encoding_desc), color = Color.Gray)
            Text(stringResource(if (current.ffmpeg) R.string.cfgui_ffmpeg_on else R.string.cfgui_ffmpeg_off), color = accent)
            current.encoders.forEach { preset ->
                Row(Modifier.fillMaxWidth().clickable {
                    scope.launch {
                        try {
                            val ok = withContext(Dispatchers.IO) {
                                JSONObject(Python.getInstance().getModule("android_settings").callAttr("set_value", "ENCODER", preset.index.toString()).toString()).optBoolean("ok")
                            }
                            if (ok) retry++ else error = "No se pudo guardar el preset"
                        } catch (failure: Exception) { error = failure.message }
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(current.encoder == preset.index, onClick = null)
                    Column { Text(preset.name, color = fg); if (preset.ext.isNotBlank()) Text(preset.ext, color = Color.Gray) }
                }
            }
            val converting = current.encoders.firstOrNull { it.index == current.encoder }?.ext?.let { it.isNotEmpty() && it != "COPY" } == true
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cfgui_keep_original), color = fg, modifier = Modifier.weight(1f))
                Switch(keep && converting, enabled = converting, onCheckedChange = { value ->
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { Python.getInstance().getModule("android_dl_encode").callAttr("set_keep_original", value) }
                            keep = value
                        } catch (failure: Exception) { error = failure.message }
                    }
                })
            }
            TextButton(onClick = { ctx.startActivity(Intent(ctx, EncoderEditorActivity::class.java)) }) { Text(stringResource(R.string.cfgui_edit_presets)) }
        }
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text("Restablecer ajustes") },
        text = { Text("Todos los ajustes de esta sección vuelven a sus valores por defecto, incluido el preset de codificación.") },
        confirmButton = { TextButton(onClick = { confirmReset = false; resetAll() }) { Text("Restablecer") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.dialog_cancel)) } })
    if (editingLowRes) AlertDialog(onDismissRequest = { editingLowRes = false },
        title = { Text(stringResource(R.string.lowres_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            val currentLowRes = options?.firstOrNull { it.key == "LOWRES" }?.value
            listOf(Triple("up", R.string.lowres_up, R.string.lowres_up_desc),
                Triple("audio", R.string.lowres_audio, R.string.lowres_audio_desc)).forEach { (value, label, description) ->
                Row(Modifier.fillMaxWidth().clickable { change("LOWRES", value); editingLowRes = false }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.Top) {
                    RadioButton(currentLowRes == value, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(stringResource(label))
                        Text(stringResource(description), color = Color.Gray)
                    }
                }
            }
        } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { editingLowRes = false }) { Text(stringResource(R.string.dialog_cancel)) } })
    editing?.let { option ->
        var columns by remember(option.key) { mutableStateOf(option.value.split(' ').filter { it.isNotEmpty() }.toSet()) }
        AlertDialog(onDismissRequest = { editing = null },
            title = { Text(stringResource(LABELS[option.key]?.first ?: R.string.cfgui_section)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                option.options.forEach { value ->
                    Row(Modifier.fillMaxWidth().clickable {
                        if (option.kind == "columns") columns = if (value in columns) columns - value else columns + value
                        else { change(option.key, value); editing = null }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        if (option.kind == "columns") Checkbox(value in columns, onCheckedChange = null)
                        else RadioButton(value == option.value, onClick = null)
                        Text(value)
                    }
                }
            } },
            confirmButton = { if (option.kind == "columns") TextButton(onClick = {
                change(option.key, option.options.filter { it in columns }.joinToString(" ")); editing = null
            }) { Text(stringResource(R.string.cfgui_ok)) } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.dialog_cancel)) } })
    }
}
