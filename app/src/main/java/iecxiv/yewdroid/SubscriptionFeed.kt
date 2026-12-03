package iecxiv.yewdroid

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * The latest videos of the followed channels, newest first. Each channel gives its most recent videos (the Videos
 * tab, so no Shorts); the result is kept in memory only and is read again when it is older than [FRESH_MS].
 */
object SubscriptionFeed {
    private const val PER_CHANNEL = 8
    private const val MAX_TOTAL = 150
    private const val PARALLEL = 4
    private const val FRESH_MS = 30L * 60 * 1000

    private class Entry(val item: NpItem, val at: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _items = MutableStateFlow<List<NpItem>>(emptyList())
    val items: StateFlow<List<NpItem>> = _items
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading
    private val _done = MutableStateFlow(0)
    /** Channels read so far in the current load, failed ones included. */
    val done: StateFlow<Int> = _done
    private val _failed = MutableStateFlow(0)
    val failed: StateFlow<Int> = _failed
    @Volatile private var loadedAt = 0L

    /** Loads the feed unless it is loading or was loaded less than 30 minutes ago. */
    fun ensureFresh(subs: List<Subscription>) {
        if (_loading.value) return
        if (loadedAt != 0L && System.currentTimeMillis() - loadedAt < FRESH_MS) return
        refresh(subs)
    }

    fun refresh(subs: List<Subscription>) {
        if (_loading.value) return
        _loading.value = true
        _done.value = 0
        _failed.value = 0
        scope.launch {
            val gate = Semaphore(PARALLEL)
            val collected = ArrayList<Entry>()
            try {
                coroutineScope {
                    subs.map { sub ->
                        async {
                            gate.withPermit {
                                try {
                                    val found = recent(sub)
                                    synchronized(collected) {
                                        collected.addAll(found)
                                        _items.value = collected.sortedByDescending { it.at }
                                            .distinctBy { it.item.id }.take(MAX_TOTAL).map { it.item }
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    _failed.update { it + 1 }
                                }
                                _done.update { it + 1 }
                            }
                        }
                    }.awaitAll()
                }
                if (subs.isEmpty()) _items.value = emptyList()
            } finally {
                loadedAt = System.currentTimeMillis()
                _loading.value = false
            }
        }
    }

    private suspend fun recent(sub: Subscription): List<Entry> = withContext(Dispatchers.IO) {
        val channel = NewPipeClient.channel(sub.url)
        val tab = channel.tabs.firstOrNull { it.filter == "videos" } ?: return@withContext emptyList<Entry>()
        val info = ChannelTabInfo.getInfo(ServiceList.YouTube, tab.handler)
        info.relatedItems.filterIsInstance<StreamInfoItem>().take(PER_CHANNEL).map { video ->
            val id = runCatching { ServiceList.YouTube.streamLHFactory.getId(video.url) }.getOrNull() ?: video.url.orEmpty()
            val at = runCatching { video.uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() }.getOrNull() ?: 0L
            Entry(
                NpItem(
                    id, video.name.orEmpty(), video.uploaderName.orEmpty().ifBlank { sub.name },
                    video.duration.coerceAtLeast(0).toInt(), video.viewCount, video.textualUploadDate.orEmpty(),
                    url = video.url.orEmpty(), channelUrl = video.uploaderUrl.orEmpty()
                ),
                at
            )
        }
    }
}
