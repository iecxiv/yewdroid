package iecxiv.yewdroid

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Native options only. Encoder presets remain with the download backend for now. */
object NativeSettingsStore {
    private val lock = Mutex()
    private var file: File? = null
    private val _options = MutableStateFlow<List<ConfigOption>?>(null)
    val options: StateFlow<List<ConfigOption>?> = _options
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val required = setOf("SHOW_VIDEO", "HISTORY", "MAX_RES", "AUDIO_FORMAT",
        "VIDEO_FORMAT", "ORDER", "COLUMNS", "ALWAYS_REPEAT")
    /** LOWRES is optional when reading: a file saved before it existed gets it from the legacy export once. */
    private val keys = required + "LOWRES"

    /** Load existing native settings, or invoke a legacy export exactly once. Never substitute defaults on failure. */
    suspend fun initialize(context: Context, export: suspend () -> String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (_options.value != null) return@withLock true
            val target = File(context.applicationContext.filesDir, "native-settings.json")
            file = target
            val atomic = AtomicFile(target)
            try {
                val exists = target.exists() || File(target.path + ".bak").exists()
                val raw = if (exists) atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() } else export()
                var loaded = decode(raw)
                var changed = !exists
                if (loaded.none { it.key == "LOWRES" }) {
                    val legacy = decode(export()).firstOrNull { it.key == "LOWRES" }
                        ?: error("Legacy export has no LOWRES setting")
                    loaded = loaded + legacy
                    changed = true
                }
                if (changed) write(target, loaded)
                _options.value = loaded
                _error.value = null
                true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    /** Persist first; publish the option only if its value was saved successfully. */
    suspend fun set(key: String, value: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = _options.value ?: return@withLock false
            val old = current.firstOrNull { it.key == key } ?: return@withLock false
            try {
                val updated = when (old.kind) {
                    "bool" -> {
                        require(value in setOf("0", "1", "false", "true"))
                        old.copy(flag = value == "1" || value == "true")
                    }
                    "choice" -> { require(value in old.options); old.copy(value = value) }
                    "columns" -> {
                        require(value.split(' ').filter { it.isNotEmpty() }.all { it in old.options })
                        old.copy(value = value)
                    }
                    else -> error("Unknown option type")
                }
                val next = current.map { if (it.key == key) updated else it }
                write(checkNotNull(file), next)
                _options.value = next
                _error.value = null
                true
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    /**
     * Replaces the options with a complete snapshot (used by the reset to defaults); validated and saved before
     * publishing. LOWRES keeps its current native value: the reset does not touch it, as before.
     */
    suspend fun replace(raw: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val decoded = decode(raw)
                val lowRes = _options.value?.firstOrNull { it.key == "LOWRES" }
                    ?: decoded.firstOrNull { it.key == "LOWRES" }
                val fresh = decoded.filter { it.key != "LOWRES" }
                val loaded = if (lowRes != null) fresh + lowRes else fresh
                write(checkNotNull(file) { "Settings are not loaded yet" }, loaded)
                _options.value = loaded
                _error.value = null
                true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    fun flag(key: String): Boolean? = _options.value?.firstOrNull { it.key == key && it.kind == "bool" }?.flag
    fun value(key: String): String? = _options.value?.firstOrNull { it.key == key }?.value

    private fun decode(raw: String): List<ConfigOption> {
        val array = JSONObject(raw).getJSONArray("options")
        val found = mutableListOf<ConfigOption>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val key = item.getString("key")
            if (key !in keys) continue
            require(found.none { it.key == key }) { "Duplicate setting: $key" }
            val kind = item.getString("kind")
            require(kind in setOf("bool", "choice", "columns"))
            val values = item.getJSONArray("options")
            val choices = List(values.length()) { values.getString(it) }
            val option = ConfigOption(key, kind, item.getBoolean("flag"), item.getString("value"), choices)
            if (kind == "choice") require(option.value in choices) { "Invalid value for $key" }
            if (key == "MAX_RES") require(option.value.toInt() > 0)
            found += option
        }
        require(found.map { it.key }.toSet().containsAll(required)) { "Incomplete legacy settings export" }
        return found
    }

    private fun write(target: File, options: List<ConfigOption>) {
        val array = JSONArray(options.map {
            JSONObject().put("key", it.key).put("kind", it.kind).put("flag", it.flag)
                .put("value", it.value).put("options", JSONArray(it.options))
        })
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(JSONObject().put("options", array).toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}
