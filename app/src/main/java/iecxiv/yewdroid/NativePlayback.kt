package iecxiv.yewdroid

import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page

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
    // Counts the queues (a new play or a reset), so the pages still being loaded for an old one are dropped.
    private var generation = 0
    private var failures = 0
    private var relatedPending = false
    // Video or audio forced for the first track only (null: follow the "show video" setting).
    private var videoOverride: Boolean? = null
    private var job: Job? = null
    private var tailJob: Job? = null

    /**
     * Plays [tapped], which must be one of [items], and queues what [mode] says. [video] forces video (true) or
     * audio only (false) for that first track; null follows the "show video" setting. When the list is a YouTube
     * playlist, [moreUrl] and [morePage] (the page after the ones in [items]) make the rest of its pages join the
     * queue in the background, so the whole playlist plays.
     */
    fun play(
        items: List<NpItem>, tapped: NpItem, mode: NativeMode, video: Boolean? = null,
        moreUrl: String? = null, morePage: Page? = null
    ) {
        val videos = items.filter { !it.isPlaylist && it.id.isNotEmpty() }
        val at = videos.indexOfFirst { it.id == tapped.id }
        if (at < 0) return
        tailJob?.cancel()
        val gen = ++generation
        queue = if (mode == NativeMode.REST) videos.subList(at, videos.size).toList() else listOf(videos[at])
        unshuffled = null
        index = 0
        failures = 0
        relatedPending = mode == NativeMode.RELATED
        videoOverride = video
        if (TerminalHub.shuffle.value) shuffleRest()
        publishQueue()
        start(0)
        if (mode == NativeMode.REST && moreUrl != null && morePage != null) loadTail(moreUrl, morePage, gen)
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
        tailJob?.cancel()
        token++
        generation++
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
     * Loads the pages of a YouTube playlist that follow [first] and appends their videos to the queue, one page
     * after the other, until the playlist ends or another queue replaces this one.
     */
    private fun loadTail(url: String, first: Page, gen: Int) {
        tailJob = scope.launch {
            var page: Page? = first
            try {
                while (page != null && gen == generation) {
                    val more = NewPipeClient.playlistMore(url, page)
                    if (gen != generation) return@launch
                    val extra = more.items.filter { candidate ->
                        !candidate.isPlaylist && candidate.id.isNotEmpty() && queue.none { it.id == candidate.id }
                    }
                    if (extra.isNotEmpty()) {
                        queue = queue + extra
                        unshuffled = unshuffled?.plus(extra)
                        publishQueue()
                    }
                    page = more.next
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The queue keeps what was loaded.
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
