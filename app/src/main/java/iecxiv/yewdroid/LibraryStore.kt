package iecxiv.yewdroid

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileFilter

/** [channelUrl] is the uploader's channel, when known, so the track's menu can open it (older entries have none). */
data class LibraryTrack(val id: String, val title: String, val lengthSec: Int = 0, val author: String = "",
    val channelUrl: String = "")
data class LibraryPlaylist(val name: String, val tracks: List<LibraryTrack>)

/** Library changes require a successful load or migration. Legacy files are never deleted. */
object LibraryStore {
    private const val FILE = "library.json"
    private const val MAX_HISTORY = 500
    private val VIDEO_ID = Regex("(?:[?&]v=|youtu[.]be/|/embed/|/shorts/)([A-Za-z0-9_-]{11})")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var file: File? = null
    private val _playlists = MutableStateFlow<List<LibraryPlaylist>>(emptyList())
    val playlists: StateFlow<List<LibraryPlaylist>> = _playlists
    private val _history = MutableStateFlow<List<LibraryTrack>>(emptyList())
    val history: StateFlow<List<LibraryTrack>> = _history
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    @Synchronized
    fun load(context: Context): Boolean {
        val target = File(context.applicationContext.filesDir, FILE)
        file = target
        if (_ready.value) return true
        val atomic = AtomicFile(target)
        if (!target.isFile && !File(target.path + ".bak").isFile) return false
        return try {
            val root = JSONObject(atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            val lists = readPlaylists(root.getJSONObject("playlists"))
            val tracks = readTracks(root.getJSONArray("history"))
            _playlists.value = lists
            _history.value = tracks.take(MAX_HISTORY)
            _error.value = null
            _ready.value = true
            true
        } catch (error: Exception) {
            report("Cannot read the library", error)
            false
        }
    }

    // Called on IO. Takes the saved playlists and the history the old yewtube session left as .m3u files
    // (the .m3u files of config/mps-youtube/playlists, and config/mps-youtube/play_history.m3u), read directly,
    // with no Python. No files means a new, empty library. Throws on legacy data that cannot be read, or on a
    // failed save, leaving ready false for a retry.
    @Synchronized
    fun importFromLegacyFiles(filesDir: File) {
        if (_ready.value) return
        try {
            val target = checkNotNull(file) { "Load the library before migration" }
            check(!target.exists() && !File(target.path + ".bak").exists()) {
                "Existing library could not be read; migration will not overwrite it"
            }
            val legacy = File(filesDir, "config/mps-youtube")
            val folder = File(legacy, "playlists")
            val historyFile = File(legacy, "play_history.m3u")
            check(folder.isDirectory || !(File(legacy, "playlist_v2").isFile || File(legacy, "playlist3").isFile)) {
                "Old playlists were never converted to .m3u files; they cannot be imported"
            }
            check(historyFile.isFile || !File(legacy, "play_history").isFile) {
                "The old play history was never converted to an .m3u file; it cannot be imported"
            }
            val lists = sortedByName(
                folder.listFiles(FileFilter { it.isFile && it.name.endsWith(".m3u") })
                    ?.map { LibraryPlaylist(it.name.removeSuffix(".m3u"), readM3u(it)) }.orEmpty()
            )
            val oldestFirst = if (historyFile.isFile) readM3u(historyFile) else emptyList()
            val tracks = oldestFirst.reversed().distinctBy { it.id }.take(MAX_HISTORY)
            writeAtomic(target, encode(lists, tracks))
            _playlists.value = lists
            _history.value = tracks
            _error.value = null
            _ready.value = true
        } catch (error: Exception) {
            report("Library migration failed; retry required", error)
            throw error
        }
    }

    @Synchronized
    fun record(track: LibraryTrack) {
        checkReady()
        if (track.id.isEmpty()) return
        _history.value = (listOf(track) + _history.value.filter { it.id != track.id }).take(MAX_HISTORY)
        persist()
    }

    @Synchronized
    fun removeFromHistory(id: String) {
        checkReady()
        _history.value = _history.value.filter { it.id != id }
        persist()
    }

    @Synchronized
    fun clearHistory() {
        checkReady()
        _history.value = emptyList()
        persist()
    }

    /** Adds the tracks that are not in the history yet after the existing ones (an imported backup); keeps at most 500. */
    @Synchronized
    fun mergeHistory(tracks: List<LibraryTrack>) {
        checkReady()
        val known = _history.value.map { it.id }.toSet()
        val added = tracks.filter { it.id.isNotEmpty() && it.id !in known }.distinctBy { it.id }
        if (added.isEmpty()) return
        _history.value = (_history.value + added).take(MAX_HISTORY)
        persist()
    }

    @Synchronized
    fun addToPlaylist(name: String, tracks: List<LibraryTrack>) {
        checkReady()
        val current = _playlists.value
        val existing = current.firstOrNull { it.name == name }
        val known = existing?.tracks?.map { it.id }?.toSet().orEmpty()
        val added = tracks.filter { it.id.isNotEmpty() && it.id !in known }.distinctBy { it.id }
        _playlists.value = sortedByName(current.filter { it.name != name } +
            LibraryPlaylist(name, existing?.tracks.orEmpty() + added))
        persist()
    }

    @Synchronized
    fun removeFromPlaylist(name: String, id: String) {
        checkReady()
        _playlists.value = _playlists.value.map {
            if (it.name == name) LibraryPlaylist(name, it.tracks.filter { track -> track.id != id }) else it
        }
        persist()
    }

    @Synchronized
    fun renamePlaylist(from: String, to: String): Boolean {
        checkReady()
        val current = _playlists.value
        if (current.none { it.name == from } || current.any { it.name == to }) return false
        _playlists.value = sortedByName(current.map {
            if (it.name == from) LibraryPlaylist(to, it.tracks) else it
        })
        persist()
        return true
    }

    @Synchronized
    fun deletePlaylist(name: String) {
        checkReady()
        _playlists.value = _playlists.value.filter { it.name != name }
        persist()
    }

    private fun checkReady() = check(_ready.value) { "Library migration is pending" }
    private fun sortedByName(list: List<LibraryPlaylist>) = list.sortedBy { it.name.lowercase() }

    // An .m3u file as yewtube writes it: a #EXTM3U header and, per track, a #EXTINF:length,title line followed by
    // the video's URL. Entries whose URL has no video id are skipped, as yewtube skips them. An empty file is an
    // empty list; a file with content but no header (a plain URL list, which yewtube resolves online) is an error.
    private fun readM3u(source: File): List<LibraryTrack> {
        val lines = source.readLines(Charsets.UTF_8)
        if (lines.none { it.isNotBlank() }) return emptyList()
        check(lines.first().startsWith("#EXTM3U")) {
            "${source.name} is not an extended playlist and cannot be imported without network"
        }
        val tracks = mutableListOf<LibraryTrack>()
        var length = 0
        var title: String? = null
        for (line in lines.drop(1)) {
            val pending = title
            if (line.startsWith("#EXTINF:") && pending == null) {
                val body = line.removePrefix("#EXTINF:")
                val comma = body.indexOf(',')
                if (comma > 0) {
                    length = body.substring(0, comma).trim().toIntOrNull() ?: 0
                    title = body.substring(comma + 1).trim()
                }
            } else if (pending != null && line.isNotBlank() && !line.startsWith("#")) {
                val id = VIDEO_ID.find(line)?.groupValues?.get(1)
                if (id != null) tracks += LibraryTrack(id, pending, length.coerceAtLeast(0))
                title = null
            }
        }
        return tracks
    }

    private fun readTracks(array: JSONArray): List<LibraryTrack> = List(array.length()) { index ->
        val item = array.getJSONObject(index)
        val id = item.getString("id")
        require(id.isNotBlank()) { "Invalid track identifier" }
        LibraryTrack(id, item.getString("title"), item.optInt("length"), item.optString("author"),
            item.optString("channel"))
    }

    private fun readPlaylists(root: JSONObject): List<LibraryPlaylist> {
        val result = mutableListOf<LibraryPlaylist>()
        val names = root.keys()
        while (names.hasNext()) {
            val name = names.next()
            result += LibraryPlaylist(name, readTracks(root.getJSONArray(name)))
        }
        return sortedByName(result)
    }

    private fun tracksJson(tracks: List<LibraryTrack>) = JSONArray(tracks.map {
        JSONObject().put("id", it.id).put("title", it.title).put("length", it.lengthSec).put("author", it.author)
            .put("channel", it.channelUrl)
    })

    private fun encode(lists: List<LibraryPlaylist>, tracks: List<LibraryTrack>): String {
        val playlists = JSONObject()
        lists.forEach { playlists.put(it.name, tracksJson(it.tracks)) }
        return JSONObject().put("playlists", playlists).put("history", tracksJson(tracks)).toString()
    }

    private fun writeAtomic(target: File, text: String) {
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    // Serialize under the same monitor and write current state, not a stale queued snapshot.
    private fun persist() {
        scope.launch {
            synchronized(this@LibraryStore) {
                val target = file
                if (target != null && _ready.value) {
                    try {
                        writeAtomic(target, encode(_playlists.value, _history.value))
                        _error.value = null
                    } catch (error: Exception) {
                        report("Cannot save the library", error)
                    }
                }
            }
        }
    }

    private fun report(message: String, cause: Exception) {
        _error.value = message + ": " + (cause.message ?: cause.javaClass.simpleName)
        Log.e("LibraryStore", message, cause)
    }
}
