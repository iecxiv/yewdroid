package iecxiv.yewdroid

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One video kept in a saved playlist or in the history. */
data class LibraryTrack(
    val id: String,
    val title: String,
    val lengthSec: Int = 0,
    val author: String = ""
)

/** A saved playlist: its name and its videos in order. */
data class LibraryPlaylist(val name: String, val tracks: List<LibraryTrack>)

/**
 * The saved playlists and the play history, kept by the app itself in library.json (in the app's files folder), so
 * they no longer depend on the yewtube session. The first time, [importFromPython] copies what yewtube had.
 * Every change is applied to the flows at once and written to the file in the background.
 */
object LibraryStore {
    private const val FILE = "library.json"
    private const val MAX_HISTORY = 500
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private var file: File? = null

    private val _playlists = MutableStateFlow<List<LibraryPlaylist>>(emptyList())
    /** The saved playlists, sorted by name. */
    val playlists: StateFlow<List<LibraryPlaylist>> = _playlists
    private val _history = MutableStateFlow<List<LibraryTrack>>(emptyList())
    /** The history, the most recently played first. */
    val history: StateFlow<List<LibraryTrack>> = _history
    private val _ready = MutableStateFlow(false)
    /** True once the library was read from its file or imported from yewtube. */
    val ready: StateFlow<Boolean> = _ready

    /**
     * Reads the library file. Returns false when there is none yet (the first start after the update, when the
     * data still has to be imported from yewtube) or when it could not be read (it is then set aside as .bad).
     */
    @Synchronized
    fun load(context: Context): Boolean {
        val target = File(context.applicationContext.filesDir, FILE)
        file = target
        if (_ready.value) return true
        if (!target.isFile) return false
        return try {
            val root = JSONObject(target.readText())
            _playlists.value = readPlaylists(root.optJSONObject("playlists"))
            _history.value = readTracks(root.optJSONArray("history"))
            _ready.value = true
            true
        } catch (error: Exception) {
            Log.e("LibraryStore", "Cannot read the library", error)
            runCatching { target.renameTo(File(target.parentFile, "$FILE.bad")) }
            false
        }
    }

    /**
     * Takes the playlists and the history out of the JSON that yt_client.export_library() makes and keeps them.
     * yewtube lists the history oldest first; here it is newest first.
     */
    @Synchronized
    fun importFromPython(json: String) {
        val root = JSONObject(json)
        _playlists.value = readPlaylists(root.optJSONObject("playlists"))
        _history.value = readTracks(root.optJSONArray("history")).reversed().take(MAX_HISTORY)
        _ready.value = true
        persist()
    }

    /** Adds a played video on top of the history; if it was there already it moves up instead of repeating. */
    @Synchronized
    fun record(track: LibraryTrack) {
        if (track.id.isEmpty()) return
        _history.value = (listOf(track) + _history.value.filter { it.id != track.id }).take(MAX_HISTORY)
        persist()
    }

    @Synchronized
    fun removeFromHistory(id: String) {
        _history.value = _history.value.filter { it.id != id }
        persist()
    }

    @Synchronized
    fun clearHistory() {
        _history.value = emptyList()
        persist()
    }

    /** Adds videos to the playlist [name], creating it when it does not exist; videos already in it are skipped. */
    @Synchronized
    fun addToPlaylist(name: String, tracks: List<LibraryTrack>) {
        val current = _playlists.value
        val existing = current.firstOrNull { it.name == name }
        val known = existing?.tracks?.map { it.id }?.toSet().orEmpty()
        val added = tracks.filter { it.id.isNotEmpty() && it.id !in known }.distinctBy { it.id }
        val updated = LibraryPlaylist(name, existing?.tracks.orEmpty() + added)
        _playlists.value = sortedByName(current.filter { it.name != name } + updated)
        persist()
    }

    @Synchronized
    fun removeFromPlaylist(name: String, id: String) {
        _playlists.value = _playlists.value.map {
            if (it.name == name) LibraryPlaylist(name, it.tracks.filter { track -> track.id != id }) else it
        }
        persist()
    }

    /** Renames a playlist; false when [to] is taken or [from] does not exist. */
    @Synchronized
    fun renamePlaylist(from: String, to: String): Boolean {
        val current = _playlists.value
        if (current.none { it.name == from } || current.any { it.name == to }) return false
        _playlists.value = sortedByName(current.map { if (it.name == from) LibraryPlaylist(to, it.tracks) else it })
        persist()
        return true
    }

    @Synchronized
    fun deletePlaylist(name: String) {
        _playlists.value = _playlists.value.filter { it.name != name }
        persist()
    }

    private fun sortedByName(list: List<LibraryPlaylist>) = list.sortedBy { it.name.lowercase() }

    private fun readTracks(array: JSONArray?): List<LibraryTrack> {
        if (array == null) return emptyList()
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            LibraryTrack(
                id = item.optString("id"),
                title = item.optString("title"),
                lengthSec = item.optInt("length"),
                author = item.optString("author")
            )
        }.filter { it.id.isNotEmpty() }
    }

    private fun readPlaylists(objectOf: JSONObject?): List<LibraryPlaylist> {
        if (objectOf == null) return emptyList()
        val result = mutableListOf<LibraryPlaylist>()
        val names = objectOf.keys()
        while (names.hasNext()) {
            val name = names.next()
            result += LibraryPlaylist(name, readTracks(objectOf.optJSONArray(name)))
        }
        return sortedByName(result)
    }

    private fun tracksJson(tracks: List<LibraryTrack>): JSONArray = JSONArray(tracks.map {
        JSONObject().put("id", it.id).put("title", it.title).put("length", it.lengthSec).put("author", it.author)
    })

    /** The whole library as JSON, as it is written to the file. */
    private fun toJson(): String {
        val playlists = JSONObject()
        _playlists.value.forEach { playlists.put(it.name, tracksJson(it.tracks)) }
        return JSONObject().put("playlists", playlists).put("history", tracksJson(_history.value)).toString()
    }

    /** Writes the library in the background: to a temporary file first, then renamed over the real one. */
    private fun persist() {
        val target = file ?: return
        val text = toJson()
        scope.launch {
            writeLock.withLock {
                try {
                    val temp = File(target.parentFile, "$FILE.tmp")
                    temp.writeText(text)
                    if (!temp.renameTo(target)) {
                        target.writeText(text)
                        temp.delete()
                    }
                } catch (error: Exception) {
                    Log.e("LibraryStore", "Cannot save the library", error)
                }
            }
        }
    }
}
