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
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** How far a track got the last time it played: [positionMs] of [durationMs] (0 when the player gave none). */
data class PlayedProgress(val positionMs: Long, val durationMs: Long, val at: Long) {
    /** From 0 to 1; [lengthSec] is the length the track is listed with, used when the player gave no duration. */
    fun fraction(lengthSec: Int): Float {
        val total = if (durationMs > 0) durationMs else lengthSec * 1000L
        return if (total > 0) (positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
}

/**
 * Where each track got to the last time it played, kept in play-progress.json. A track only has an entry once it has
 * really sounded, so the lists draw nothing for tracks that never played. At most [MAX] tracks are kept (the latest).
 */
object PlayProgress {
    private const val FILE = "play-progress.json"
    private const val MAX = 1000
    private const val SAVE_EVERY_MS = 15_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var file: File? = null
    private var lastSave = 0L
    private var dirty = false
    private val _entries = MutableStateFlow<Map<String, PlayedProgress>>(emptyMap())
    val entries: StateFlow<Map<String, PlayedProgress>> = _entries

    /** Reads the saved progress. What was recorded in memory before the file was read wins over the file. */
    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        synchronized(this@PlayProgress) {
            if (file != null) return@synchronized
            val target = File(context.applicationContext.filesDir, FILE)
            var saved = emptyMap<String, PlayedProgress>()
            try {
                if (target.isFile || File(target.path + ".bak").isFile) {
                    val root = JSONObject(AtomicFile(target).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
                    val array = root.getJSONArray("items")
                    saved = buildMap {
                        for (i in 0 until array.length()) {
                            val item = array.getJSONObject(i)
                            put(item.getString("id"), PlayedProgress(item.optLong("pos"), item.optLong("dur"), item.optLong("at")))
                        }
                    }
                }
            } catch (error: Exception) {
                // Unreadable: nothing is written over it, progress then lives only in memory.
                Log.e("PlayProgress", "Cannot read the play progress", error)
                return@synchronized
            }
            file = target
            val memory = _entries.value
            _entries.value = trim(saved + memory)
            dirty = memory.isNotEmpty()
        }
    }

    fun has(id: String): Boolean = _entries.value.containsKey(id)

    /** The track [id] is at [positionMs]. Saved to disk at most every 15 seconds. */
    @Synchronized
    fun update(id: String, positionMs: Long, durationMs: Long) {
        if (id.isEmpty() || positionMs <= 0L) return
        val now = System.currentTimeMillis()
        val duration = if (durationMs > 0) durationMs else _entries.value[id]?.durationMs ?: 0L
        _entries.value = trim(_entries.value + (id to PlayedProgress(positionMs, duration, now)))
        dirty = true
        if (now - lastSave >= SAVE_EVERY_MS) writeNow()
    }

    /** The track [id] was played to its end. */
    @Synchronized
    fun finish(id: String, lengthMs: Long) {
        if (id.isEmpty()) return
        val duration = _entries.value[id]?.durationMs?.takeIf { it > 0 } ?: lengthMs
        if (duration <= 0L) return
        _entries.value = trim(_entries.value + (id to PlayedProgress(duration, duration, System.currentTimeMillis())))
        dirty = true
    }

    /** Writes pending changes now (on a background thread); used when playback stops. */
    fun flush() {
        scope.launch { synchronized(this@PlayProgress) { if (dirty) writeNow() } }
    }

    private fun trim(map: Map<String, PlayedProgress>): Map<String, PlayedProgress> =
        if (map.size <= MAX) map else map.entries.sortedByDescending { it.value.at }.take(MAX).associate { it.key to it.value }

    // Called with the lock held. Does nothing until the file has been read, so an unread file is never overwritten.
    private fun writeNow() {
        val target = file ?: return
        lastSave = System.currentTimeMillis()
        dirty = false
        val array = JSONArray(_entries.value.map { (id, p) ->
            JSONObject().put("id", id).put("pos", p.positionMs).put("dur", p.durationMs).put("at", p.at)
        })
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(JSONObject().put("items", array).toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            dirty = true
            Log.e("PlayProgress", "Cannot save the play progress", error)
        }
    }
}
