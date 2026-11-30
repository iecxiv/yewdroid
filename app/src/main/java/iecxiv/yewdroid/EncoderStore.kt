package iecxiv.yewdroid

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One encoding preset, as in yewtube's transcode file. [command] is empty for the preset "None". */
data class EncoderProfile(val name: String, val ext: String, val valid: String, val command: String)

data class EncoderState(val profiles: List<EncoderProfile>, val selected: String, val keepOriginal: Boolean) {
    val selectedProfile: EncoderProfile get() = profiles.firstOrNull { it.name == selected } ?: profiles.first()
}

data class EncoderDocument(val text: String, val sha256: String, val path: String)

private val BACKSLASH = 92.toChar()
private val SINGLE_QUOTE = 39.toChar()
private val DOUBLE_QUOTE = 34.toChar()
private val EXTENSION = Regex("[A-Za-z0-9]+")
private val EXTENSION_LIST = Regex("[A-Za-z0-9]+(?:,[A-Za-z0-9]+)*")
private val TRUE_WORDS = setOf("true", "yes", "enabled", "on")
private val FALSE_WORDS = setOf("false", "no", "disabled", "off")

/**
 * The encoding presets. They live in yewtube's own transcode file (config/mps-youtube/transcode, same format, so
 * the presets and edits already made are kept); without that file the original presets of yewtube are written.
 * The selected preset is kept by name in encoder.json (imported once from yewtube's config.json) and the
 * "keep the original" switch in keep_original.json. No Python is involved.
 */
object EncoderStore {
    const val NONE = "None"
    private const val MAX_BYTES = 120_000
    private val lock = Any()
    private var files: File? = null
    private val none = EncoderProfile(NONE, "COPY", "*", "")
    private val _state = MutableStateFlow<EncoderState?>(null)
    val state: StateFlow<EncoderState?> = _state
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    suspend fun load(context: Context): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) { loadLocked(bind(context)) }
    }

    suspend fun select(name: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = _state.value
            val dir = files
            if (current == null || dir == null || current.profiles.none { it.name == name }) return@synchronized false
            try {
                writeSelection(dir, name)
                _state.value = current.copy(selected = name)
                _error.value = null
                true
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    suspend fun setKeepOriginal(value: Boolean): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = _state.value
            val dir = files
            if (current == null || dir == null) return@synchronized false
            try {
                atomicWrite(File(dir, "keep_original.json"), JSONObject().put("keep", value).toString().toByteArray(Charsets.UTF_8))
                _state.value = current.copy(keepOriginal = value)
                _error.value = null
                true
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    /** The selected preset as JSON for the download engine, or null when "None" (keep the file as it is). */
    fun selectedProfileJson(): String? = _state.value?.selectedProfile?.takeIf { it.ext != "COPY" }?.let {
        JSONObject().put("name", it.name).put("ext", it.ext).put("valid", it.valid).put("command", it.command).toString()
    }

    fun selectedName(): String? = _state.value?.selectedProfile?.takeIf { it.ext != "COPY" }?.name

    /** True when the FFmpeg binaries are packaged in the app. */
    fun ffmpegPackaged(context: Context): Boolean {
        val directory = File(context.applicationInfo.nativeLibraryDir)
        return listOf("libffmpeg.so", "libffprobe.so").all { File(directory, it).let { file -> file.isFile && file.canExecute() } }
    }

    /** The original presets of yewtube. */
    fun defaultText(): String = DEFAULT_TEXT

    /** Blocking: call it off the main thread. */
    fun readDocument(context: Context): EncoderDocument = synchronized(lock) {
        val dir = bind(context)
        val file = ensureTranscode(dir)
        val data = file.readBytes()
        require(data.size <= MAX_BYTES) { "File exceeds the 120 KB editor limit" }
        EncoderDocument(data.toString(Charsets.UTF_8), sha256(data), file.path)
    }

    /**
     * Blocking: call it off the main thread. Validates the text, keeps a .bak copy of the file and replaces it
     * atomically. If the selected preset is gone the selection returns to None. Throws with a readable message.
     */
    fun saveDocument(context: Context, text: String, expected: String): EncoderDocument = synchronized(lock) {
        val dir = bind(context)
        val profiles = parseStrict(text).first
        if (_state.value == null && !loadLocked(dir)) {
            throw IllegalStateException(_error.value ?: "Encoding presets are not available")
        }
        val current = checkNotNull(_state.value)
        val path = ensureTranscode(dir)
        val original = path.readBytes()
        require(sha256(original) == expected) { "The file changed while editing. Cancel and reopen the editor" }
        val data = text.toByteArray(Charsets.UTF_8)
        val selected = if (profiles.any { it.name == current.selected }) current.selected else NONE
        atomicWrite(File(path.path + ".bak"), original)
        try {
            atomicWrite(path, data)
            if (selected != current.selected) writeSelection(dir, selected)
        } catch (failure: Throwable) {
            runCatching { atomicWrite(path, original) }
            runCatching { writeSelection(dir, current.selected) }
            throw failure
        }
        _state.value = current.copy(profiles = profiles, selected = selected)
        _error.value = null
        EncoderDocument(text, sha256(data), path.path)
    }

    private fun bind(context: Context): File {
        val dir = context.applicationContext.filesDir
        files = dir
        return dir
    }

    private fun loadLocked(dir: File): Boolean {
        if (_state.value != null) return true
        return try {
            val file = ensureTranscode(dir)
            val profiles = parseLenient(file.readText(Charsets.UTF_8))
            val selected = readSelection(dir, profiles)
            val keep = runCatching {
                File(dir, "keep_original.json").takeIf { it.isFile }?.let { JSONObject(it.readText(Charsets.UTF_8)).optBoolean("keep") } ?: false
            }.getOrDefault(false)
            _state.value = EncoderState(profiles, selected, keep)
            _error.value = null
            true
        } catch (failure: Exception) {
            _error.value = failure.message ?: failure.javaClass.simpleName
            false
        }
    }

    private fun transcodeFile(dir: File) = File(dir, "config/mps-youtube/transcode")

    private fun ensureTranscode(dir: File): File {
        val file = transcodeFile(dir)
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            atomicWrite(file, DEFAULT_TEXT.toByteArray(Charsets.UTF_8))
        }
        return file
    }

    /** The saved name; the first time, the preset yewtube had selected (config.json, ENCODER is an index). */
    private fun readSelection(dir: File, profiles: List<EncoderProfile>): String {
        val file = File(dir, "encoder.json")
        val name = if (file.isFile) {
            JSONObject(file.readText(Charsets.UTF_8)).getString("selected")
        } else {
            val legacy = File(dir, "config/mps-youtube/config.json")
            val index = if (legacy.isFile) {
                JSONObject(legacy.readText(Charsets.UTF_8)).let { if (it.has("ENCODER")) it.getInt("ENCODER") else 0 }
            } else 0
            val imported = profiles.getOrNull(index)?.name ?: NONE
            writeSelection(dir, imported)
            imported
        }
        return if (profiles.any { it.name == name }) name else NONE
    }

    private fun writeSelection(dir: File, name: String) {
        atomicWrite(File(dir, "encoder.json"), JSONObject().put("selected", name).toString().toByteArray(Charsets.UTF_8))
    }

    private fun atomicWrite(target: File, data: ByteArray) {
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(data)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    /** Reads the file the way yewtube does at start: by the start of each line, forgiving anything else. */
    private fun parseLenient(text: String): List<EncoderProfile> {
        val profiles = mutableListOf(none)
        var name: String? = null
        var ext: String? = null
        var valid: String? = null
        for (line in text.lineSequence()) {
            when {
                line.startsWith("name:") -> name = line.removePrefix("name:").trim()
                line.startsWith("extension:") -> ext = line.removePrefix("extension:").trim()
                line.startsWith("valid for:") -> valid = line.removePrefix("valid for:").trim()
                line.startsWith("command:") -> {
                    val command = line.removePrefix("command:").trim()
                    val n = name
                    val e = ext
                    val v = valid
                    if (n != null && e != null && v != null) {
                        profiles += EncoderProfile(n, e, v, command)
                        name = null
                        ext = null
                        valid = null
                    }
                }
            }
        }
        return profiles
    }

    /** The editor's validation (what is saved must pass it): the presets, None first, and DELETE_ORIGINAL. */
    private fun parseStrict(text: String): Pair<List<EncoderProfile>, Boolean> {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "File exceeds the 120 KB editor limit" }
        val profiles = mutableListOf(none)
        val names = mutableSetOf(NONE)
        var block = mutableMapOf<String, String>()
        var delete = true
        for ((index, raw) in text.lineSequence().withIndex()) {
            val number = index + 1
            fun fail(message: String): Nothing = throw IllegalArgumentException("Line $number: $message")
            if (raw.isBlank() || raw.trimStart().startsWith("#")) continue
            if (raw != raw.trimStart()) fail("Fields must start at the first column, as in the original file")
            if (!raw.contains(':')) fail("Expected a field followed by ':'")
            val key = raw.substringBefore(':')
            val value = raw.substringAfter(':').trim()
            when (key) {
                "ENCODER_PATH", "TRANSCODER_PATH" -> {
                    if (value != "auto") fail("Android uses its bundled FFmpeg; keep this path set to auto")
                }
                "DELETE_ORIGINAL" -> {
                    val word = value.lowercase()
                    if (word !in TRUE_WORDS && word !in FALSE_WORDS) fail("Expected True or False")
                    delete = word in TRUE_WORDS
                }
                "name" -> {
                    if (block.isNotEmpty()) fail("Previous profile has no command")
                    if (value.isEmpty() || value in names) fail("Profile names must be nonempty and unique")
                    names += value
                    block = mutableMapOf("name" to value)
                }
                "extension", "valid for" -> {
                    val field = if (key == "extension") "ext" else "valid"
                    if (block.isEmpty() || field in block) fail("Missing name or repeated field")
                    val pattern = if (field == "ext") EXTENSION else EXTENSION_LIST
                    if (!pattern.matches(value)) fail("Invalid extension list; use comma-separated extensions without spaces")
                    block[field] = value
                }
                "command" -> {
                    if (!listOf("name", "ext", "valid").all { it in block }) fail("A command needs name, extension and valid for")
                    val tokens = try {
                        shellSplit(value)
                    } catch (problem: IllegalArgumentException) {
                        fail(problem.message ?: "Invalid command")
                    }
                    if (tokens.isEmpty() || tokens[0] != "ENCODER_PATH" || "IN" !in tokens ||
                        tokens.none { it == "OUT" || it == "OUT.EXT" }) fail("Use ENCODER_PATH, IN and OUT or OUT.EXT")
                    profiles += EncoderProfile(block.getValue("name"), block.getValue("ext"), block.getValue("valid"), value)
                    block = mutableMapOf()
                }
                else -> fail("Unknown field: $key")
            }
        }
        if (block.isNotEmpty()) throw IllegalArgumentException("Last profile has no command")
        return profiles to delete
    }

    /** Splits a command like a POSIX shell: quotes group words and a backslash escapes the next character. */
    private fun shellSplit(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inToken = false
        var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quote == SINGLE_QUOTE) {
                if (c == SINGLE_QUOTE) quote = null else current.append(c)
            } else if (quote == DOUBLE_QUOTE) {
                if (c == DOUBLE_QUOTE) {
                    quote = null
                } else if (c == BACKSLASH && i + 1 < text.length && (text[i + 1] == DOUBLE_QUOTE || text[i + 1] == BACKSLASH)) {
                    current.append(text[i + 1])
                    i++
                } else {
                    current.append(c)
                }
            } else if (c == SINGLE_QUOTE || c == DOUBLE_QUOTE) {
                quote = c
                inToken = true
            } else if (c == BACKSLASH) {
                if (i + 1 >= text.length) throw IllegalArgumentException("No escaped character")
                current.append(text[i + 1])
                inToken = true
                i++
            } else if (c.isWhitespace()) {
                if (inToken || current.isNotEmpty()) {
                    tokens += current.toString()
                    current.clear()
                    inToken = false
                }
            } else {
                current.append(c)
                inToken = true
            }
            i++
        }
        if (quote != null) throw IllegalArgumentException("No closing quotation")
        if (inToken || current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    private const val DEFAULT_TEXT = """# transcoding presets for mps-youtube
# VERSION 0

# change ENCODER_PATH to the path of ffmpeg / avconv or leave it as auto
# to let mps-youtube attempt to find ffmpeg or avconv
ENCODER_PATH: auto

# Delete original file after encoding it
# Set to False to keep the original downloaded file
DELETE_ORIGINAL: True

# ENCODING PRESETS

# Encode ogg or m4a to mp3 256k
name: MP3 256k
extension: mp3
valid for: ogg,m4a,webm
command: ENCODER_PATH -i IN -codec:a libmp3lame -b:a 256k OUT.EXT

# Encode ogg or m4a to mp3 192k
name: MP3 192k
extension: mp3
valid for: ogg,m4a,webm
command: ENCODER_PATH -i IN -codec:a libmp3lame -b:a 192k OUT.EXT

# Encode ogg or m4a to mp3 highest quality vbr
name: MP3 VBR best
extension: mp3
valid for: ogg,m4a,webm
command: ENCODER_PATH -i IN -codec:a libmp3lame -q:a 0 OUT.EXT

# Encode ogg or m4a to mp3 high quality vbr
name: MP3 VBR good
extension: mp3
valid for: ogg,m4a,webm
command: ENCODER_PATH -i IN -codec:a libmp3lame -q:a 2 OUT.EXT

# Encode m4a to ogg
name: OGG 256k
extension: ogg
valid for: m4a
command: ENCODER_PATH -i IN -codec:a libvorbis -b:a 256k OUT.EXT

# Encode ogg to m4a
name: M4A 256k
extension: m4a
valid for: ogg
command: ENCODER_PATH -i IN -strict experimental -codec:a aac -b:a 256k OUT.EXT

# Encode ogg or m4a to wma v2
name: Windows Media Audio v2
extension: wma
valid for: ogg,m4a
command: ENCODER_PATH -i IN -codec:a wmav2 -q:a 0 OUT.EXT"""
}
