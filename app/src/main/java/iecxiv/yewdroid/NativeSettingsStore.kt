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

private val RESOLUTIONS = listOf(360, 480, 720, 1080, 1440, 2160)
private val COLUMN_NAMES = listOf("views", "date", "time", "user")

/**
 * The app's options, kept in native-settings.json. The first time (no such file) they are taken from the files the
 * old yewtube session left in the app's storage, read directly: config/mps-youtube/config.json and lowres_mode.txt.
 * Without those files it is a fresh install and the defaults apply. An old file that exists but cannot be read is an
 * error: nothing is overwritten and no default is substituted.
 */
object NativeSettingsStore {
    private val lock = Mutex()
    private var file: File? = null
    private val _options = MutableStateFlow<List<ConfigOption>?>(null)
    val options: StateFlow<List<ConfigOption>?> = _options
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val required = setOf("SHOW_VIDEO", "HISTORY", "MAX_RES", "AUDIO_FORMAT",
        "VIDEO_FORMAT", "ORDER", "COLUMNS", "ALWAYS_REPEAT")
    /** LOWRES is optional when reading: a file saved before it existed gets it from lowres_mode.txt once. */
    private val keys = required + "LOWRES"

    suspend fun initialize(context: Context): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (_options.value != null) return@withLock true
            val files = context.applicationContext.filesDir
            val target = File(files, "native-settings.json")
            file = target
            try {
                val exists = target.exists() || File(target.path + ".bak").exists()
                var loaded = if (exists) {
                    decode(AtomicFile(target).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
                } else {
                    fromLegacy(files)
                }
                var changed = !exists
                if (loaded.none { it.key == "LOWRES" }) {
                    loaded = loaded + legacyLowRes(files)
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

    /** Every option back to its default; LOWRES keeps its current value (the reset has never touched it). */
    suspend fun resetToDefaults(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = _options.value ?: return@withLock false
            try {
                val lowRes = current.firstOrNull { it.key == "LOWRES" }
                val loaded = build(JSONObject()) + listOfNotNull(lowRes)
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

    /** The options with the values of [saved] (yewtube's config.json) and the defaults for what it does not have. */
    private fun build(saved: JSONObject): List<ConfigOption> {
        fun text(key: String, default: String) = if (saved.has(key)) saved.getString(key) else default
        fun flag(key: String, default: Boolean) = if (saved.has(key)) saved.getBoolean(key) else default
        val maxRes = if (saved.has("MAX_RES")) saved.getInt("MAX_RES") else 2160
        val built = listOf(
            ConfigOption("AUDIO_FORMAT", "choice", false, text("AUDIO_FORMAT", "auto"), listOf("auto", "webm", "m4a")),
            ConfigOption("VIDEO_FORMAT", "choice", false, text("VIDEO_FORMAT", "auto"), listOf("auto", "webm", "mp4", "3gp")),
            ConfigOption("MAX_RES", "choice", false, maxRes.toString(),
                (RESOLUTIONS + maxRes).distinct().sorted().map { it.toString() }),
            normalize(ConfigOption("ORDER", "choice", false, text("ORDER", "relevance"),
                listOf("relevance", "date", "views", "rating", "title"))),
            normalize(ConfigOption("COLUMNS", "columns", false, text("COLUMNS", "date user"), COLUMN_NAMES)),
            ConfigOption("SHOW_VIDEO", "bool", flag("SHOW_VIDEO", true), "", emptyList()),
            ConfigOption("ALWAYS_REPEAT", "bool", flag("ALWAYS_REPEAT", false), "", emptyList()),
            ConfigOption("HISTORY", "bool", flag("HISTORY", true), "", emptyList())
        )
        built.forEach(::check)
        return built
    }

    /**
     * Drops what the app cannot offer. Sorting by rating is not possible, so a saved rating order becomes relevance.
     * The result details are only views, date, time and user, the fields a result has: the other names that yewtube
     * had are removed from the choices and from the saved value.
     */
    private fun normalize(option: ConfigOption): ConfigOption {
        if (option.key == "ORDER") {
            return option.copy(
                value = if (option.value == "rating") "relevance" else option.value,
                options = option.options.filter { it != "rating" }
            )
        }
        if (option.key == "COLUMNS") {
            val kept = option.value.split(' ').filter { it.substringBefore(":").trim().lowercase() in COLUMN_NAMES }
            return option.copy(value = kept.joinToString(" "), options = COLUMN_NAMES)
        }
        return option
    }

    private fun fromLegacy(files: File): List<ConfigOption> {
        val legacy = File(files, "config/mps-youtube/config.json")
        val saved = if (legacy.isFile) JSONObject(legacy.readText(Charsets.UTF_8)) else JSONObject()
        return build(saved)
    }

    /** What to do when a video has nothing within MAX_RES: "audio" only if lowres_mode.txt says so, else "up". */
    private fun legacyLowRes(files: File): ConfigOption {
        val saved = File(files, "lowres_mode.txt").takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
        return ConfigOption("LOWRES", "choice", false, if (saved == "audio") "audio" else "up", listOf("up", "audio"))
    }

    private fun check(option: ConfigOption) {
        if (option.kind == "choice") require(option.value in option.options) { "Invalid value for ${option.key}" }
        if (option.key == "MAX_RES") require(option.value.toInt() > 0)
    }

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
            val option = normalize(ConfigOption(key, kind, item.getBoolean("flag"), item.getString("value"), choices))
            check(option)
            found += option
        }
        require(found.map { it.key }.toSet().containsAll(required)) { "Incomplete settings file" }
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
