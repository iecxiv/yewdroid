package iecxiv.yewdroid

import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a tap on a video queues: only that video, the rest of the list from it, or YouTube's suggestions after it. */
enum class NativeMode { ONE, REST, RELATED }

/**
 * The playback queue kept in Kotlin: it looks videos up with [NewPipeClient] and feeds the same ExoPlayer and
 * the same state flows of [TerminalHub] that the Python playback uses, so the player screens do not change.
 * While it is active, [TerminalHub] sends next, previous, stop, queue jumps and the end of a track here.
 * All calls come from the main thread.
 */
object NativePlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var queue: List<NpItem> = emptyList()
    // The order before shuffling (null while the queue is not shuffled).
    private var unshuffled: List<NpItem>? = null
    private var index = 0
    // Counts the starts, so a lookup that was replaced by a newer one is dropped when it ends.
    private var token = 0
    private var failures = 0
    private var relatedPending = false
    // Video or audio forced for the first track only (null: follow the "show video" setting).
    private var videoOverride: Boolean? = null
    private var job: Job? = null

    /**
     * Plays [tapped], which must be one of [items], and queues what [mode] says. [video] forces video (true) or
     * audio only (false) for that first track; null follows the "show video" setting.
     */
    fun play(items: List<NpItem>, tapped: NpItem, mode: NativeMode, video: Boolean? = null) {
        val videos = items.filter { !it.isPlaylist && it.id.isNotEmpty() }
        val at = videos.indexOfFirst { it.id == tapped.id }
        if (at < 0) return
        queue = if (mode == NativeMode.REST) videos.subList(at, videos.size).toList() else listOf(videos[at])
        unshuffled = null
        index = 0
        failures = 0
        relatedPending = mode == NativeMode.RELATED
        videoOverride = video
        if (TerminalHub.shuffle.value) shuffleRest()
        publishQueue()
        start(0)
    }

    /** Next, previous or stop pressed while this queue plays. */
    fun control(action: String) {
        when (action) {
            "next" -> step(+1)
            "prev" -> step(-1)
            "stop" -> stop()
        }
    }

    /** A tap on an entry of the queue. */
    fun jumpTo(position: Int) {
        if (position in queue.indices) start(position)
    }

    /** The track ended by itself: repeat it, go to the next one, wrap around or stop, as the repeat mode says. */
    fun onEnded() {
        when (TerminalHub.repeat.value) {
            2 -> start(index)
            else -> {
                val next = index + 1
                when {
                    next < queue.size -> start(next)
                    TerminalHub.repeat.value == 1 && queue.isNotEmpty() -> start(0)
                    else -> stop()
                }
            }
        }
    }

    /** The player could not play the track. */
    fun onError() {
        fail()
    }

    /** Shuffle or repeat changed in the player. */
    fun onModeChanged() {
        if (queue.isEmpty()) return
        if (TerminalHub.shuffle.value) shuffleRest() else restoreOrder()
        publishQueue()
    }

    /** Something else (the Python playback) took the player: forget this queue without touching the player. */
    fun reset() {
        job?.cancel()
        token++
        queue = emptyList()
        unshuffled = null
        relatedPending = false
        videoOverride = null
    }

    private fun stop() {
        reset()
        TerminalHub.stopNative()
    }

    /** Moves [delta] entries; at the ends it wraps only when the whole list repeats. */
    private fun step(delta: Int) {
        if (queue.isEmpty()) return
        var target = (TerminalHub.pendingIndex.value ?: index) + delta
        if (target !in queue.indices) {
            if (TerminalHub.repeat.value != 1) return
            target = (target + queue.size) % queue.size
        }
        start(target)
    }

    private fun start(position: Int) {
        if (position !in queue.indices) {
            stop()
            return
        }
        index = position
        val item = queue[position]
        val ticket = ++token
        job?.cancel()
        TerminalHub.loadingPlay.value = true
        TerminalHub.pendingIndex.value = position
        // A forced choice counts once, for the track that was tapped.
        val forced = videoOverride
        videoOverride = null
        job = scope.launch {
            try {
                TerminalHub.stopOtherPlayback()
                val video = forced ?: withContext(Dispatchers.Default) {
                    runCatching {
                        Python.getInstance().getModule("yt_client").callAttr("show_video").toBoolean()
                    }.getOrDefault(false)
                }
                val stream = NewPipeClient.resolve(item.id, video)
                if (ticket != token) return@launch
                val title = stream.title.ifBlank { item.title }
                TerminalHub.playNative(
                    stream.url,
                    title,
                    stream.author.ifBlank { item.author },
                    stream.hasVideo
                )
                failures = 0
                recordHistory(item.id, title, if (stream.lengthSec > 0) stream.lengthSec else item.lengthSec)
                if (relatedPending) {
                    relatedPending = false
                    val extra = stream.related.filter { candidate ->
                        !candidate.isPlaylist && candidate.id.isNotEmpty() && queue.none { it.id == candidate.id }
                    }
                    queue = queue + extra
                    unshuffled = unshuffled?.plus(extra)
                }
                publishQueue()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (ticket == token) {
                    TerminalHub.onWrite("\n\u001b[31m[player] " + (error.message ?: error.javaClass.simpleName) + "\u001b[0m\n")
                    fail()
                }
            }
        }
    }

    /**
     * Adds the track to the yewtube history (when the history is on), the same one the History tab shows. It is
     * recorded when the track is handed to the player, a moment before it sounds.
     */
    private fun recordHistory(id: String, title: String, lengthSec: Int) {
        scope.launch(Dispatchers.Default) {
            runCatching {
                Python.getInstance().getModule("yt_client").callAttr("record_history", id, title, lengthSec)
            }
        }
    }

    /** Skips a track that failed; gives up when several fail in a row or the list is exhausted. */
    private fun fail() {
        failures++
        val next = index + 1
        if (failures >= 3 || queue.isEmpty()) {
            stop()
        } else if (next < queue.size) {
            start(next)
        } else if (TerminalHub.repeat.value == 1 && failures < queue.size) {
            start(0)
        } else {
            stop()
        }
    }

    private fun shuffleRest() {
        if (unshuffled != null || queue.size < 2) return
        unshuffled = queue
        queue = queue.take(index + 1) + queue.drop(index + 1).shuffled()
    }

    private fun restoreOrder() {
        val original = unshuffled ?: return
        unshuffled = null
        val currentId = queue.getOrNull(index)?.id
        queue = original
        index = original.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    }

    private fun publishQueue() {
        TerminalHub.setQueueState(
            QueueState(
                items = queue.map { QueueItem(it.id, it.title, it.lengthSec, it.author) },
                index = index
            )
        )
    }
}
