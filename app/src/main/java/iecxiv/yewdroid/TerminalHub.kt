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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Longest the "getting the video" notice stays up when nothing ends it (ms): the first extraction can take a while. */
private const val PLAY_PENDING_MS = 45_000L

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
    /**
     * True while the video of a track is being found, whatever started the wait: a tap on a result, next,
     * previous, a tap in the queue, the automatic advance at the end of a track, or a restart after a
     * setting changed. The screens show "Getting the video" while it is true.
     */
    val loadingPlay = MutableStateFlow(false)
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
            if (playing.value) NativePlayback.onError()
        }
    }

    private fun text(id: Int, fallback: String): String = appContext?.getString(id) ?: fallback

    fun registerPlayer(p: ExoPlayer) {
        exo = p
        p.addListener(listener)
        surface?.let { p.setVideoSurfaceView(it) }
    }

    fun unregisterPlayer() {
        exo?.removeListener(listener)
        exo = null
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
        scope.launch { tick() }
    }

    private suspend fun tick() {
        while (true) {
            delay(1000)
            if (playing.value) {
                val (posMs, durMs) = withContext(Dispatchers.Main) {
                    (exo?.currentPosition ?: 0L) to (exo?.duration ?: C.TIME_UNSET)
                }
                positionMs.value = posMs
                durationMs.value = if (durMs == C.TIME_UNSET || durMs < 0) 0L else durMs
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

    /**
     * Starts a track of the queue: sets what the screens show and gives the stream to the player. [startMs] is where
     * to begin (a track started again after a setting changed resumes there).
     */
    fun playNative(url: String, title: String, artist: String, video: Boolean, startMs: Long = 0L) {
        loadingPlay.value = false
        resumeOnForeground = false
        sounded = false
        nowPlaying.value = title
        videoOn.value = video
        positionMs.value = startMs
        durationMs.value = 0L
        playing.value = true
        main.post {
            val p = exo
            if (p == null) {
                onWrite(text(R.string.player_unavailable, "[player] playback service unavailable"))
                playing.value = false
            } else {
                val meta = MediaMetadata.Builder().setTitle(title).setArtist(artist).build()
                p.repeatMode = Player.REPEAT_MODE_OFF
                p.setMediaItem(MediaItem.Builder().setUri(url).setMediaMetadata(meta).build(), startMs)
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
        resumeOnForeground = false
        playing.value = false
        nowPlaying.value = ""
        videoOn.value = false
        positionMs.value = 0L
        durationMs.value = 0L
        _queue.value = QueueState()
        pendingIndex.value = null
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
