package iecxiv.yewdroid

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The parts of a backup the user can pick: [key] is the name in the file, [shortName] a short label, [label] the full one. */
enum class BackupPart(val key: String, val shortName: Int, val label: Int) {
    LIBRARY("library", R.string.databk_name_library, R.string.databk_part_library),
    PRESETS("presets", R.string.databk_name_presets, R.string.databk_part_presets),
    SETTINGS("settings", R.string.databk_name_settings, R.string.databk_part_settings)
}

private const val BACKUP_FILE = "yewdroid-backup.json"

/**
 * Export and import of the app's data as one JSON file. The library and the subscriptions are merged into what
 * exists; the encoding presets and the settings replace the current ones. Cookies, the downloads list and the
 * downloaded files are not part of it. Every part is applied through the store that owns it, so what the screens
 * show updates by itself.
 */
object DataTransfer {
    private const val FORMAT = 1
    private const val MAX_BYTES = 20_000_000

    suspend fun export(context: Context, parts: Set<BackupPart>, target: Uri): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val root = JSONObject().put("app", "yewdroid").put("format", FORMAT).put("created", System.currentTimeMillis())
        if (BackupPart.LIBRARY in parts) root.put(BackupPart.LIBRARY.key, libraryJson(context, app))
        if (BackupPart.PRESETS in parts) root.put(BackupPart.PRESETS.key, presetsJson(context, app))
        if (BackupPart.SETTINGS in parts) root.put(BackupPart.SETTINGS.key, settingsJson(context, app))
        val data = root.toString(2).toByteArray(Charsets.UTF_8)
        val stream = context.contentResolver.openOutputStream(target, "wt")
            ?: throw IllegalStateException(context.getString(R.string.databk_cannot_write))
        stream.use { it.write(data) }
        context.getString(R.string.databk_exported)
    }

    /** Reads and checks a backup file; throws with a readable message when it is not one of ours. */
    suspend fun read(context: Context, source: Uri): JSONObject = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() }
            ?: throw IllegalStateException(context.getString(R.string.databk_cannot_read))
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw IllegalArgumentException(context.getString(R.string.databk_bad_file))
        val root = try {
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (failure: Exception) {
            throw IllegalArgumentException(context.getString(R.string.databk_bad_file))
        }
        if (root.optString("app") != "yewdroid" || root.optInt("format") != FORMAT) {
            throw IllegalArgumentException(context.getString(R.string.databk_bad_file))
        }
        root
    }

    fun partsIn(root: JSONObject): Set<BackupPart> =
        BackupPart.values().filter { root.optJSONObject(it.key) != null }.toSet()

    /** Applies the chosen parts; each one reports its own result, and one failing does not stop the others. */
    suspend fun import(context: Context, root: JSONObject, parts: Set<BackupPart>): List<String> =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val lines = mutableListOf<String>()
            for (part in BackupPart.values()) {
                if (part !in parts) continue
                val node = root.optJSONObject(part.key) ?: continue
                try {
                    val line = when (part) {
                        BackupPart.PRESETS -> importPresets(context, app, node)
                        BackupPart.LIBRARY -> importLibrary(context, app, node)
                        BackupPart.SETTINGS -> importSettings(context, app, node)
                    }
                    lines.add(line)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    lines.add(context.getString(R.string.databk_failed, context.getString(part.shortName),
                        failure.message ?: failure.javaClass.simpleName))
                }
            }
            lines
        }

    private fun tracksJson(tracks: List<LibraryTrack>) = JSONArray(tracks.map {
        JSONObject().put("id", it.id).put("title", it.title).put("length", it.lengthSec).put("author", it.author)
            .put("channel", it.channelUrl)
    })

    private fun parseTracks(array: JSONArray): List<LibraryTrack> = (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index)
        val id = item?.optString("id").orEmpty()
        if (item == null || id.isBlank()) null
        else LibraryTrack(id, item.optString("title"), item.optInt("length"), item.optString("author"),
            item.optString("channel"))
    }

    private suspend fun libraryJson(context: Context, app: Context): JSONObject {
        check(LibraryStore.load(app)) { context.getString(R.string.databk_not_ready) }
        check(SubscriptionStore.load(app)) { SubscriptionStore.error.value ?: context.getString(R.string.databk_unavailable) }
        val playlists = JSONObject()
        LibraryStore.playlists.value.forEach { playlists.put(it.name, tracksJson(it.tracks)) }
        val subscriptions = JSONArray(SubscriptionStore.items.value.orEmpty().map {
            JSONObject().put("key", it.key).put("url", it.url).put("name", it.name)
        })
        return JSONObject().put("playlists", playlists).put("history", tracksJson(LibraryStore.history.value))
            .put("subscriptions", subscriptions)
    }

    private suspend fun presetsJson(context: Context, app: Context): JSONObject {
        check(EncoderStore.load(app)) { EncoderStore.error.value ?: context.getString(R.string.databk_unavailable) }
        val document = EncoderStore.readDocument(app)
        val state = checkNotNull(EncoderStore.state.value)
        return JSONObject().put("transcode", document.text).put("selected", state.selected)
            .put("keepOriginal", state.keepOriginal)
    }

    private suspend fun settingsJson(context: Context, app: Context): JSONObject {
        check(ensureNativeSettings(app)) { NativeSettingsStore.error.value ?: context.getString(R.string.databk_unavailable) }
        val options = JSONObject()
        NativeSettingsStore.options.value.orEmpty().forEach { option ->
            if (option.kind == "bool") options.put(option.key, option.flag) else options.put(option.key, option.value)
        }
        return JSONObject().put("options", options).put("startupTab", UiPrefs.defaultTab(app))
            .put("clearDownloads", UiPrefs.clearDownloadsOnClose(app))
    }

    private suspend fun importLibrary(context: Context, app: Context, node: JSONObject): String {
        val playlists = LinkedHashMap<String, List<LibraryTrack>>()
        val listsNode = node.optJSONObject("playlists") ?: JSONObject()
        val names = listsNode.keys()
        while (names.hasNext()) {
            val name = names.next()
            val array = listsNode.optJSONArray(name) ?: continue
            if (name.isNotBlank()) playlists[name] = parseTracks(array)
        }
        val history = parseTracks(node.optJSONArray("history") ?: JSONArray())
        val subscriptionsNode = node.optJSONArray("subscriptions") ?: JSONArray()
        val subscriptions = (0 until subscriptionsNode.length()).mapNotNull { index ->
            val item = subscriptionsNode.optJSONObject(index)
            val url = item?.optString("url").orEmpty()
            if (item == null || url.isBlank()) null else Subscription(item.optString("key"), url, item.optString("name"))
        }
        check(LibraryStore.load(app)) { context.getString(R.string.databk_not_ready) }
        check(SubscriptionStore.load(app)) { SubscriptionStore.error.value ?: context.getString(R.string.databk_unavailable) }
        for ((name, tracks) in playlists) LibraryStore.addToPlaylist(name, tracks)
        LibraryStore.mergeHistory(history)
        for (subscription in subscriptions) SubscriptionStore.add(subscription.url, subscription.name)
        return context.getString(R.string.databk_library_ok, playlists.size, history.size, subscriptions.size)
    }

    private suspend fun importPresets(context: Context, app: Context, node: JSONObject): String {
        val text = node.getString("transcode")
        val selected = node.optString("selected", EncoderStore.NONE)
        val keep = node.optBoolean("keepOriginal", false)
        check(EncoderStore.load(app)) { EncoderStore.error.value ?: context.getString(R.string.databk_unavailable) }
        val current = EncoderStore.readDocument(app)
        if (current.text != text) EncoderStore.saveDocument(app, text, current.sha256)
        EncoderStore.select(selected)
        EncoderStore.setKeepOriginal(keep)
        return context.getString(R.string.databk_presets_ok)
    }

    private suspend fun importSettings(context: Context, app: Context, node: JSONObject): String {
        check(ensureNativeSettings(app)) { NativeSettingsStore.error.value ?: context.getString(R.string.databk_unavailable) }
        val saved = node.optJSONObject("options") ?: JSONObject()
        val current = NativeSettingsStore.options.value.orEmpty()
        var applied = 0
        var skipped = 0
        val keys = saved.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val option = current.firstOrNull { it.key == key }
            val raw = saved.opt(key)
            val value: String? = if (option == null) null else when (option.kind) {
                "bool" -> if (raw is Boolean) (if (raw) "1" else "0") else null
                "choice" -> (raw as? String)?.takeIf { it in option.options }
                "columns" -> (raw as? String)?.takeIf { text ->
                    text.split(' ').filter { it.isNotEmpty() }.all { it in option.options }
                }
                else -> null
            }
            if (value != null && NativeSettingsStore.set(key, value)) applied++ else skipped++
        }
        val tab = node.optString("startupTab")
        if (tab == UiPrefs.TAB_SEARCH || tab == UiPrefs.TAB_PLAYLISTS || tab == UiPrefs.TAB_HISTORY || tab == "subscriptions") {
            UiPrefs.saveDefaultTab(app, tab)
        }
        if (node.has("clearDownloads")) UiPrefs.saveClearDownloadsOnClose(app, node.optBoolean("clearDownloads"))
        return if (skipped == 0) context.getString(R.string.databk_settings_ok, applied)
        else context.getString(R.string.databk_settings_skipped, applied, skipped)
    }
}

@Composable
private fun PartRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

/** The Settings section: export or import the data, choosing which parts. [onImported] runs after an import. */
@Composable
internal fun DataSettings(onImported: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val fg = Color(0xFFDCDFE4)
    val accent = Color(0xFF98C379)
    var exporting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(BackupPart.values().toSet()) }
    var exportParts by remember { mutableStateOf<Set<BackupPart>>(emptySet()) }
    var backup by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<List<String>>(emptyList()) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            message = try {
                listOf(DataTransfer.export(ctx, exportParts, uri))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                listOf(failure.message ?: failure.javaClass.simpleName)
            }
            busy = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            message = emptyList()
            try {
                val root = DataTransfer.read(ctx, uri)
                val present = DataTransfer.partsIn(root)
                if (present.isEmpty()) {
                    message = listOf(ctx.getString(R.string.databk_nothing))
                } else {
                    selection = present
                    backup = root
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = listOf(failure.message ?: failure.javaClass.simpleName)
            }
            busy = false
        }
    }

    SettingsSection(stringResource(R.string.databk_section)) {
        Text(stringResource(R.string.databk_desc), color = Color.Gray)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
        Row {
            TextButton(
                onClick = { selection = BackupPart.values().toSet(); message = emptyList(); exporting = true },
                enabled = !busy
            ) { Text(stringResource(R.string.databk_export)) }
            TextButton(
                onClick = { message = emptyList(); importLauncher.launch(arrayOf("*/*")) },
                enabled = !busy
            ) { Text(stringResource(R.string.databk_import)) }
        }
        message.forEach { Text(it, color = fg, modifier = Modifier.padding(top = 4.dp)) }
    }

    if (exporting) AlertDialog(
        onDismissRequest = { exporting = false },
        title = { Text(stringResource(R.string.databk_export_title)) },
        text = {
            Column {
                BackupPart.values().forEach { part ->
                    PartRow(stringResource(part.label), part in selection) {
                        selection = if (part in selection) selection - part else selection + part
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selection.isNotEmpty(),
                onClick = {
                    exportParts = selection
                    exporting = false
                    exportLauncher.launch(BACKUP_FILE)
                }
            ) { Text(stringResource(R.string.databk_export_action)) }
        },
        dismissButton = { TextButton(onClick = { exporting = false }) { Text(stringResource(R.string.dialog_cancel)) } }
    )

    backup?.let { root ->
        val present = DataTransfer.partsIn(root)
        AlertDialog(
            onDismissRequest = { backup = null },
            title = { Text(stringResource(R.string.databk_import_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.databk_import_note), color = Color.Gray)
                    BackupPart.values().filter { it in present }.forEach { part ->
                        PartRow(stringResource(part.label), part in selection) {
                            selection = if (part in selection) selection - part else selection + part
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = selection.any { it in present },
                    onClick = {
                        val chosen = selection.filter { it in present }.toSet()
                        backup = null
                        scope.launch {
                            busy = true
                            message = try {
                                DataTransfer.import(ctx, root, chosen)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                listOf(failure.message ?: failure.javaClass.simpleName)
                            }
                            busy = false
                            onImported()
                        }
                    }
                ) { Text(stringResource(R.string.databk_import_action)) }
            },
            dismissButton = { TextButton(onClick = { backup = null }) { Text(stringResource(R.string.dialog_cancel)) } }
        )
    }
}
