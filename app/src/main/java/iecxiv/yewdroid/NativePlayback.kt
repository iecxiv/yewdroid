package iecxiv.yewdroid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

enum class NativeMode { ONE, REST, RELATED }

/** Main-thread native queue. Settings/history failures are separate from stream failures. */
object NativePlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var queue: List<NpItem> = emptyList()
    private var unshuffled: List<NpItem>? = null
    private var index = 0
    private var token = 0
    private var generation = 0
    private var failures = 0
    private var relatedPending = false
    private var videoOverride: Boolean? = null
    private var job: Job? = null
    private var tailJob: Job? = null
    private var retryJob: Job? = null

    /** The id of the track the queue is on (read on the main thread), or null when there is none. */
    fun currentId(): String? = queue.getOrNull(index)?.id

    fun play(items: List<NpItem>, tapped: NpItem, mode: NativeMode, video: Boolean? = null,
        moreUrl: String? = null, morePage: Page? = null) {
        val videos = items.filter { !it.isPlaylist && it.id.isNotEmpty() }
        val at = videos.indexOfFirst { it === tapped }.takeIf { it >= 0 } ?: videos.indexOfFirst { it.id == tapped.id }
        if (at < 0) return
        tailJob?.cancel()
        val gen = ++generation
        val limit = LengthFilter.maxSec()
        // The track tapped always plays; the ones that follow respect the length limit, if there is one.
        queue = if (mode == NativeMode.REST) listOf(videos[at]) + videos.drop(at + 1).filter { LengthFilter.allowed(it, limit) }
            else listOf(videos[at])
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

    /** Plays again a queue kept from the last run: track [at] of [items], from [positionMs]. */
    fun resume(items: List<NpItem>, at: Int, positionMs: Long) {
        val videos = items.filter { !it.isPlaylist && it.id.isNotEmpty() }
        if (at !in videos.indices) return
        tailJob?.cancel()
        generation++
        queue = videos
        unshuffled = null
        index = at
        failures = 0
        relatedPending = false
        videoOverride = null
        publishQueue()
        start(at, positionMs)
    }

    /** Takes track [position] out of the queue; the one that is playing stays. */
    fun removeAt(position: Int) {
        if (position !in queue.indices || position == index) return
        val gone = queue[position]
        queue = queue.filterIndexed { i, _ -> i != position }
        unshuffled = unshuffled?.let { list ->
            val at = list.indexOfFirst { it.id == gone.id }
            if (at >= 0) list.filterIndexed { i, _ -> i != at } else list
        }
        if (position < index) index--
        publishQueue()
    }

    /** Moves track [position] to just after the one that is playing. */
    fun playNext(position: Int) {
        if (position !in queue.indices || position == index) return
        val item = queue[position]
        val rest = queue.filterIndexed { i, _ -> i != position }
        val current = if (position < index) index - 1 else index
        queue = rest.take(current + 1) + item + rest.drop(current + 1)
        index = current
        publishQueue()
    }

    /**
     * Moves track [from] to place [to] (dragging in the queue). The track that is playing keeps playing and stays
     * marked wherever it ends up. A hand-made order replaces the shuffle, so there is no order to go back to.
     */
    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val list = queue.toMutableList()
        val item = list.removeAt(from)
        list.add(to, item)
        queue = list
        unshuffled = null
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        publishQueue()
    }

    fun control(action: String) { when (action) { "next" -> step(1); "prev" -> step(-1); "stop" -> stop() } }
    fun jumpTo(position: Int) { if (position in queue.indices) start(position) }

    /** Starts the current track again, from [resumeMs], with the kind of stream the settings ask for now. */
    fun restartCurrent(resumeMs: Long) {
        if (index in queue.indices) start(index, resumeMs)
    }

    fun onEnded() {
        // The track that just ended was played to its end: its line in the lists is full.
        queue.getOrNull(index)?.let { PlayProgress.finish(it.id, it.lengthSec * 1000L) }
        when {
            TerminalHub.repeat.value == 2 -> start(index)
            index + 1 < queue.size -> start(index + 1)
            TerminalHub.repeat.value == 1 && queue.isNotEmpty() -> start(0)
            else -> {
                // The whole queue was played: there is nothing to continue next time.
                DownloadHub.appContext?.let { TerminalHub.clearResume(it) }
                stop()
            }
        }
    }
    fun onError() { fail() }

    /**
     * The connection was lost while the track at [positionMs] was playing: the queue stays, and the same track is
     * tried again from that second, as soon as the network is back.
     */
    fun onNetworkError(positionMs: Long) {
        if (index !in queue.indices) return
        job?.cancel()
        token++
        scheduleRetry(index, positionMs, 0)
    }
    fun onModeChanged() {
        if (queue.isEmpty()) return
        if (TerminalHub.shuffle.value) shuffleRest() else restoreOrder()
        publishQueue()
    }
    fun reset() {
        job?.cancel(); tailJob?.cancel(); retryJob?.cancel(); retryJob = null; token++; generation++
        queue = emptyList(); unshuffled = null; relatedPending = false; videoOverride = null
    }
    private fun stop() { PlayProgress.flush(); reset(); TerminalHub.stopNative() }
    private fun step(delta: Int) {
        if (queue.isEmpty()) return
        var target = (TerminalHub.pendingIndex.value ?: index) + delta
        if (target !in queue.indices) {
            if (TerminalHub.repeat.value != 1) return
            target = (target + queue.size) % queue.size
        }
        start(target)
    }

    /**
     * Waits (until the network is back, or for the backoff time) and then tries track [position] again. The queue
     * is not touched and nothing counts as a failure. [attempt] is how many times it was tried already.
     */
    private fun scheduleRetry(position: Int, resumeMs: Long, attempt: Int) {
        TerminalHub.offline.value = true
        TerminalHub.loadingPlay.value = false
        retryJob?.cancel()
        retryJob = scope.launch {
            val ctx = DownloadHub.appContext
            val wait = NetworkWatcher.retryMillis(attempt)
            if (ctx != null) NetworkWatcher.waitBeforeRetry(ctx, wait) else kotlinx.coroutines.delay(wait)
            retryJob = null
            if (position in queue.indices) start(position, resumeMs, attempt + 1)
        }
    }

    private fun start(position: Int, resumeMs: Long = 0L, attempt: Int = 0) {
        if (position !in queue.indices) { stop(); return }
        index = position
        val item = queue[position]
        val ticket = ++token
        retryJob?.cancel()
        retryJob = null
        job?.cancel()
        if (attempt == 0) TerminalHub.offline.value = false
        TerminalHub.loadingPlay.value = true
        TerminalHub.pendingIndex.value = position
        val forced = videoOverride
        videoOverride = null
        job = scope.launch {
            try {
                val ctx = DownloadHub.appContext
                val configured = ctx != null && ensureNativeSettings(ctx)
                if (!configured) {
                    TerminalHub.onWrite("[settings] ${NativeSettingsStore.error.value ?: "Settings migration pending"}")
                    if (ticket == token) stop()
                    return@launch
                }
            } catch (cancelled: CancellationException) {
                if (cancelled is kotlinx.coroutines.TimeoutCancellationException) {
                    TerminalHub.onWrite("[settings] Migration timed out; retry playback")
                    if (ticket == token) stop()
                    return@launch
                }
                throw cancelled
            } catch (failure: Exception) {
                TerminalHub.onWrite("[settings] ${failure.message}")
                if (ticket == token) stop()
                return@launch
            }
            if (ticket != token) return@launch
            if (position == 0 && resumeMs == 0L && NativeSettingsStore.flag("ALWAYS_REPEAT") == true && TerminalHub.repeat.value == 0) TerminalHub.cycleRepeat()
            try {
                val video = forced ?: (NativeSettingsStore.flag("SHOW_VIDEO") == true)
                val stream = NewPipeClient.resolve(item.id, video)
                if (ticket != token) return@launch
                val title = stream.title.ifBlank { item.title }
                val author = stream.author.ifBlank { item.author }
                TerminalHub.playNative(stream.url, title, author, stream.hasVideo, resumeMs)
                failures = 0
                // Starting the same track again after a setting changed is not a new play: no new history entry.
                if (resumeMs == 0L && LibraryStore.ready.value && NativeSettingsStore.flag("HISTORY") == true) {
                    runCatching { LibraryStore.record(LibraryTrack(item.id, title,
                        if (stream.lengthSec > 0) stream.lengthSec else item.lengthSec, author, item.channelUrl)) }
                        .onFailure { TerminalHub.onWrite("[history] ${it.message}") }
                }
                if (relatedPending) {
                    relatedPending = false
                    val limit = LengthFilter.maxSec()
                    fun usable(list: List<NpItem>) = list.filter { candidate ->
                        !candidate.isPlaylist && candidate.id.isNotEmpty() && queue.none { it.id == candidate.id } &&
                            LengthFilter.allowed(candidate, limit)
                    }.distinctBy { it.id }
                    var extra = usable(stream.related)
                    if (extra.isEmpty()) {
                        // YouTube gave no related videos for this one: use its mix instead.
                        val mix = mixFor(item.id)
                        if (ticket != token) return@launch
                        extra = usable(mix)
                    }
                    queue = queue + extra; unshuffled = unshuffled?.plus(extra)
                }
                publishQueue()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (ticket == token) {
                    TerminalHub.onWrite("[player] ${failure.message}")
                    val ctx = DownloadHub.appContext
                    // No connection: the queue stays and the same track is tried again, however long it takes.
                    if (ctx != null && NetworkWatcher.isNetworkFailure(ctx, failure, attempt)) {
                        scheduleRetry(position, resumeMs, attempt)
                    } else {
                        fail()
                    }
                }
            }
        }
    }

    /** The YouTube mix of a video (its automatic radio); empty when it cannot be loaded. */
    private suspend fun mixFor(id: String): List<NpItem> = try {
        NewPipeClient.playlist("https://www.youtube.com/watch?v=$id&list=RD$id").items
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        TerminalHub.onWrite("[queue] mix: ${failure.message}")
        emptyList()
    }

    private fun loadTail(url: String, first: Page, gen: Int) {
        tailJob = scope.launch {
            var page: Page? = first
            var attempt = 0
            try {
                while (page != null && gen == generation) {
                    val more = try {
                        NewPipeClient.playlistMore(url, page)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val ctx = DownloadHub.appContext
                        if (ctx == null || !NetworkWatcher.isNetworkFailure(ctx, failure, attempt)) throw failure
                        NetworkWatcher.waitBeforeRetry(ctx, NetworkWatcher.retryMillis(attempt))
                        attempt++
                        continue
                    }
                    attempt = 0
                    if (gen != generation) return@launch
                    val limit = LengthFilter.maxSec()
                    val extra = more.items.filter { candidate ->
                        !candidate.isPlaylist && candidate.id.isNotEmpty() && queue.none { it.id == candidate.id } &&
                            LengthFilter.allowed(candidate, limit)
                    }.distinctBy { it.id }
                    if (extra.isNotEmpty()) { queue = queue + extra; unshuffled = unshuffled?.plus(extra); publishQueue() }
                    page = more.next
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { TerminalHub.onWrite("[queue] ${failure.message}") }
        }
    }
    private fun fail() {
        failures++
        when {
            failures >= 3 || queue.isEmpty() -> stop()
            index + 1 < queue.size -> start(index + 1)
            TerminalHub.repeat.value == 1 && failures < queue.size -> start(0)
            else -> stop()
        }
    }
    private fun shuffleRest() {
        if (unshuffled != null || queue.size < 2) return
        unshuffled = queue; queue = queue.take(index + 1) + queue.drop(index + 1).shuffled()
    }
    private fun restoreOrder() {
        val original = unshuffled ?: return
        unshuffled = null
        val id = queue.getOrNull(index)?.id
        queue = original; index = original.indexOfFirst { it.id == id }.coerceAtLeast(0)
    }
    private fun publishQueue() {
        TerminalHub.setQueueState(QueueState(queue.map { QueueItem(it.id, it.title, it.lengthSec, it.author) }, index))
    }
}
