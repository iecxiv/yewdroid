package iecxiv.yewdroid

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import java.net.HttpURLConnection
import java.net.URL

private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)

/** Virtual screen the yewtube session uses while the native client is shown (sets the page size). */
private const val CLIENT_COLS = 100
private const val CLIENT_ROWS = 24

/** Longest the old list stays hidden while waiting for the new one (ms). */
private const val STALE_TIMEOUT_MS = 8000L

/** More search results are asked for when the last row shown is this close to the end of what is loaded. */
private const val LOAD_MORE_AHEAD = 4

/** Tabs of the native client. */
private enum class Section(val label: Int) {
    SEARCH(R.string.client_tab_search),
    PLAYLISTS(R.string.client_tab_playlists),
    HISTORY(R.string.client_tab_history),
    DOWNLOADS(R.string.dl_tab)
}

/**
 * What the client knew when its screen was last closed. The screen is rebuilt when switching to the terminal
 * and back, but the yewtube session (and the list it holds) lives on, so the screen must pick up from here.
 * The logic lives here, outside the composable, to keep that function small.
 */
private object ClientMemory {
    var section: Section? = null
    var query = ""
    var openedPlaylist: String? = null
    var resultsFrom: Section = Section.HISTORY
    var startupDone = false
    // The search results (kept here, in Kotlin, not in the yewtube session), what asked for them and the next page.
    var searchItems: List<NpItem> = emptyList()
    var searchNext: Page? = null
    var searchQuery = ""
    // The YouTube playlist opened from the results (null when none), its name, and the results kept to go back to.
    var playlistUrl: String? = null
    var playlistTitle = ""
    var stashItems: List<NpItem> = emptyList()
    var stashNext: Page? = null

    /** The tab to show: the one that was open, or else the one chosen in Settings. */
    fun initialSection(ctx: Context): Section {
        val remembered = section
        if (remembered != null) return remembered
        return when (UiPrefs.defaultTab(ctx)) {
            UiPrefs.TAB_PLAYLISTS -> Section.PLAYLISTS
            UiPrefs.TAB_HISTORY -> Section.HISTORY
            else -> Section.SEARCH
        }
    }

    /**
     * Commands typed in the terminal change the list yewtube holds without the client knowing: if any were
     * typed, what was remembered about that list is dropped. Returns whether any were typed.
     */
    fun takeTerminalTouch(): Boolean {
        val touched = TerminalHub.takeTerminalTouched()
        if (touched) {
            resultsFrom = Section.HISTORY
            openedPlaylist = null
        }
        return touched
    }

    /** Keeps the screen's state; the tab and typed text only if the app is not closing. */
    fun save(
        finishing: Boolean, currentSection: Section, currentQuery: String, currentPlaylist: String?,
        from: Section, started: Boolean, items: List<NpItem>, next: Page?, searched: String,
        openUrl: String?, openTitle: String, keptItems: List<NpItem>, keptNext: Page?
    ) {
        resultsFrom = from
        if (finishing) {
            section = null
            query = ""
            openedPlaylist = null
            startupDone = false
            searchItems = emptyList()
            searchNext = null
            searchQuery = ""
            playlistUrl = null
            playlistTitle = ""
            stashItems = emptyList()
            stashNext = null
        } else {
            section = currentSection
            query = currentQuery
            openedPlaylist = currentPlaylist
            startupDone = started
            searchItems = items
            searchNext = next
            searchQuery = searched
            playlistUrl = openUrl
            playlistTitle = openTitle
            stashItems = keptItems
            stashNext = keptNext
        }
    }
}

private fun Context.activityFinishing(): Boolean {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current.isFinishing
        current = current.baseContext
    }
    return false
}

/**
 * yewtube selection for result n: "n-" plays n and queues the rest of the list yewtube holds, "n" plays only n.
 * With [end] (the number of the last row shown) the range is written out, "n-end", so the whole list is queued
 * whatever the open-ended form does with pages.
 */
private fun selection(n: Int, queueRest: Boolean, end: Int? = null): String = when {
    !queueRest -> "$n"
    end != null && end > n -> "$n-$end"
    else -> "$n-"
}

/** Menu actions before the downloads: label to the yewtube command for result number n. */
private val PLAY_ACTIONS: List<Pair<Int, (Int, Boolean, Int?) -> String>> = listOf(
    R.string.client_play_audio to { n, queueRest, end -> "${selection(n, queueRest, end)} -a" },
    R.string.client_play_video to { n, queueRest, end -> "${selection(n, queueRest, end)} -w" }
)

/** Menu actions after "Add to playlist". */
private val OTHER_ACTIONS: List<Pair<Int, (Int, Boolean) -> String>> = listOf(
    R.string.client_share to { n, _ -> "share $n" },
    R.string.client_open_with to { n, _ -> "openwith $n" }
)

private val thumbnails = LruCache<String, ImageBitmap>(120)

/** A search result as a row of the list; [n] is its position, starting at 1. */
private fun NpItem.toClientItem(n: Int) = ClientItem(
    n = n, id = id, title = title, lengthSec = lengthSec, author = author, views = formatViews(views), date = date,
    count = if (isPlaylist && count >= 0) count.toString() else ""
)

private fun formatViews(count: Long): String = when {
    count < 0 -> ""
    count >= 1_000_000_000 -> "%.1fB".format(count / 1e9)
    count >= 1_000_000 -> "%.1fM".format(count / 1e6)
    count >= 1_000 -> "%.1fK".format(count / 1e3)
    else -> count.toString()
}

@Composable
fun ClientScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val state by TerminalHub.client.collectAsState()
    val downloads by DownloadHub.downloads.collectAsState()
    val formats by DownloadHub.formats.collectAsState()
    val loadingPlay by TerminalHub.loadingPlay.collectAsState()
    // Number of the result tapped while its video loads: that row is marked in green.
    val pendingResult by TerminalHub.pendingResult.collectAsState()
    val activeDownloads = downloads.items.count { it.active }
    val terminalTouched = remember { ClientMemory.takeTerminalTouch() }
    var query by rememberSaveable { mutableStateOf(ClientMemory.query) }
    // The tab chosen in Settings is the one shown when the client opens; coming back from the terminal it is
    // the tab that was open.
    var section by rememberSaveable { mutableStateOf(ClientMemory.initialSection(ctx)) }
    // Which tab produced the results yewtube currently holds (history and playlists).
    var resultsFrom by rememberSaveable { mutableStateOf(ClientMemory.resultsFrom) }
    // The history of a startup tab set to History is loaded once the session is ready.
    var startupDone by rememberSaveable { mutableStateOf(ClientMemory.startupDone) }
    // Name of the saved playlist shown inside the Playlists tab, if one is open.
    var openedPlaylist by rememberSaveable { mutableStateOf(ClientMemory.openedPlaylist) }
    // The search results, the reference to the next page, the text that asked for them and the loading flags.
    // While a YouTube playlist is open they hold its videos instead, and the results go to the stash.
    var searchItems by remember { mutableStateOf(ClientMemory.searchItems) }
    var searchNext by remember { mutableStateOf(ClientMemory.searchNext) }
    var searchQuery by remember { mutableStateOf(ClientMemory.searchQuery) }
    var youtubePlaylist by remember { mutableStateOf(ClientMemory.playlistUrl) }
    var youtubePlaylistTitle by remember { mutableStateOf(ClientMemory.playlistTitle) }
    var stashItems by remember { mutableStateOf(ClientMemory.stashItems) }
    var stashNext by remember { mutableStateOf(ClientMemory.stashNext) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchLoadingMore by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf("") }
    // The id of the search result tapped to play, marked while its video loads.
    var searchTapped by remember { mutableStateOf<String?>(null) }
    val searchListState = rememberLazyListState()
    // The old list stays hidden until the session has taken this many snapshots (the new list is then in):
    // comparing the lists is not enough, as the new one may be identical to the old one.
    var waitSeq by remember { mutableStateOf<Int?>(null) }
    var touchedHandled by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<Int?>(null) }
    var addingNative by remember { mutableStateOf<ClientItem?>(null) }
    var clearingHistory by remember { mutableStateOf(false) }
    val queueModeFlow = remember(ctx.applicationContext) { FeaturePrefs.queueMode(ctx.applicationContext) }
    val savedQueueMode by queueModeFlow.collectAsState(initial = null)
    var selectedQueueMode by remember { mutableStateOf<QueueMode?>(null) }
    val queueMode = selectedQueueMode ?: savedQueueMode
    val searchFlow = remember(ctx.applicationContext) { TerminalPreferences.searchHistory(ctx.applicationContext) }
    val searches by searchFlow.collectAsState(initial = emptyList())
    val suggestions = remember(searches, query) {
        val typed = query.trim()
        if (typed.isEmpty()) searches
        else searches.filter { it.contains(typed, ignoreCase = true) && !it.equals(typed, ignoreCase = true) }
    }
    val searching = section == Section.SEARCH
    val showHistory = searching && youtubePlaylist == null && focused && suggestions.isNotEmpty()
    val waiting = waitSeq?.let { state.seq < it } ?: false
    val shownItems = if (waiting) emptyList() else state.items
    val shownMessage = if (waiting) "" else state.message
    val shownPages = if (waiting) 0 else state.pages
    // The rows of the Search tab come from the search results kept here; the other tabs show the yewtube list.
    val searchRows = remember(searchItems) { searchItems.mapIndexed { index, item -> item.toClientItem(index + 1) } }
    // The YouTube playlists among the results are shown as playlists, not as videos.
    val playlistRows = remember(searchItems) { searchItems.filter { it.isPlaylist }.map { it.id }.toSet() }
    // Playback runs in its own thread in every view, so nothing has to be switched here.
    DisposableEffect(Unit) {
        onDispose {
            ClientMemory.save(
                ctx.activityFinishing(), section, query, openedPlaylist,
                resultsFrom, startupDone, searchItems, searchNext, searchQuery,
                youtubePlaylist, youtubePlaylistTitle, stashItems, stashNext
            )
        }
    }
    LaunchedEffect(Unit) {
        TerminalHub.ensureStarted(ctx.applicationContext, CLIENT_COLS, CLIENT_ROWS)
    }
    // If the new list never arrives, show whatever there is rather than hiding it for good.
    LaunchedEffect(waitSeq) {
        if (waitSeq != null) {
            delay(STALE_TIMEOUT_MS)
            waitSeq = null
        }
    }

    /**
     * Sends a command that replaces yewtube's result list (history or a playlist); the old list stays hidden
     * until the new one arrives (one snapshot per command sent).
     */
    fun replaceResults(source: Section, command: String) {
        if (resultsFrom != source) waitSeq = state.seq + 1
        resultsFrom = source
        TerminalHub.runCommand(command)
    }

    /** Removes one video from the play history and shows the history again so the list is up to date. */
    fun removeFromHistory(id: String) {
        scope.launch {
            withContext(Dispatchers.Default) {
                runCatching { Python.getInstance().getModule("yt_client").callAttr("history_remove", id) }
            }
            TerminalHub.runCommand("history")
        }
    }

    /** Adds videos to a saved playlist (created when it does not exist) and refreshes the playlist list. */
    fun addToPlaylist(name: String, rows: List<ClientItem>) {
        scope.launch {
            withContext(Dispatchers.Default) {
                runCatching {
                    val json = JSONArray(rows.map {
                        JSONObject().put("id", it.id).put("title", it.title).put("length", it.lengthSec)
                    }).toString()
                    Python.getInstance().getModule("yt_client").callAttr("add_to_playlist", name, json)
                }
            }
            TerminalHub.onIdle()
        }
    }

    // A startup tab set to History needs its list loaded; back from the terminal on History the list yewtube
    // holds may be a terminal search, so the history is loaded again. Playlists and Search need nothing.
    LaunchedEffect(state.ready) {
        if (state.ready && !touchedHandled) {
            touchedHandled = true
            startupDone = true
            if (section == Section.HISTORY && resultsFrom != Section.HISTORY) {
                replaceResults(Section.HISTORY, "history")
            }
        }
    }

    /** What the list on screen was asked for: the playlist's address while one is open, else the search text. */
    fun listKey(): String = youtubePlaylist ?: searchQuery

    fun search() {
        val text = query.trim().trimStart('.', '/').trim()
        if (text.isNotEmpty()) {
            focus.clearFocus()
            TerminalPreferences.addSearch(ctx, text)
            youtubePlaylist = null
            youtubePlaylistTitle = ""
            searchQuery = text
            searchItems = emptyList()
            searchNext = null
            searchError = ""
            searchLoadingMore = false
            searchLoading = true
            scope.launch {
                try {
                    val page = NewPipeClient.search(text)
                    if (listKey() == text) {
                        searchItems = page.items
                        searchNext = page.next
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (listKey() == text) searchError = error.message ?: error.javaClass.simpleName
                }
                if (listKey() == text) searchLoading = false
            }
        }
    }

    /** Opens a YouTube playlist of the results: its videos replace them, and the results wait to be restored. */
    fun openYoutubePlaylist(item: NpItem) {
        if (youtubePlaylist != null) return
        focus.clearFocus()
        stashItems = searchItems
        stashNext = searchNext
        youtubePlaylist = item.url
        youtubePlaylistTitle = item.title
        searchItems = emptyList()
        searchNext = null
        searchError = ""
        searchLoadingMore = false
        searchLoading = true
        scope.launch {
            try {
                val page = NewPipeClient.playlist(item.url)
                if (youtubePlaylist == item.url) {
                    searchItems = page.items.filter { !it.isPlaylist }
                    searchNext = page.next
                    if (page.title.isNotEmpty()) youtubePlaylistTitle = page.title
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (youtubePlaylist == item.url) searchError = error.message ?: error.javaClass.simpleName
            }
            if (youtubePlaylist == item.url) searchLoading = false
        }
    }

    /** Leaves the open YouTube playlist and shows the results again. */
    fun closeYoutubePlaylist() {
        youtubePlaylist = null
        youtubePlaylistTitle = ""
        searchItems = stashItems
        searchNext = stashNext
        stashItems = emptyList()
        stashNext = null
        searchError = ""
        searchLoading = false
        searchLoadingMore = false
    }

    /** Asks for the next page of the list on screen and appends it (videos already listed are skipped). */
    fun loadMore() {
        val next = searchNext ?: return
        if (searchLoading || searchLoadingMore || listKey().isEmpty()) return
        val asked = listKey()
        val inPlaylist = youtubePlaylist != null
        searchLoadingMore = true
        scope.launch {
            try {
                val page = if (inPlaylist) NewPipeClient.playlistMore(asked, next) else NewPipeClient.searchMore(asked, next)
                if (listKey() == asked) {
                    val known = searchItems.map { it.id }.toSet()
                    searchItems = searchItems + page.items.filter { (!inPlaylist || !it.isPlaylist) && it.id !in known }
                    searchNext = page.next
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (listKey() == asked) {
                    searchError = error.message ?: error.javaClass.simpleName
                    // No retry loop on a failure: the list ends here until a new search.
                    searchNext = null
                }
            }
            searchLoadingMore = false
        }
    }

    // Loads the next page when the last row on screen is close to the end of the loaded ones.
    LaunchedEffect(searchListState, searchItems.size, searchNext) {
        snapshotFlow { searchListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (searchItems.isNotEmpty() && searchNext != null && last >= searchItems.size - LOAD_MORE_AHEAD) {
                    loadMore()
                }
            }
    }

    fun select(target: Section) {
        focus.clearFocus()
        focused = false
        // Changing tab (or tapping the Playlists tab again) leaves the open playlist.
        openedPlaylist = null
        if (target == Section.HISTORY && section != Section.HISTORY) {
            replaceResults(Section.HISTORY, "history")
        }
        section = target
    }

    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    Column(modifier) {
        TabBar(
            current = section,
            activeDownloads = activeDownloads,
            onSelect = { target -> select(target) }
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
        if (section == Section.PLAYLISTS && openedPlaylist == null) {
            PlaylistsScreen(
                onOpen = { playlist ->
                    openedPlaylist = playlist.name
                    replaceResults(Section.PLAYLISTS, "open ${playlist.n}")
                },
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else if (section == Section.DOWNLOADS) {
            DownloadsScreen(Modifier.weight(1f).fillMaxWidth())
        } else {
            if (searching && youtubePlaylist == null) {
                SearchBox(
                    query = query,
                    onQuery = { text -> query = text },
                    onFocus = { hasFocus -> focused = hasFocus },
                    onSearch = { search() }
                )
            }
            if (searching && youtubePlaylist != null) {
                OpenedPlaylistBar(youtubePlaylistTitle) { closeYoutubePlaylist() }
            }
            if (section == Section.PLAYLISTS) {
                OpenedPlaylistBar(openedPlaylist.orEmpty()) { openedPlaylist = null }
            }
            // The playback selector is not shown inside playlists (saved or from YouTube): a tap there always plays
            // the track and queues the rest of that playlist (see below).
            if (queueMode != null && section != Section.PLAYLISTS && youtubePlaylist == null) {
                QueueModeRow(
                    mode = queueMode,
                    showSave = searching && searchRows.isNotEmpty(),
                    onPick = { value ->
                        selectedQueueMode = value
                        FeaturePrefs.saveQueueMode(ctx, value)
                    },
                    onSave = { saving = true }
                )
            }
            if (section == Section.HISTORY) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.client_tab_history), style = small.copy(color = ACCENT), modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { clearingHistory = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
                    ) { Text(stringResource(R.string.history_clear), fontSize = 12.sp) }
                }
            }
            val busy = if (searching) searchLoading || searchLoadingMore else state.busy || !state.ready || waiting
            if (busy || loadingPlay) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = ACCENT, trackColor = Color(0xFF2A2A2A))
            }
            val message = if (searching) searchError else shownMessage
            if (loadingPlay) {
                Text(
                    stringResource(R.string.client_loading_track),
                    style = small.copy(color = ACCENT),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            } else if (message.isNotEmpty()) {
                Text(message, style = small.copy(color = ACCENT), modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            val rows = if (searching) searchRows else shownItems
            val emptyList = if (searching) rows.isEmpty() && !searchLoading else state.ready && rows.isEmpty() && !waiting
            if (showHistory) {
                SearchHistoryPanel(
                    entries = suggestions,
                    onPick = { entry ->
                        query = entry
                        search()
                    },
                    onRemove = { TerminalPreferences.removeSearch(ctx, it) },
                    onClear = { TerminalPreferences.clearSearches(ctx) },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            } else if (emptyList) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(
                            when (section) {
                                Section.HISTORY -> R.string.history_empty
                                Section.PLAYLISTS -> R.string.pledit_empty
                                else -> R.string.client_empty
                            }
                        ),
                        style = small.copy(textAlign = TextAlign.Center)
                    )
                }
            } else {
                val listName = if (section == Section.PLAYLISTS) openedPlaylist else null
                val inHistory = section == Section.HISTORY
                // In a saved playlist a tap plays the track and queues the whole rest of the playlist, written as
                // an explicit range up to the last row shown; the chosen playback mode does not apply there.
                val listEnd = if (listName != null) shownItems.lastOrNull()?.n else null
                // What a tap on a search result queues, from the playback selector; inside a YouTube playlist it
                // is always the rest of the playlist.
                val nativeMode = if (youtubePlaylist != null) {
                    NativeMode.REST
                } else {
                    when (queueMode) {
                        QueueMode.NONE -> NativeMode.ONE
                        QueueMode.RELATED -> NativeMode.RELATED
                        else -> NativeMode.REST
                    }
                }
                val playSearch: (ClientItem, Boolean?) -> Unit = { row, video ->
                    val tapped = searchItems.getOrNull(row.n - 1)
                    if (tapped != null) {
                        if (tapped.isPlaylist) {
                            openYoutubePlaylist(tapped)
                        } else {
                            searchTapped = tapped.id
                            // Inside a YouTube playlist the pages not loaded yet join the queue in the background.
                            NativePlayback.play(searchItems, tapped, nativeMode, video, youtubePlaylist, searchNext)
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = if (searching) searchListState else rememberLazyListState()) {
                    items(rows, key = { "${it.n}-${it.id}" }) { item ->
                        // An entry of an opened playlist or of the history can be removed from it.
                        val remove: (() -> Unit)? = when {
                            listName != null -> {
                                { TerminalHub.runCommand("plrm $listName ${item.n}") }
                            }
                            inHistory -> {
                                { removeFromHistory(item.id) }
                            }
                            else -> null
                        }
                        ResultRow(
                            item,
                            playlist = if (searching) item.id in playlistRows else state.mode == "ytpl",
                            queueRest = listName != null || queueMode == null || queueMode == QueueMode.PAGE,
                            related = listName == null && queueMode == QueueMode.RELATED,
                            queueEnd = listEnd,
                            native = searching,
                            onNativePlay = playSearch,
                            marked = loadingPlay && if (searching) searchTapped == item.id else pendingResult == item.n,
                            onAdd = { row -> if (searching) addingNative = row else adding = row.n },
                            onDownload = { kind -> DownloadHub.loadFormats(item.id, item.title, kind) },
                            onRemove = remove,
                            removeLabel = if (inHistory) R.string.history_remove_item else R.string.pledit_remove
                        )
                    }
                }
            }
            if (!showHistory && !searching && shownPages > 1) {
                PageBar(state.page, shownPages)
            }
        }
    }
    ClientDialogs(
        saving = saving,
        onSavingChange = { saving = it },
        onSaveName = { name -> addToPlaylist(name, searchRows.filter { it.id !in playlistRows }) },
        adding = adding,
        onAddingChange = { adding = it },
        addingNative = addingNative,
        onAddingNativeChange = { addingNative = it },
        onAddNative = { name, row -> addToPlaylist(name, listOf(row)) },
        clearingHistory = clearingHistory,
        onClearingHistoryChange = { clearingHistory = it },
        inOpenedPlaylist = section == Section.PLAYLISTS,
        openedPlaylist = openedPlaylist
    )
    formats?.let { picker ->
        FormatsDialog(
            state = picker,
            onPick = { option -> DownloadHub.start(picker, option) },
            onDismiss = { DownloadHub.dismissFormats() }
        )
    }
}

@Composable
private fun TabBar(current: Section, activeDownloads: Int, onSelect: (Section) -> Unit) {
    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Section.values().forEach { tab ->
            val label = if (tab == Section.DOWNLOADS && activeDownloads > 0) {
                stringResource(R.string.dl_tab_active, activeDownloads)
            } else {
                stringResource(tab.label)
            }
            Text(
                label,
                style = small.copy(
                    color = if (current == tab) ACCENT else MUTED,
                    textAlign = TextAlign.Center
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { onSelect(tab) }.padding(vertical = 10.dp)
            )
        }
    }
}

/** The search text box with its clear (x) button and the search button. */
@Composable
private fun SearchBox(
    query: String,
    onQuery: (String) -> Unit,
    onFocus: (Boolean) -> Unit,
    onSearch: () -> Unit
) {
    val searchStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Color.White)
    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                .onFocusChanged { onFocus(it.hasFocus) }
                .border(1.dp, ACCENT, RoundedCornerShape(6.dp))
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            singleLine = true,
            textStyle = searchStyle,
            cursorBrush = SolidColor(ACCENT),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search
            ),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            decorationBox = { inner ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        if (query.isEmpty()) Text(stringResource(R.string.client_search_hint), style = small)
                        inner()
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQuery("") }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.client_search_clear),
                                tint = MUTED,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        )
        IconButton(onClick = onSearch) {
            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.client_search), tint = FG)
        }
    }
}

/** Back arrow and name of the playlist opened inside the Playlists tab or from the search results. */
@Composable
private fun OpenedPlaylistBar(name: String, onBack: () -> Unit) {
    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.pledit_back),
                tint = FG
            )
        }
        Text(
            name,
            style = small.copy(color = ACCENT),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Previous and next page buttons with the page counter. */
@Composable
private fun PageBar(page: Int, pages: Int) {
    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val hasPrevious = page > 0
        val hasNext = page + 1 < pages
        IconButton(onClick = { TerminalHub.runCommand("p") }, enabled = hasPrevious) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.client_prev),
                tint = if (hasPrevious) FG else MUTED
            )
        }
        Text(
            stringResource(R.string.client_page, page + 1, pages),
            style = small.copy(textAlign = TextAlign.Center),
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = { TerminalHub.runCommand("n") }, enabled = hasNext) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.client_next),
                tint = if (hasNext) FG else MUTED
            )
        }
    }
}

/** The save-playlist, add-to-playlist and clear-history dialogs of the client. */
@Composable
private fun ClientDialogs(
    saving: Boolean,
    onSavingChange: (Boolean) -> Unit,
    onSaveName: (String) -> Unit,
    adding: Int?,
    onAddingChange: (Int?) -> Unit,
    addingNative: ClientItem?,
    onAddingNativeChange: (ClientItem?) -> Unit,
    onAddNative: (String, ClientItem) -> Unit,
    clearingHistory: Boolean,
    onClearingHistoryChange: (Boolean) -> Unit,
    inOpenedPlaylist: Boolean,
    openedPlaylist: String?
) {
    if (saving) {
        NameDialog(
            title = stringResource(R.string.playlist_save_title),
            confirmLabel = stringResource(R.string.playlist_save_confirm),
            onConfirm = { name ->
                onSaveName(name)
                onSavingChange(false)
            },
            onDismiss = { onSavingChange(false) }
        )
    }
    if (adding != null) {
        val number: Int = adding
        AddToPlaylistDialog(
            onPick = { name ->
                if (inOpenedPlaylist && name == openedPlaylist) {
                    // Adding to the playlist being shown: reload it so the new entry appears.
                    TerminalHub.runCommands("pladd $name $number", "plreload $name")
                } else {
                    TerminalHub.runCommand("pladd $name $number")
                }
                onAddingChange(null)
            },
            onDismiss = { onAddingChange(null) }
        )
    }
    if (addingNative != null) {
        val target: ClientItem = addingNative
        AddToPlaylistDialog(
            onPick = { name ->
                onAddNative(name, target)
                onAddingNativeChange(null)
            },
            onDismiss = { onAddingNativeChange(null) }
        )
    }
    if (clearingHistory) {
        ConfirmDialog(
            title = stringResource(R.string.history_clear_confirm),
            confirmLabel = stringResource(R.string.history_clear),
            onConfirm = {
                // "history clear" leaves the list on screen; showing the history again refreshes it at once.
                TerminalHub.runCommands("history clear", "history")
                onClearingHistoryChange(false)
            },
            onDismiss = { onClearingHistoryChange(false) }
        )
    }
}

/** Recent searches shown in place of the results while the search box has focus. */
@Composable
private fun SearchHistoryPanel(
    entries: List<String>,
    onPick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.client_history_title),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = ACCENT),
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClear, colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)) {
                Text(stringResource(R.string.client_history_clear), fontSize = 12.sp)
            }
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(entries, key = { it }) { entry ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(entry) }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = MUTED, modifier = Modifier.size(16.dp))
                    Text(
                        entry, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = FG),
                        modifier = Modifier.weight(1f).padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
                    )
                    IconButton(onClick = { onRemove(entry) }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.client_history_remove),
                            tint = MUTED
                        )
                    }
                }
            }
        }
    }
}

/**
 * One result of the list. [marked] is true for the result tapped while its video loads: the row gets the same
 * green as the playing entry of the queue, and its title turns green. [related] makes a tap play only that video
 * and queue the videos YouTube suggests after it. [queueEnd], when given, is the number of the last row of the
 * list: a tap then queues the range up to it. With [native] (the Search tab) the row plays through
 * [onNativePlay] (video: null follows the settings, true or false forces it; a playlist row opens the playlist)
 * and its share and open-with actions work on the video's link. [onRemove], when given, adds a menu entry named
 * [removeLabel] (remove from the opened playlist, or from the history).
 */
@Composable
private fun ResultRow(
    item: ClientItem,
    playlist: Boolean,
    queueRest: Boolean,
    related: Boolean = false,
    queueEnd: Int? = null,
    native: Boolean = false,
    onNativePlay: (ClientItem, Boolean?) -> Unit = { _, _ -> },
    marked: Boolean = false,
    onAdd: (ClientItem) -> Unit,
    onDownload: (String) -> Unit,
    onRemove: (() -> Unit)? = null,
    removeLabel: Int = R.string.pledit_remove
) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val titleStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = if (marked) ACCENT else FG)
    val subtitleStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MUTED)
    val subtitle = if (playlist) {
        listOf(item.author, if (item.count.isNotEmpty()) stringResource(R.string.client_playlist_count, item.count) else "")
    } else {
        listOf(item.author, item.views, item.date)
    }.filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
    val play: (String) -> Unit = { line ->
        if (related) {
            TerminalHub.runPlayWithRelated(line, item.id)
        } else {
            TerminalHub.runPlay(line)
        }
    }
    val link = "https://www.youtube.com/watch?v=${item.id}"
    Row(
        Modifier.fillMaxWidth()
            .background(if (marked) Color(0xFF1B241B) else Color.Transparent)
            .clickable {
                // Playlists open; videos play (and queue the rest of the list or YouTube's suggestions, depending
                // on the queue mode). Tapping the same video again while it loads is ignored; tapping another one
                // replaces the pending request.
                if (native) {
                    onNativePlay(item, null)
                } else if (playlist) {
                    TerminalHub.runCommand(item.n.toString())
                } else {
                    play(selection(item.n, queueRest, queueEnd))
                }
            }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!playlist) {
            Box(Modifier.width(120.dp).aspectRatio(16f / 9f)) {
                Thumbnail(item.id, Modifier.fillMaxSize())
                if (item.lengthSec > 0) {
                    Text(
                        formatLength(item.lengthSec),
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color.White),
                        modifier = Modifier.align(Alignment.BottomEnd)
                            .background(Color(0xCC000000))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, style = titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!playlist) {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.client_more_options), tint = FG)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    PLAY_ACTIONS.forEachIndexed { index, (label, command) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            onClick = {
                                menu = false
                                // The first action is audio, the second video.
                                if (native) onNativePlay(item, index == 1) else play(command(item.n, queueRest, queueEnd))
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.client_download_audio)) },
                        onClick = {
                            menu = false
                            onDownload("audio")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.client_download_video)) },
                        onClick = {
                            menu = false
                            onDownload("video")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.client_add)) },
                        onClick = {
                            menu = false
                            onAdd(item)
                        }
                    )
                    if (onRemove != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(removeLabel)) },
                            onClick = {
                                menu = false
                                onRemove()
                            }
                        )
                    }
                    OTHER_ACTIONS.forEach { (label, command) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            onClick = {
                                menu = false
                                if (native) {
                                    runCatching {
                                        if (label == R.string.client_share) {
                                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                                .putExtra(Intent.EXTRA_TEXT, link)
                                            ctx.startActivity(Intent.createChooser(send, null))
                                        } else {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                                        }
                                    }
                                } else {
                                    TerminalHub.runCommand(command(item.n, queueRest))
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/** YouTube thumbnail with an in-memory cache; also used by the player. */
@Composable
internal fun Thumbnail(id: String, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(thumbnails.get(id), id) {
        if (value == null && id.isNotEmpty()) {
            value = withContext(Dispatchers.IO) { fetchThumbnail(id) }?.also { thumbnails.put(id, it) }
        }
    }
    Box(modifier.background(Color(0xFF1B1B1B))) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

private fun fetchThumbnail(id: String): ImageBitmap? = try {
    val connection = (URL("https://i.ytimg.com/vi/$id/mqdefault.jpg").openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
    }
    try {
        connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
    } finally {
        connection.disconnect()
    }
} catch (_: Exception) {
    null
}

private fun formatLength(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = seconds % 3600 / 60
    val secs = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}
