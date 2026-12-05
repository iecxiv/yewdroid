package iecxiv.yewdroid

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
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
import kotlinx.coroutines.delay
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

/** What the results area showed before opening a playlist or a channel, to go back to it. */
private class Frame(val items: List<NpItem>, val next: Page?, val playlist: String?, val channel: NpChannel?,
    val pendingChannel: String?, val tab: Int, val title: String)

/** Process-scoped results and jobs survive rotation and fullscreen transitions. */
private object NativeResults {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var items by mutableStateOf<List<NpItem>>(emptyList())
    var next by mutableStateOf<Page?>(null)
    var query by mutableStateOf("")
    var playlist by mutableStateOf<String?>(null)
    var channel by mutableStateOf<NpChannel?>(null)
    var pendingChannel by mutableStateOf<String?>(null)
    var tab by mutableIntStateOf(0)
    var filter by mutableStateOf("all")
    var title by mutableStateOf("")
    var busy by mutableStateOf(false)
    /** True while a request waits for the connection to come back; it is tried again by itself. */
    var offline by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private val stack = ArrayList<Frame>()
    private var generation = 0

    /** True while showing search results (not inside a playlist or a channel). */
    val atRoot: Boolean get() = playlist == null && channel == null && pendingChannel == null

    private fun push() {
        stack.add(Frame(items, next, playlist, channel, pendingChannel, tab, title))
    }

    private fun clearView() {
        items = emptyList()
        next = null
    }

    fun search(text: String) {
        query = text
        stack.clear()
        playlist = null
        channel = null
        pendingChannel = null
        tab = 0
        title = ""
        clearView()
        request(false)
    }

    fun open(item: NpItem) {
        if (item.isChannel) {
            openChannel(item.url, item.title)
        } else {
            push()
            playlist = item.url
            channel = null
            pendingChannel = null
            title = item.title
            clearView()
            request(false)
        }
    }

    fun openChannel(url: String, name: String) {
        push()
        playlist = null
        channel = null
        pendingChannel = url
        tab = 0
        title = name
        clearView()
        request(false)
    }

    fun selectTab(index: Int) {
        if (channel == null || index == tab) return
        tab = index
        clearView()
        request(false)
    }

    fun back() {
        generation++
        val frame = stack.removeLastOrNull()
        if (frame != null) {
            items = frame.items
            next = frame.next
            playlist = frame.playlist
            channel = frame.channel
            pendingChannel = frame.pendingChannel
            tab = frame.tab
            title = frame.title
        } else {
            playlist = null
            channel = null
            pendingChannel = null
            title = ""
            clearView()
        }
        busy = false
        offline = false
        error = null
    }

    fun toRoot() {
        generation++
        val first = stack.firstOrNull()
        stack.clear()
        if (first != null) {
            items = first.items
            next = first.next
            playlist = first.playlist
            channel = first.channel
            pendingChannel = first.pendingChannel
            tab = first.tab
            title = first.title
        } else {
            playlist = null
            channel = null
            pendingChannel = null
            tab = 0
            title = ""
            clearView()
        }
        busy = false
        offline = false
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
        val known = channel
        val pending = pendingChannel
        val tabIndex = tab
        val activeFilter = filter
        val guard = { ticket == generation }
        val note: (Boolean) -> Unit = { waiting -> if (ticket == generation) offline = waiting }
        busy = true
        offline = false
        error = null
        scope.launch {
            try {
                val current = known ?: pending?.let { channelUrl -> retryOnNetwork(guard, note) { NewPipeClient.channel(channelUrl) } }
                if (current != null && known == null && ticket == generation) {
                    channel = current
                    pendingChannel = null
                    title = current.name
                    tab = current.defaultTab
                }
                val index = if (known == null && current != null) current.defaultTab else tabIndex
                val result = retryOnNetwork(guard, note) { when {
                    url != null && more && page != null -> NewPipeClient.playlistMore(url, page)
                    url != null -> NewPipeClient.playlist(url)
                    current != null -> {
                        val selected = current.tabs.getOrNull(index)
                        when {
                            selected == null -> NpPage(emptyList(), null)
                            more && page != null -> NewPipeClient.channelTabMore(selected, page)
                            else -> NewPipeClient.channelTab(selected)
                        }
                    }
                    more && page != null -> NewPipeClient.searchMore(text, page, activeFilter)
                    else -> NewPipeClient.search(text, activeFilter)
                } }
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
                if (ticket == generation) {
                    busy = false
                    offline = false
                }
            }
        }
    }
}

private fun LibraryTrack.asItem() = NpItem(id, title, author, lengthSec, channelUrl = channelUrl)
private fun NpItem.asTrack() = LibraryTrack(id, title, lengthSec, author, channelUrl)

/**
 * Runs [block] again, for as long as it takes, while it fails for lack of connection (see [NetworkWatcher]): it waits
 * until Android reports a connection, or for the backoff time, and tries again. Other failures are thrown at once.
 * [current] says whether the request is still wanted (a newer one replaces it); [waiting] is told when it starts and
 * stops waiting for the network.
 */
private suspend fun <T> retryOnNetwork(current: () -> Boolean = { true }, waiting: (Boolean) -> Unit = {},
    block: suspend () -> T): T {
    var attempt = 0
    while (true) {
        try {
            val value = block()
            waiting(false)
            return value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val ctx = DownloadHub.appContext
            if (ctx == null || !current() || !NetworkWatcher.isNetworkFailure(ctx, failure, attempt)) {
                waiting(false)
                throw failure
            }
            waiting(true)
            NetworkWatcher.waitBeforeRetry(ctx, NetworkWatcher.retryMillis(attempt))
            attempt++
            if (!current()) throw CancellationException("Superseded by a newer request")
        }
    }
}

/** Every video of a YouTube playlist, following its pages (capped so a huge list cannot run away). */
private suspend fun loadWholePlaylist(url: String): List<NpItem> {
    val first = retryOnNetwork { NewPipeClient.playlist(url) }
    val all = ArrayList(first.items)
    var next = first.next
    var pages = 0
    while (next != null && pages < 40) {
        val page = checkNotNull(next)
        val more = retryOnNetwork { NewPipeClient.playlistMore(url, page) }
        all.addAll(more.items)
        next = more.next
        pages++
    }
    return all.filter { !it.isPlaylist && it.id.isNotEmpty() }.distinctBy { it.id }
}

@Composable
private fun channelTabLabel(filter: String): String = when (filter) {
    "videos" -> stringResource(R.string.ns_filter_videos)
    "playlists" -> stringResource(R.string.ns_filter_playlists)
    "channels" -> stringResource(R.string.ns_filter_channels)
    "albums" -> stringResource(R.string.ns_filter_albums)
    "tracks" -> stringResource(R.string.ns_filter_songs)
    "shorts" -> stringResource(R.string.ns_channel_shorts)
    "livestreams" -> stringResource(R.string.ns_channel_live)
    else -> filter
}

@Composable
private fun FilterHeader(text: String) {
    Text(text, color = MUTED, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
private fun FilterRow(value: String, label: Int, current: String, onPick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onPick(value) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), modifier = Modifier.weight(1f))
        RadioButton(current == value, onClick = null)
    }
}

/** The search filters: YouTube (all, videos, channels, playlists) and YouTube Music (songs, videos, albums, playlists). */
@Composable
private fun SearchFilterDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FilterHeader("YouTube")
                FilterRow("all", R.string.ns_filter_all, current, onPick)
                FilterRow("videos", R.string.ns_filter_videos, current, onPick)
                FilterRow("channels", R.string.ns_filter_channels, current, onPick)
                FilterRow("playlists", R.string.ns_filter_playlists, current, onPick)
                FilterHeader("YouTube Music")
                FilterRow("music_songs", R.string.ns_filter_songs, current, onPick)
                FilterRow("music_videos", R.string.ns_filter_videos, current, onPick)
                FilterRow("music_albums", R.string.ns_filter_albums, current, onPick)
                FilterRow("music_playlists", R.string.ns_filter_playlists, current, onPick)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } })
}

@Composable
fun ClientScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val ready by LibraryStore.ready.collectAsState()
    val migration by LibraryMigration.state.collectAsState()
    val storeError by LibraryStore.error.collectAsState()
    val playlists by LibraryStore.playlists.collectAsState()
    val history by LibraryStore.history.collectAsState()
    val playProgress by PlayProgress.entries.collectAsState()
    val loading by TerminalHub.loadingPlay.collectAsState()
    val downloads by DownloadHub.downloads.collectAsState()
    val formats by DownloadHub.formats.collectAsState()
    val settings by NativeSettingsStore.options.collectAsState()
    val subs by SubscriptionStore.items.collectAsState()
    val subsError by SubscriptionStore.error.collectAsState()
    val columns = resultColumns(settings)
    val order = settings?.firstOrNull { it.key == "ORDER" }?.value
    val atRoot = NativeResults.atRoot
    val searchItems = remember(NativeResults.items, atRoot, order) {
        if (atRoot) sortResults(NativeResults.items, order) else NativeResults.items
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
    var savePl by remember { mutableStateOf<Pair<String, String>?>(null) }
    var add by remember { mutableStateOf<NpItem?>(null) }
    var newName by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<LibraryPlaylist?>(null) }
    var delete by remember { mutableStateOf<LibraryPlaylist?>(null) }
    var clear by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    var uiError by remember { mutableStateOf<String?>(null) }
    var remoteSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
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
    val inPlaylist = localTab || (searchTab && !atRoot)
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
    fun isSubscribed(url: String): Boolean {
        val key = SubscriptionStore.keyOf(url)
        return key.isNotEmpty() && subs?.any { it.key == key } == true
    }
    fun toggleSubscription(url: String, name: String) {
        if (url.isBlank()) return
        scope.launch {
            if (isSubscribed(url)) SubscriptionStore.remove(SubscriptionStore.keyOf(url))
            else SubscriptionStore.add(url, name)
        }
    }
    LaunchedEffect(Unit) {
        TerminalHub.ensureStarted(ctx.applicationContext, 100, 24)
        LibraryMigration.start(ctx.applicationContext)
    }
    LaunchedEffect(Unit) {
        SubscriptionStore.load(ctx.applicationContext)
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
    LaunchedEffect(query, focused, searchTab, atRoot) {
        if (!searchTab || !atRoot || !focused || query.isBlank()) {
            remoteSuggestions = emptyList()
            return@LaunchedEffect
        }
        delay(250)
        remoteSuggestions = SearchSuggestions.fetch(query.trim())
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth()) {
            listOf(UiPrefs.TAB_SEARCH to R.string.client_tab_search,
                UiPrefs.TAB_PLAYLISTS to R.string.client_tab_playlists,
                UiPrefs.TAB_HISTORY to R.string.client_tab_history,
                "subscriptions" to R.string.ns_tab_subscriptions,
                "downloads" to R.string.dl_tab).forEach { (value, label) ->
                TextButton(onClick = {
                    if (value == UiPrefs.TAB_SEARCH && !NativeResults.atRoot) NativeResults.toRoot()
                    tab = value; opened = null; focused = false; focus.clearFocus()
                },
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
        (uiError ?: (if (ready) storeError else null) ?: subsError.takeIf { tab != "subscriptions" })?.let {
            Text(it, color = Color(0xFFE06C75))
        }
        if (tab == "downloads") {
            DownloadsScreen(Modifier.weight(1f).fillMaxWidth())
        } else if (tab == "subscriptions") {
            SubscriptionsScreen(onOpen = { sub ->
                tab = UiPrefs.TAB_SEARCH
                opened = null
                NativeResults.openChannel(sub.url, sub.name)
            }, modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
            if (searchTab && atRoot) {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(query, { query = it },
                        modifier = Modifier.weight(1f)
                            .border(1.dp, if (focused) ACCENT else MUTED, RoundedCornerShape(6.dp))
                            .onFocusChanged { focused = it.hasFocus }.padding(10.dp),
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = FG, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search(query) }))
                    IconButton(onClick = { showFilters = true }) {
                        Icon(Icons.Filled.FilterList, stringResource(R.string.ns_filter_button),
                            tint = if (NativeResults.filter == "all") FG else ACCENT)
                    }
                    IconButton(onClick = { search(query) }) { Icon(Icons.Filled.Search, stringResource(R.string.client_search), tint = FG) }
                    TextButton(onClick = { query = "" }) { Text("×") }
                }
            }
            val heading = if (searchTab) NativeResults.title else opened.orEmpty()
            if (heading.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (searchTab) NativeResults.back() else opened = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.pledit_back), tint = FG)
                }
                Text(heading, color = ACCENT, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (searchTab) NativeResults.channel?.let { channel ->
                    TextButton(onClick = { toggleSubscription(channel.url, channel.name) }, enabled = subs != null) {
                        Text(stringResource(if (isSubscribed(channel.url)) R.string.ns_unsubscribe else R.string.ns_subscribe))
                    }
                }
                if (searchTab) NativeResults.playlist?.let { playlistUrl ->
                    TextButton(onClick = { savePl = playlistUrl to NativeResults.title }, enabled = ready) {
                        Text(stringResource(R.string.playlist_save_confirm))
                    }
                }
            }
            if (searchTab) NativeResults.channel?.takeIf { it.tabs.size > 1 }?.let { channel ->
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    channel.tabs.forEachIndexed { index, channelTab ->
                        TextButton(onClick = { NativeResults.selectTab(index) }) {
                            Text(channelTabLabel(channelTab.filter), fontSize = 12.sp,
                                color = if (index == NativeResults.tab) ACCENT else MUTED)
                        }
                    }
                }
            }
            if (!inPlaylist) QueueModeRow(mode, searchTab && ready && items.any { !it.isPlaylist },
                onPick = { pickedMode = it; FeaturePrefs.saveQueueMode(ctx, it) }, onSave = { save = true })
            if (historyTab) TextButton(onClick = { clear = true }, enabled = ready) { Text(stringResource(R.string.history_clear)) }
            if (loading || (searchTab && NativeResults.busy)) LinearProgressIndicator(Modifier.fillMaxWidth(), color = ACCENT)
            if (loading) Text(stringResource(R.string.client_loading_track), color = ACCENT)
            if (searchTab && NativeResults.offline) Text("Sin conexión, reintentando…", color = ACCENT)
            if (searchTab) NativeResults.error?.let {
                Text(it, color = Color(0xFFE06C75))
                TextButton(onClick = { NativeResults.retry() }) { Text("Reintentar") }
            }
            val matchingSearches = searches.filter { query.isBlank() || it.contains(query, true) }
            val suggestions = SearchSuggestions.merge(matchingSearches, remoteSuggestions)
            if (searchTab && atRoot && focused && suggestions.isNotEmpty()) {
                if (matchingSearches.isNotEmpty()) {
                    TextButton(onClick = { TerminalPreferences.clearSearches(ctx) }) { Text(stringResource(R.string.client_history_clear)) }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(suggestions, key = { it.text }) { entry ->
                        Row(Modifier.fillMaxWidth().clickable { search(entry.text) }, verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (entry.fromHistory) Icons.Filled.History else Icons.Filled.Search, null, tint = MUTED,
                                modifier = Modifier.padding(start = 12.dp).size(18.dp))
                            Text(entry.text, color = FG, modifier = Modifier.weight(1f).padding(12.dp))
                            if (entry.fromHistory) {
                                TextButton(onClick = { TerminalPreferences.removeSearch(ctx, entry.text) }) { Text("×") }
                            }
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
                        val channelOfItem = if (item.isChannel) item.url else item.channelUrl
                        NativeResultRow(item, loading && tapped == item.id, ready, columns,
                            progress = if (item.isPlaylist) null else playProgress[item.id]?.fraction(item.lengthSec),
                            subscribed = isSubscribed(channelOfItem),
                            onSubscribe = if (channelOfItem.isNotBlank()) ({ toggleSubscription(channelOfItem, item.title.takeIf { item.isChannel } ?: item.author) }) else null,
                            onChannel = if (!item.isPlaylist && item.channelUrl.isNotBlank() && NativeResults.channel == null)
                                ({ NativeResults.openChannel(item.channelUrl, item.author) }) else null,
                            onSavePlaylist = if (searchTab && item.isPlaylist && !item.isChannel && item.url.isNotBlank() && ready)
                                ({ savePl = item.url to item.title }) else null,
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
    if (showFilters) SearchFilterDialog(NativeResults.filter,
        onPick = { value ->
            showFilters = false
            val changed = value != NativeResults.filter
            NativeResults.filter = value
            if (changed && NativeResults.atRoot && NativeResults.query.isNotBlank()) NativeResults.search(NativeResults.query)
        },
        onDismiss = { showFilters = false })
    if (save && ready) NameDialog(stringResource(R.string.playlist_save_title), stringResource(R.string.playlist_save_confirm),
        onConfirm = { name -> edit { LibraryStore.addToPlaylist(name, items.filter { !it.isPlaylist }.map { it.asTrack() }) }; save = false },
        onDismiss = { save = false })
    savePl?.let { target -> if (ready) NameDialog(stringResource(R.string.playlist_save_title), stringResource(R.string.playlist_save_confirm),
        initial = target.second, onConfirm = { name ->
            savePl = null
            scope.launch {
                try {
                    val tracks = loadWholePlaylist(target.first)
                    edit { LibraryStore.addToPlaylist(name, tracks.map { it.asTrack() }) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { uiError = failure.message ?: failure.javaClass.simpleName }
            }
        }, onDismiss = { savePl = null }) }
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
    subscribed: Boolean, onSubscribe: (() -> Unit)?, onChannel: (() -> Unit)?, onSavePlaylist: (() -> Unit)?,
    onPlay: (Boolean?) -> Unit, onAdd: () -> Unit, onDownload: (String) -> Unit,
    onRemove: (() -> Unit)?, removeLabel: Int, progress: Float? = null) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(if (marked) Color(0xFF1B241B) else Color.Transparent)
        .clickable { onPlay(null) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!item.isPlaylist) {
            Box(Modifier.width(120.dp).aspectRatio(16f / 9f)) {
                Thumbnail(item.id, Modifier.fillMaxSize())
                if (item.lengthSec > 0) Text(formatLength(item.lengthSec), color = Color.White, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).background(Color(0xCC000000)).padding(3.dp))
                if (progress != null) PlayedLine(progress, Modifier.align(Alignment.BottomStart))
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, color = if (marked) ACCENT else FG, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = if (item.isChannel) {
                listOfNotNull(
                    if (item.subscribers >= 0) stringResource(R.string.ns_subscribers,
                        java.text.NumberFormat.getIntegerInstance().format(item.subscribers)) else null,
                    if (item.count >= 0) stringResource(R.string.client_playlist_count, item.count.toString()) else null
                ).joinToString(" · ")
            } else {
                listOfNotNull(
                    item.author.takeIf { columns == null || "user" in columns },
                    if (item.isPlaylist && item.count >= 0) item.count.toString() else null,
                    if (!item.isPlaylist && item.views >= 0 && (columns == null || "views" in columns)) item.views.toString() else null,
                    item.date.takeIf { columns == null || "date" in columns },
                    item.id.takeIf { !item.isPlaylist && columns != null && "ytid" in columns }
                ).filter { it.isNotBlank() }.joinToString(" · ")
            }
            if (detail.isNotEmpty()) Text(detail, color = MUTED, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.isChannel && onSubscribe != null) {
            TextButton(onClick = onSubscribe) {
                Text(stringResource(if (subscribed) R.string.ns_unsubscribe else R.string.ns_subscribe), fontSize = 12.sp)
            }
        }
        if (onSavePlaylist != null) {
            TextButton(onClick = onSavePlaylist) {
                Text(stringResource(R.string.playlist_save_confirm), fontSize = 12.sp)
            }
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
                if (onChannel != null) DropdownMenuItem(text = { Text(stringResource(R.string.client_more_from)) }, onClick = { menu = false; onChannel() })
                if (onSubscribe != null) DropdownMenuItem(
                    text = { Text(stringResource(if (subscribed) R.string.ns_unsubscribe else R.string.ns_subscribe)) },
                    onClick = { menu = false; onSubscribe() })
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

private val PLAYED_TRACK = Color(0xFF1F3A1F)
private val PLAYED_DONE = Color(0xFF6FA95F)

/** Line along the bottom of the thumbnail of a track that has played: dark green all along, lighter green up to where it got. */
@Composable
private fun PlayedLine(fraction: Float, modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).background(PLAYED_TRACK)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(PLAYED_DONE))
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
