package iecxiv.yewdroid

import android.content.Context
import android.os.Environment
import com.chaquo.python.Python
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Download queue state for the native client; the work itself runs in Python (android_downloads). */
object DownloadHub {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _downloads = MutableStateFlow(DownloadsState())
    val downloads: StateFlow<DownloadsState> = _downloads
    private val _formats = MutableStateFlow<FormatsState?>(null)
    val formats: StateFlow<FormatsState?> = _formats

    /** Application context (set in App.onCreate); used to start [DownloadService]. */
    @Volatile var appContext: Context? = null

    private fun module() = Python.getInstance().getModule("android_downloads")

    /**
     * Loads the saved download list (called once at startup, after Python has started) and tells the download
     * engine where to work: the app's external Download folder, or its private Downloads folder without it.
     * When the setting to clear the list on closing is on, the finished downloads left from the last run
     * (including interrupted ones) are removed right away.
     */
    fun restore() {
        val context = appContext ?: return
        scope.launch {
            val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "Downloads")
            runCatching {
                module().callAttr("configure", File(context.filesDir, "downloads.json").absolutePath, folder.absolutePath)
            }
            if (UiPrefs.clearDownloadsOnClose(context)) {
                runCatching { module().callAttr("clear_finished") }
            }
        }
    }

    /** Called from Python with the JSON of android_downloads.snapshot(). */
    @JvmStatic
    fun update(json: String) {
        runCatching { _downloads.value = parseDownloadsState(json) }
    }

    /** Opens the format picker for a video and loads the options yt-dlp offers for it. */
    fun loadFormats(ytid: String, title: String, kind: String) {
        _formats.value = FormatsState(ytid, title, kind, loading = true)
        scope.launch {
            val result = runCatching {
                appContext?.let { EncoderStore.load(it) }
                parseFormats(module().callAttr("formats", ytid, EncoderStore.selectedName().orEmpty()).toString(), ytid, title, kind)
            }.getOrElse { FormatsState(ytid, title, kind, error = it.message.orEmpty()) }
            val current = _formats.value
            // Ignore the answer if the picker was dismissed or replaced meanwhile.
            if (current != null && current.ytid == ytid && current.kind == kind) _formats.value = result
        }
    }

    fun dismissFormats() {
        _formats.value = null
    }

    fun start(state: FormatsState, option: FormatOption) {
        val context = appContext
        // With the Wi-Fi only setting on, nothing is queued on mobile data: the picker shows why.
        if (context != null && NetPrefs.downloadsWifiOnly(context) && NetPrefs.onMetered(context)) {
            _formats.value = FormatsState(state.ytid, state.title, state.kind,
                error = context.getString(R.string.net_downloads_wifi_only))
            return
        }
        _formats.value = null
        // Keeps the process alive and shows the progress notification while the queue works.
        appContext?.let { DownloadService.start(it) }
        scope.launch {
            val audio = state.kind == "audio"
            val context = appContext
            val presetsReady = !audio || (context != null && EncoderStore.load(context))
            // The preset and the keep-original switch as they are now are the ones this download uses.
            val profile = if (audio && presetsReady) EncoderStore.selectedProfileJson().orEmpty() else ""
            val keep = audio && presetsReady && EncoderStore.state.value?.keepOriginal == true
            val problem = if (presetsReady) "" else (EncoderStore.error.value ?: "Encoding presets are not available")
            runCatching {
                module().callAttr("enqueue", state.ytid, state.title, state.kind, option.id, option.label, profile, keep, problem)
            }
        }
    }

    fun cancel(id: Int) {
        scope.launch { runCatching { module().callAttr("cancel", id) } }
    }

    /** Removes one finished download from the list; the saved file stays. */
    fun remove(id: Int) {
        scope.launch { runCatching { module().callAttr("remove", id) } }
    }

    fun clearFinished() {
        scope.launch { runCatching { module().callAttr("clear_finished") } }
    }
}
