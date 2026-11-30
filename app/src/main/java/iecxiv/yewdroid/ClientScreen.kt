package iecxiv.yewdroid

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import java.net.HttpURLConnection
import java.net.URL

private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)
private val thumbnails = LruCache<String, ImageBitmap>(120)

/** Process-scoped results and jobs survive rotation and fullscreen transitions. */
private object NativeResults {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var items by mutableStateOf<List<NpItem>>(emptyList())
    var next by mutableStateOf<Page?>(null)
    var query by mutableStateOf("")
    var playlist by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var kept: List<NpItem> = emptyList()
    private var keptNext: Page? = null
    private var generation = 0

    fun search(text: String) {
        query = text
        playlist = null
        title = ""
        kept = emptyList()
        keptNext = null
        items = emptyList()
        next = null
        request(false)
    }

    fun open(item: NpItem) {
        kept = items
        keptNext = next
        playlist = item.url
        title = item.title
        items = emptyList()
        next = null
        request(false)
    }

    fun back() {
        generation++
        playlist = null
        title = ""
        items = kept
        next = keptNext
        busy = false
        error = null
    }

    fun more() {
        if (!busy && next != null && error == null) request(true)
    }

    fun retry() { if (!busy) request(items.isNotEmpty() && next != null) }

    private fun request(more: Boolean) {
        val ticket = ++generation
        val url = playlist
        val text = query
        val page = next
        busy = true
        error = null
        scope.launch {
            try {
                val result = when {
                    url != null && more && page != null -> NewPipeClient.playlistMore(url, page)
                    url != null -> NewPipeClient.playlist(url)
                    more && page != null -> NewPipeClient.searchMore(text, page)
                    else -> NewPipeClient.search(text)
                }
                if (ticket == generation) {
                    items = if (more) (items + result.items).distinctBy { it.id } else result.items
                    next = result.next
                    if (url != null && result.title.isNotBlank()) title = result.title
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (ticket == generation) error = failure.message ?: failure.javaClass.simpleName
            } finally {
                if (ticket == generation) busy = false
            }
        }
    }
}

private fun LibraryTrack.asItem() = NpItem(id, title, author, lengthSec)
private fun NpItem.asTrack() = LibraryTrack(id, title, lengthSec, author)

@Composable
fun ClientScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val ready by LibraryStore.ready.collectAsState()
    val migration by LibraryMigration.state.collectAsState()
    val storeError by LibraryStore.error.collectAsState()
    val playlists by LibraryStore.playlists.collectAsState()
    val history by LibraryStore.history.collectAsState()
    val loading by TerminalHub.loadingPlay.collectAsState()
    val downloads by DownloadHub.downloads.collectAsState()
    val formats by DownloadHub.formats.collectAsState()
    val settings by NativeSettingsStore.options.collectAsState()
    val columns = resultColumns(settings)
    val order = settings?.firstOrNull { it.key == "ORDER" }?.value
    val searchItems = remember(NativeResults.items, NativeResults.playlist, order) {
        if (NativeResults.playlist == null) sortResults(NativeResults.items, order) else NativeResults.items
    }
    val modeFlow = remember(ctx.applicationContext) { FeaturePrefs.queueMode(ctx.applicationContext) }
    val savedMode by modeFlow.collectAsState(initial = QueueMode.PAGE)
    var pickedMode by remember { mutableStateOf<QueueMode?>(null) }
    val mode = pickedMode ?: savedMode
    val searchesFlow = remember(ctx.applicationContext) { TerminalPreferences.searchHistory(ctx.applicationContext) }
    val searches by searchesFlow.collectAsState(initial = emptyList())
    var tab by rememberSaveable { mutableStateOf(UiPrefs.defaultTab(ctx)) }
    var query by rememberSaveable { mutableStateOf(NativeResults.query) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf(false) }
    var tapped by remember { mutableStateOf<String?>(null) }
    var save by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf<NpItem?>(null) }
    var newName by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<LibraryPlaylist?>(null) }
    var delete by remember { mutableStateOf<LibraryPlaylist?>(null) }
    var clear by remember { mutableStateOf(false) }
    var uiError by remember { mutableStateOf<String?>(null) }
    val searchTab = tab == UiPrefs.TAB_SEARCH
    val localTab = tab == UiPrefs.TAB_PLAYLISTS
    val historyTab = tab == UiPrefs.TAB_HISTORY
    val listState = rememberLazyListState()
    val localState = rememberLazyListState()
    val items = when {
        searchTab -> searchItems
        localTab -> playlists.firstOrNull { it.name == opened }?.tracks.orEmpty().map { it.asItem() }
        historyTab -> history.map { it.asItem() }
        else -> emptyList()
    }
    val inPlaylist = localTab || (searchTab && NativeResults.playlist != null)
    val nativeMode = if (inPlaylist) NativeMode.REST else when (mode) {
        QueueMode.NONE -> NativeMode.ONE
        QueueMode.RELATED -> NativeMode.RELATED
        else -> NativeMode.REST
    }
    fun play(item: NpItem, video: Boolean? = null) {
        if (item.isPlaylist) NativeResults.open(item) else {
            tapped = item.id
            NativePlayback.play(items, item, nativeMode, video,
                if (searchTab) NativeResults.playlist else null,
                if (searchTab) NativeResults.next else null)
        }
    }
    fun edit(action: () -> Unit) {
        if (!LibraryStore.ready.value) return
        try { action() } catch (error: Exception) { uiError = error.message }
    }
    fun search(text: String) {
        val value = text.trim().trimStart('.', '/').trim()
        if (value.isNotEmpty()) {
            query = value
            focused = false
            focus.clearFocus()
            TerminalPreferences.addSearch(ctx, value)
            NativeResults.search(value)
        }
    }
    LaunchedEffect(Unit) {
        TerminalHub.ensureStarted(ctx.applicationContext, 100, 24)
        LibraryMigration.start(ctx.applicationContext)
    }
    LaunchedEffect(Unit) {
        try { ensureNativeSettings(ctx.applicationContext) }
        catch (cancelled: CancellationException) {
            if (cancelled !is kotlinx.coroutines.TimeoutCancellationException) throw cancelled
        } catch (_: Exception) { }
    }
    LaunchedEffect(searchTab, NativeResults.items.size, NativeResults.next, NativeResults.busy, NativeResults.error) {
        if (searchTab) snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (NativeResults.items.isNotEmpty() && last >= NativeResults.items.size - 4) NativeResults.more()
            }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth()) {
            listOf(UiPrefs.TAB_SEARCH to R.string.client_tab_search,
                UiPrefs.TAB_PLAYLISTS to R.string.client_tab_playlists,
                UiPrefs.TAB_HISTORY to R.string.client_tab_history,
                "downloads" to R.string.dl_tab).forEach { (value, label) ->
                TextButton(onClick = { tab = value; opened = null; focused = false; focus.clearFocus() },
                    modifier = Modifier.weight(1f)) {
                    val active = downloads.items.count { it.active }
                    Text(if (value == "downloads" && active > 0) stringResource(R.string.dl_tab_active, active)
                        else stringResource(label), color = if (tab == value) ACCENT else MUTED,
                        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!ready) {
            if (migration.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = ACCENT)
            Text(migration.error ?: "Preparando listas e historial…", color = MUTED, modifier = Modifier.padding(8.dp))
            if (!migration.running) TextButton(onClick = { LibraryMigration.start(ctx.applicationContext) }) {
                Text("Reintentar")
            }
        }
        (uiError ?: if (ready) storeError else null)?.let { Text(it, color = Color(0xFFE06C75)) }
        if (tab == "downloads") {
            DownloadsScreen(Modifier.weight(1f).fillMaxWidth())
        } else {
            if (searchTab && NativeResults.playlist == null) {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(query, { query = it },
                        modifier = Modifier.weight(1f).onFocusChanged { focused = it.hasFocus }.padding(10.dp),
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = FG, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search(query) }))
                    IconButton(onClick = { search(query) }) { Icon(Icons.Filled.Search, stringResource(R.string.client_search), tint = FG) }
                    TextButton(onClick = { query = "" }) { Text("×") }
                }
            }
            val heading = if (searchTab) NativeResults.title else opened.orEmpty()
            if (heading.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (searchTab) NativeResults.back() else opened = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.pledit_back), tint = FG)
                }
                Text(heading, color = ACCENT, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!inPlaylist) QueueModeRow(mode, searchTab && ready && items.any { !it.isPlaylist },
                onPick = { pickedMode = it; FeaturePrefs.saveQueueMode(ctx, it) }, onSave = { save = true })
            if (historyTab) TextButton(onClick = { clear = true }, enabled = ready) { Text(stringResource(R.string.history_clear)) }
            if (loading || (searchTab && NativeResults.busy)) LinearProgressIndicator(Modifier.fillMaxWidth(), color = ACCENT)
            if (loading) Text(stringResource(R.string.client_loading_track), color = ACCENT)
            if (searchTab) NativeResults.error?.let {
                Text(it, color = Color(0xFFE06C75))
                TextButton(onClick = { NativeResults.retry() }) { Text("Reintentar") }
            }
            val suggestions = searches.filter { query.isBlank() || it.contains(query, true) }
            if (searchTab && NativeResults.playlist == null && focused && suggestions.isNotEmpty()) {
                TextButton(onClick = { TerminalPreferences.clearSearches(ctx) }) { Text(stringResource(R.string.client_history_clear)) }
                LazyColumn(Modifier.weight(1f)) {
                    items(suggestions, key = { it }) { value ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(value, color = FG, modifier = Modifier.weight(1f).clickable { search(value) }.padding(12.dp))
                            TextButton(onClick = { TerminalPreferences.removeSearch(ctx, value) }) { Text("×") }
                        }
                    }
                }
            } else if (localTab && opened == null) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(playlists, key = { it.name }) { playlist ->
                        var menu by remember { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth().clickable(enabled = ready) { opened = playlist.name }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(playlist.name, color = FG)
                                Text(stringResource(R.string.playlist_count, playlist.tracks.size), color = MUTED, fontSize = 12.sp)
                            }
                            Box {
                                IconButton(onClick = { menu = true }, enabled = ready) { Icon(Icons.Filled.MoreVert, null, tint = FG) }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.playlist_play)) }, onClick = {
                                        menu = false
                                        val tracks = playlist.tracks.map { it.asItem() }
                                        tracks.firstOrNull()?.let { NativePlayback.play(tracks, it, NativeMode.REST) }
                                    })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.playlist_open)) }, onClick = { menu = false; opened = playlist.name })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.playlist_rename)) }, onClick = { menu = false; rename = playlist })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.playlist_delete)) }, onClick = { menu = false; delete = playlist })
                                }
                            }
                        }
                    }
                    if (ready && playlists.isEmpty()) item { Text(stringResource(R.string.playlists_empty), color = MUTED) }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = if (searchTab) listState else localState) {
                    itemsIndexed(items, key = { index, item -> "$index-${item.id}" }) { _, item ->
                        NativeResultRow(item, loading && tapped == item.id, ready, columns,
                            onPlay = { play(item, it) }, onAdd = { add = item },
                            onDownload = { DownloadHub.loadFormats(item.id, item.title, it) },
                            onRemove = if (historyTab) ({ edit { LibraryStore.removeFromHistory(item.id) } })
                                else if (localTab && opened != null) ({ edit { LibraryStore.removeFromPlaylist(opened.orEmpty(), item.id) } }) else null,
                            removeLabel = if (historyTab) R.string.history_remove_item else R.string.pledit_remove)
                    }
                    if (items.isEmpty() && (searchTab && !NativeResults.busy || !searchTab && ready)) item {
                        Text(stringResource(if (historyTab) R.string.history_empty else if (localTab) R.string.pledit_empty else R.string.client_empty), color = MUTED)
                    }
                }
            }
        }
    }
    if (save && ready) NameDialog(stringResource(R.string.playlist_save_title), stringResource(R.string.playlist_save_confirm),
        onConfirm = { name -> edit { LibraryStore.addToPlaylist(name, items.filter { !it.isPlaylist }.map { it.asTrack() }) }; save = false },
        onDismiss = { save = false })
    if (add != null && ready) {
        val target = add!!
        if (newName) NameDialog(stringResource(R.string.playlist_new), stringResource(R.string.playlist_add_confirm),
            onConfirm = { name -> edit { LibraryStore.addToPlaylist(name, listOf(target.asTrack())) }; add = null; newName = false },
            onDismiss = { newName = false })
        else AlertDialog(onDismissRequest = { add = null }, title = { Text(stringResource(R.string.client_add)) },
            text = { LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(playlists, key = { it.name }) { playlist ->
                    TextButton(onClick = { edit { LibraryStore.addToPlaylist(playlist.name, listOf(target.asTrack())) }; add = null }) { Text(playlist.name) }
                }
            } }, confirmButton = { TextButton(onClick = { newName = true }) { Text(stringResource(R.string.playlist_new)) } },
            dismissButton = { TextButton(onClick = { add = null }) { Text(stringResource(R.string.dialog_cancel)) } })
    }
    rename?.let { target -> if (ready) NameDialog(stringResource(R.string.playlist_rename_title), stringResource(R.string.playlist_rename),
        initial = target.name, onConfirm = { name -> edit {
            if (name != target.name && !LibraryStore.renamePlaylist(target.name, name)) uiError = "El nombre ya existe"
        }; rename = null }, onDismiss = { rename = null }) }
    delete?.let { target -> if (ready) ConfirmDialog(stringResource(R.string.playlist_delete_confirm, target.name), stringResource(R.string.playlist_delete),
        onConfirm = { edit { LibraryStore.deletePlaylist(target.name) }; delete = null }, onDismiss = { delete = null }) }
    if (clear && ready) ConfirmDialog(stringResource(R.string.history_clear_confirm), stringResource(R.string.history_clear),
        onConfirm = { edit { LibraryStore.clearHistory() }; clear = false }, onDismiss = { clear = false })
    formats?.let { picker -> FormatsDialog(picker, onPick = { DownloadHub.start(picker, it) }, onDismiss = { DownloadHub.dismissFormats() }) }
}

@Composable
private fun NativeResultRow(item: NpItem, marked: Boolean, libraryReady: Boolean, columns: Set<String>?,
    onPlay: (Boolean?) -> Unit, onAdd: () -> Unit, onDownload: (String) -> Unit,
    onRemove: (() -> Unit)?, removeLabel: Int) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(if (marked) Color(0xFF1B241B) else Color.Transparent)
        .clickable { onPlay(null) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!item.isPlaylist) {
            Box(Modifier.width(120.dp).aspectRatio(16f / 9f)) {
                Thumbnail(item.id, Modifier.fillMaxSize())
                if (item.lengthSec > 0 && (columns == null || "time" in columns)) Text(formatLength(item.lengthSec), color = Color.White, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).background(Color(0xCC000000)).padding(3.dp))
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, color = if (marked) ACCENT else FG, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = listOfNotNull(
                item.author.takeIf { columns == null || "user" in columns },
                if (item.isPlaylist && item.count >= 0) item.count.toString() else null,
                if (!item.isPlaylist && item.views >= 0 && (columns == null || "views" in columns)) item.views.toString() else null,
                item.date.takeIf { columns == null || "date" in columns },
                item.id.takeIf { !item.isPlaylist && columns != null && "ytid" in columns }
            ).filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotEmpty()) Text(detail, color = MUTED, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!item.isPlaylist) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.client_more_options), tint = FG) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.client_play_audio)) }, onClick = { menu = false; onPlay(false) })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_play_video)) }, onClick = { menu = false; onPlay(true) })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_download_audio)) }, onClick = { menu = false; onDownload("audio") })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_download_video)) }, onClick = { menu = false; onDownload("video") })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_add)) }, enabled = libraryReady, onClick = { menu = false; onAdd() })
                if (onRemove != null) DropdownMenuItem(text = { Text(stringResource(removeLabel)) }, enabled = libraryReady, onClick = { menu = false; onRemove() })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_share)) }, onClick = {
                    menu = false
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "https://www.youtube.com/watch?v=${item.id}"), null)) }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.client_open_with)) }, onClick = {
                    menu = false
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${item.id}"))) }
                })
            }
        }
    }
}

@Composable
internal fun Thumbnail(id: String, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(thumbnails.get(id), id) {
        if (value == null && id.isNotEmpty()) value = withContext(Dispatchers.IO) { fetchThumbnail(id) }?.also { thumbnails.put(id, it) }
    }
    Box(modifier.background(Color(0xFF1B1B1B))) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

private fun fetchThumbnail(id: String): ImageBitmap? = try {
    val connection = URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    try { connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } } finally { connection.disconnect() }
} catch (_: Exception) { null }

private fun formatLength(seconds: Int): String = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds % 3600 / 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
