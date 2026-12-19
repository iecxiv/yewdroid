package iecxiv.yewdroid

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Longest the "getting the video" notice stays up when nothing ends it (ms): the first extraction can take a while. */
private const val PLAY_PENDING_MS = 45_000L

/** What was playing when the app was left: the queue, the track in it and the second reached. */
class ResumeState(val items: List<NpItem>, val index: Int, val positionMs: Long)

/**
 * What the screens and the media service share about playback: the player, what is playing, the queue shown, shuffle
 * and repeat. The queue itself is [NativePlayback]; this object only holds the state and drives the ExoPlayer.
 * (The name is kept from the time of the yewtube terminal, which no longer exists.)
 */
object TerminalHub {
    private val _queue = MutableStateFlow(QueueState())
    val queue: StateFlow<QueueState> = _queue
    val playing = MutableStateFlow(false)
    val audioOn = MutableStateFlow(false)
    val nowPlaying = MutableStateFlow("")
    val videoOn = MutableStateFlow(false)
    val videoAspect = MutableStateFlow(16f / 9f)
    val positionMs = MutableStateFlow(0L)
    val durationMs = MutableStateFlow(0L)
    /** Shuffle chosen in the player (the tracks after the current one are mixed). */
    val shuffle = MutableStateFlow(false)
    /** Repeat chosen in the player: 0 = off, 1 = the list, 2 = the current track. */
    val repeat = MutableStateFlow(0)
    /** Playback speed chosen in the player (1.0 is normal); it is kept between runs. */
    val speed = MutableStateFlow(1f)
    /** When the sleep timer pauses playback (epoch ms), or 0 when it is off. */
    val sleepAt = MutableStateFlow(0L)
    /**
     * True while the video of a track is being found, whatever started the wait: a tap on a result, next,
     * previous, a tap in the queue, the automatic advance at the end of a track, or a restart after a
     * setting changed. The screens show "Getting the video" while it is true.
     */
    val loadingPlay = MutableStateFlow(false)
    /**
     * True while the queue waits for the connection to come back: the same track is tried again by itself, so the
     * screens say there is no connection instead of "Getting the video".
     */
    val offline = MutableStateFlow(false)
    /**
     * Queue entry the user just chose (next, previous or a tap in the queue) while its video is still being
     * found, so the queue can mark it at once. Null when nothing is pending; cleared when a track starts.
     */
    val pendingIndex = MutableStateFlow<Int?>(null)
    /** Number of the result tapped to play while its video is found (kept for the lists; nothing sets it now). */
    val pendingResult = MutableStateFlow<Int?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var exo: ExoPlayer? = null
    @Volatile private var appContext: Context? = null
    /** The "show video" setting the last time it was looked at (null before the first look). */
    @Volatile private var lastShowVideo: Boolean? = null
    /** When the "getting the video" notice was last raised (ms), so an old timeout cannot clear a newer one. */
    @Volatile private var loadingSince = 0L
    /** True once the current track really sounded. */
    @Volatile private var sounded = false
    /** True when Android refused audio focus to a track that never started: it starts when the app is in front. */
    @Volatile private var resumeOnForeground = false
    private var surface: SurfaceView? = null
    /** True while the video is shown in the mini player, where it does not keep the screen on. */
    private var miniVideo = false
    private var started = false
    private var sleepJob: Job? = null
    private var saveTicks = 0

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && playing.value) NativePlayback.onEnded()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            audioOn.value = isPlaying
            if (isPlaying) sounded = true
            updateKeepScreenOn()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Android does not give audio focus to an app in the background, which is what happens when a slow
            // track finishes loading after the user left: the player pauses itself before it ever sounded.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS &&
                playing.value && !sounded
            ) {
                resumeOnForeground = true
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                videoAspect.value = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            onWrite("[player] ${error.errorCodeName}")
            if (!playing.value) return
            val lostNetwork = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                appContext?.let { !NetworkWatcher.isOnline(it) } == true
            if (lostNetwork) {
                // The track is tried again from where it stopped once the connection is back; the queue stays.
                NativePlayback.onNetworkError(exo?.currentPosition ?: positionMs.value)
            } else {
                NativePlayback.onError()
            }
        }
    }

    private fun text(id: Int, fallback: String): String = appContext?.getString(id) ?: fallback

    fun registerPlayer(p: ExoPlayer) {
        exo = p
        p.addListener(listener)
        p.setPlaybackSpeed(speed.value)
        DownloadHub.appContext?.let { AudioEq.attach(it, p.audioSessionId) }
        surface?.let { p.setVideoSurfaceView(it) }
    }

    fun unregisterPlayer() {
        exo?.removeListener(listener)
        exo = null
        AudioEq.release()
    }

    /**
     * Raises the "getting the video" notice. It goes away when a track starts or playback stops, or after
     * [PLAY_PENDING_MS] if neither happens.
     */
    private fun showLoading() {
        val stamp = System.currentTimeMillis()
        loadingSince = stamp
        loadingPlay.value = true
        scope.launch {
            delay(PLAY_PENDING_MS)
            if (loadingSince == stamp) loadingPlay.value = false
        }
    }

    /**
     * Keeps the screen from turning off while a video is showing and playing in the expanded player or
     * fullscreen. It may turn off when the video is paused, the track is audio only, or the video is only in
     * the mini player. Runs on the main thread, where the views live.
     */
    private fun updateKeepScreenOn() {
        surface?.keepScreenOn = audioOn.value && videoOn.value && playing.value && !miniVideo
    }

    /** The mini player calls this while it shows the video, so that video does not keep the screen on. */
    fun setMiniVideo(on: Boolean) {
        miniVideo = on
        updateKeepScreenOn()
    }

    /**
     * Moving the video to another view (mini player, expanded player, fullscreen) gives the player a new
     * surface. If the track then starts over, it is put back where it was a moment before.
     */
    fun attachSurface(view: SurfaceView) {
        surface = view
        updateKeepScreenOn()
        val p = exo ?: return
        val position = p.currentPosition
        val title = nowPlaying.value
        p.setVideoSurfaceView(view)
        keepPosition(position, title)
    }

    fun detachSurface(view: SurfaceView) {
        view.keepScreenOn = false
        if (surface === view) surface = null
        exo?.clearVideoSurfaceView(view)
    }

    private fun keepPosition(position: Long, title: String) {
        if (position < 3000L || !playing.value) return
        main.postDelayed({
            val p = exo ?: return@postDelayed
            if (playing.value && nowPlaying.value == title && p.currentPosition + 2000L < position) {
                p.seekTo(position)
            }
        }, 1000L)
    }

    /** The app is in front again: a track that Android would not let start in the background starts now. */
    fun onAppForeground() {
        if (!resumeOnForeground) return
        resumeOnForeground = false
        if (playing.value) main.post { exo?.play() }
    }

    /**
     * Starts the player clock (position and duration, once a second). [cols] and [rows] are kept only for the
     * caller, which still passes them.
     */
    @Synchronized
    fun ensureStarted(ctx: Context, cols: Int, rows: Int) {
        if (started) return
        started = true
        appContext = ctx.applicationContext
        speed.value = ctx.applicationContext.getSharedPreferences("yewdroid_player", Context.MODE_PRIVATE)
            .getFloat("speed", 1f)
        scope.launch { PlayProgress.load(ctx.applicationContext) }
        scope.launch { tick() }
    }

    /** The queue entry that is sounding now; null while a track is loading, offline or has not sounded yet. */
    private fun currentTrackId(): String? =
        if (loadingPlay.value || offline.value || !sounded) null else NativePlayback.currentId()

    private suspend fun tick() {
        while (true) {
            delay(1000)
            if (playing.value) {
                val (posMs, durMs, trackId) = withContext(Dispatchers.Main) {
                    Triple(exo?.currentPosition ?: 0L, exo?.duration ?: C.TIME_UNSET, currentTrackId())
                }
                positionMs.value = posMs
                durationMs.value = if (durMs == C.TIME_UNSET || durMs < 0) 0L else durMs
                saveTicks++
                if (saveTicks % 5 == 0) saveResume()
                if (trackId != null && posMs > 0L && (saveTicks % 5 == 0 || !PlayProgress.has(trackId))) {
                    PlayProgress.update(trackId, posMs, durationMs.value)
                }
            }
            applyVideoSetting()
        }
    }

    /**
     * When the "show video" setting changes (in Settings) the track that is playing is started again with the
     * other kind of stream, resuming where it was.
     */
    private suspend fun applyVideoSetting() {
        val wanted = runCatching { NativeSettingsStore.flag("SHOW_VIDEO") }.getOrNull() ?: return
        val previous = lastShowVideo
        lastShowVideo = wanted
        if (previous != null && previous != wanted && playing.value) {
            val at = positionMs.value
            showLoading()
            withContext(Dispatchers.Main) { NativePlayback.restartCurrent(at) }
        }
    }

    /** What the player and the app report goes to Logcat (tag TerminalHub). */
    fun onWrite(s: String) {
        val line = s.trim()
        if (line.isNotEmpty()) Log.d("TerminalHub", line)
    }

    /** Skips to track [index] of the playback queue. */
    fun jumpTo(index: Int) {
        NativePlayback.jumpTo(index)
    }

    /** Turns shuffle on or off; the queue shown is re-read because its order changes. */
    fun toggleShuffle() {
        shuffle.value = !shuffle.value
        main.post { NativePlayback.onModeChanged() }
    }

    /** Cycles the repeat mode: off, the list, the current track. */
    fun cycleRepeat() {
        repeat.value = (repeat.value + 1) % 3
        main.post { NativePlayback.onModeChanged() }
    }

    /** Sets the repeat mode (0 = off, 1 = the list, 2 = the current track), e.g. from a car over Bluetooth. */
    fun setRepeat(value: Int) {
        repeat.value = value
        main.post { NativePlayback.onModeChanged() }
    }

    /** Sets the playback speed and keeps it for the next runs. */
    fun setSpeed(value: Float) {
        speed.value = value
        appContext?.getSharedPreferences("yewdroid_player", Context.MODE_PRIVATE)?.edit()?.putFloat("speed", value)?.apply()
        main.post { exo?.setPlaybackSpeed(value) }
    }

    /** Goes to the next speed of 0.75, 1, 1.25, 1.5 and 2, and back to 0.75 after 2. */
    fun cycleSpeed() {
        val steps = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        setSpeed(steps.firstOrNull { it > speed.value + 0.01f } ?: steps.first())
    }

    /** Pauses playback after [minutes]; 0 turns the timer off. Pausing keeps the queue, so it can be resumed. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            sleepAt.value = 0L
            return
        }
        sleepAt.value = System.currentTimeMillis() + minutes * 60_000L
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            sleepAt.value = 0L
            main.post { exo?.playWhenReady = false }
        }
    }

    private fun resumePrefs(ctx: Context? = appContext) = ctx?.getSharedPreferences("yewdroid_player", Context.MODE_PRIVATE)

    /** Keeps the queue, the track and the second reached, so the app can offer to continue next time. */
    private fun saveResume() {
        val prefs = resumePrefs() ?: return
        val state = _queue.value
        if (state.items.isEmpty() || state.index !in state.items.indices) return
        val from = (state.index - 20).coerceAtLeast(0)
        val array = JSONArray()
        for (item in state.items.drop(from).take(300)) {
            array.put(
                JSONObject().put("id", item.id).put("title", item.title)
                    .put("author", item.author).put("len", item.lengthSec)
            )
        }
        val json = JSONObject().put("items", array).put("index", state.index - from).put("pos", positionMs.value)
        prefs.edit().putString("resume", json.toString()).apply()
    }

    /** What was playing last time, or null when nothing was kept or it cannot be read. */
    fun loadResume(ctx: Context): ResumeState? {
        val raw = resumePrefs(ctx.applicationContext)?.getString("resume", null) ?: return null
        return try {
            val json = JSONObject(raw)
            val array = json.getJSONArray("items")
            val items = (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                NpItem(o.getString("id"), o.optString("title"), o.optString("author"), o.optInt("len"))
            }
            val index = json.optInt("index")
            if (index in items.indices) ResumeState(items, index, json.optLong("pos")) else null
        } catch (_: Exception) {
            null
        }
    }

    fun clearResume(ctx: Context) {
        resumePrefs(ctx.applicationContext)?.edit()?.remove("resume")?.apply()
    }

    /**
     * Starts a track of the queue: sets what the screens show and gives the stream to the player. [startMs] is where
     * to begin (a track started again after a setting changed resumes there).
     */
    fun playNative(url: String, title: String, artist: String, video: Boolean, startMs: Long = 0L) {
        loadingPlay.value = false
        offline.value = false
        resumeOnForeground = false
        sounded = false
        nowPlaying.value = title
        videoOn.value = video
        positionMs.value = startMs
        durationMs.value = 0L
        playing.value = true
        // The MAX_RES setting also limits the quality the player picks by itself (HLS has no fixed stream to choose).
        val maxHeight = runCatching {
            NativeSettingsStore.options.value?.firstOrNull { it.key == "MAX_RES" }?.value?.toIntOrNull()
        }.getOrNull()?.takeIf { it > 0 }
        main.post {
            val p = exo
            if (p == null) {
                onWrite(text(R.string.player_unavailable, "[player] playback service unavailable"))
                playing.value = false
            } else {
                val meta = MediaMetadata.Builder().setTitle(title).setArtist(artist).build()
                p.repeatMode = Player.REPEAT_MODE_OFF
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(Int.MAX_VALUE, maxHeight ?: Int.MAX_VALUE).build()
                p.setMediaItem(MediaItem.Builder().setUri(url).setMediaMetadata(meta).build(), startMs)
                p.setPlaybackSpeed(speed.value)
                p.prepare()
                p.play()
            }
            updateKeepScreenOn()
        }
    }

    /** The queue shown in the players (the queue publishes it here). */
    fun setQueueState(state: QueueState) {
        _queue.value = state
        pendingIndex.value = null
    }

    /** The queue ended or was stopped: nothing plays and nothing is pending any more. */
    fun stopNative() {
        loadingPlay.value = false
        offline.value = false
        resumeOnForeground = false
        playing.value = false
        nowPlaying.value = ""
        videoOn.value = false
        positionMs.value = 0L
        durationMs.value = 0L
        _queue.value = QueueState()
        pendingIndex.value = null
        sleepJob?.cancel()
        sleepAt.value = 0L
        main.post {
            exo?.stop()
            exo?.clearMediaItems()
            updateKeepScreenOn()
        }
    }

    fun seekTo(ms: Long) {
        positionMs.value = ms
        main.post { exo?.seekTo(ms) }
    }

    fun control(action: String) {
        when (action) {
            "next", "prev", "stop" -> NativePlayback.control(action)
            "toggle" -> main.post { exo?.let { it.playWhenReady = !it.playWhenReady } }
            "seekf" -> main.post { exo?.let { it.seekTo(it.currentPosition + 10_000) } }
            "seekb" -> main.post { exo?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) } }
        }
    }
}
