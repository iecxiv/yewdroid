package iecxiv.yewdroid

import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * One result. A channel result is also flagged [isPlaylist] so it is never queued as a video; [isChannel]
 * tells it apart (then [id] and [url] are the channel URL, [subscribers] and [count] its figures).
 * [channelUrl] is the uploader of a video, to open or follow its channel.
 */
data class NpItem(val id: String, val title: String, val author: String = "", val lengthSec: Int = 0,
    val views: Long = -1, val date: String = "", val isPlaylist: Boolean = false, val url: String = "", val count: Long = -1,
    val isChannel: Boolean = false, val subscribers: Long = -1, val channelUrl: String = "")
data class NpPage(val items: List<NpItem>, val next: Page?, val title: String = "")
data class NpStream(val url: String, val title: String, val author: String, val lengthSec: Int,
    val hasVideo: Boolean, val related: List<NpItem>)

/** A tab of a channel page: [filter] is its kind ("videos", "playlists"...), [handler] loads it. */
data class NpTab(val filter: String, val handler: ListLinkHandler)
data class NpChannel(val url: String, val name: String, val subscribers: Long, val tabs: List<NpTab>) {
    /** The tab shown first: the videos one when there is one. */
    val defaultTab: Int get() = tabs.indexOfFirst { it.filter == "videos" }.takeIf { it >= 0 } ?: 0
}

private object HttpDownloader : Downloader() {
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; rv:140.0) Gecko/20100101 Firefox/140.0"
    override fun execute(request: Request): Response {
        val connection = URL(request.url()).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.httpMethod()
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                values.forEachIndexed { index, value ->
                    if (index == 0) connection.setRequestProperty(name, value) else connection.addRequestProperty(name, value)
                }
            }
            val body = request.dataToSend()
            if (body != null) { connection.doOutput = true; connection.outputStream.use { it.write(body) } }
            val code = connection.responseCode
            if (code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
            val raw = if (code >= 400) connection.errorStream else connection.inputStream
            val stream = if (raw != null && connection.contentEncoding.equals("gzip", true)) GZIPInputStream(raw) else raw
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val headers = connection.headerFields.entries.filter { it.key != null }.associate { it.key!! to it.value }
            return Response(code, connection.responseMessage ?: "", headers, text, connection.url.toString())
        } finally { connection.disconnect() }
    }
}

object NewPipeClient {
    @Volatile private var ready = false
    private fun init() {
        if (ready) return
        synchronized(this) { if (!ready) { NewPipe.init(HttpDownloader, Localization.DEFAULT); ready = true } }
    }

    /** [filter] is "all" or one of the extractor's content filters (videos, channels, playlists, music_songs...). */
    suspend fun search(query: String, filter: String = "all"): NpPage = withContext(Dispatchers.IO) {
        init()
        val extractor = searchExtractor(query, filter)
        extractor.fetchPage()
        LengthFilter.forSearch(toPage(extractor.initialPage))
    }
    suspend fun searchMore(query: String, next: Page, filter: String = "all"): NpPage = withContext(Dispatchers.IO) {
        init()
        LengthFilter.forSearch(toPage(searchExtractor(query, filter).getPage(next)))
    }
    private fun searchExtractor(query: String, filter: String) =
        if (filter == "all") ServiceList.YouTube.getSearchExtractor(query)
        else ServiceList.YouTube.getSearchExtractor(query, listOf(filter), "")

    suspend fun playlist(url: String): NpPage = withContext(Dispatchers.IO) {
        init()
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
        NpPage(info.relatedItems.mapNotNull(::toItem), if (info.hasNextPage()) info.nextPage else null, info.name.orEmpty())
    }
    suspend fun playlistMore(url: String, next: Page): NpPage = withContext(Dispatchers.IO) {
        init()
        toPage(PlaylistInfo.getMoreItems(ServiceList.YouTube, url, next))
    }

    /** A channel and its tabs (videos, playlists...). */
    suspend fun channel(url: String): NpChannel = withContext(Dispatchers.IO) {
        init()
        val info = ChannelInfo.getInfo(ServiceList.YouTube, url)
        NpChannel(info.url.orEmpty(), info.name.orEmpty(), info.subscriberCount,
            info.tabs.map { NpTab(it.contentFilters.firstOrNull().orEmpty(), it) })
    }
    suspend fun channelTab(tab: NpTab): NpPage = withContext(Dispatchers.IO) {
        init()
        val info = ChannelTabInfo.getInfo(ServiceList.YouTube, tab.handler)
        NpPage(info.relatedItems.mapNotNull(::toItem), if (info.hasNextPage()) info.nextPage else null)
    }
    suspend fun channelTabMore(tab: NpTab, next: Page): NpPage = withContext(Dispatchers.IO) {
        init()
        toPage(ChannelTabInfo.getMoreItems(ServiceList.YouTube, tab.handler, next))
    }

    /**
     * Native settings must be loaded before resolving. Formats are preferences, never conversion requests.
     * When no video with sound fits MAX_RES, LOWRES decides: "up" plays the lowest resolution above the limit,
     * "audio" respects the limit and plays the sound only (as the terminal side did).
     * When NewPipe Extractor cannot get the video (not a network failure), yt-dlp is tried instead.
     */
    suspend fun resolve(videoId: String, wantVideo: Boolean): NpStream = withContext(Dispatchers.IO) {
        init()
        val settings = checkNotNull(NativeSettingsStore.options.value) { "Native settings not loaded" }
        fun option(key: String) = settings.firstOrNull { it.key == key }?.value
            ?: throw IllegalStateException("Missing setting: $key")
        val maxHeight = option("MAX_RES").toInt()
        require(maxHeight > 0)
        val lowRes = option("LOWRES")
        val audioFormat = option("AUDIO_FORMAT").lowercase()
        val videoFormat = option("VIDEO_FORMAT").lowercase()
        val info = try {
            StreamInfo.getInfo("https://www.youtube.com/watch?v=$videoId")
        } catch (failure: IOException) {
            throw failure
        } catch (failure: Exception) {
            TerminalHub.onWrite("[streams] NewPipe could not get $videoId (${failure.message}); trying yt-dlp")
            return@withContext viaYtDlp(videoId, wantVideo, maxHeight, audioFormat, videoFormat)
        }
        val videos = info.videoStreams.filter { it.isUrl() && it.getContent().isNotBlank() && !it.isVideoOnly() }
        val bounded = videos.filter { height(it) in 1..maxHeight }
        val preferredVideo = if (wantVideo) selectVideo(bounded, videoFormat) else null
        val fallbackVideo = if (wantVideo && preferredVideo == null && lowRes == "up") {
            selectLowestAbove(videos.filter { height(it) > maxHeight }, videoFormat)
        } else null
        val video = preferredVideo ?: fallbackVideo
        if (wantVideo && preferredVideo == null) {
            val what = if (video != null) "playing at ${height(video)}p" else "playing audio only"
            TerminalHub.onWrite("[max_res] No stream up to ${maxHeight}p for this video: $what.")
        }
        val audio = selectAudio(info.audioStreams.filter { it.isUrl() && it.getContent().isNotBlank() }, audioFormat)
        val selected: Stream = video ?: audio ?: if (!wantVideo) {
            // A combined stream can still be used for audio playback, but stays within the video limit.
            selectVideo(bounded, videoFormat) ?: throw IllegalStateException("No playable audio stream for $videoId")
        } else {
            throw IllegalStateException("No video within ${maxHeight}p and no playable audio stream for $videoId")
        }
        val hasVideo = video != null
        val wantedFormat = if (hasVideo) videoFormat else audioFormat
        if (wantedFormat != "auto" && suffix(selected) != wantedFormat) {
            TerminalHub.onWrite("[streams] Preferred $wantedFormat unavailable; using ${suffix(selected).ifBlank { "unknown format" }}")
        }
        TerminalHub.onWrite("[streams] ${video?.let { "video ${height(it)}p" } ?: "audio"}, format=${suffix(selected)}, max=${maxHeight}p")
        NpStream(selected.getContent(), info.name.orEmpty(), info.uploaderName.orEmpty(),
            info.duration.coerceAtLeast(0).toInt(), hasVideo, info.relatedItems.mapNotNull(::toItem))
    }

    /** yt-dlp as a way round NewPipe Extractor failing for a video (made-for-kids videos at the moment). */
    private fun viaYtDlp(videoId: String, wantVideo: Boolean, maxHeight: Int, audioFormat: String, videoFormat: String): NpStream {
        val raw = Python.getInstance().getModule("android_stream_url")
            .callAttr("resolve", videoId, wantVideo, maxHeight, audioFormat, videoFormat).toString()
        val json = JSONObject(raw)
        val hasVideo = json.optBoolean("has_video")
        TerminalHub.onWrite("[streams] yt-dlp: ${if (hasVideo) "video ${json.optInt("height")}p" else "audio"}")
        return NpStream(json.getString("url"), json.optString("title"), json.optString("author"),
            json.optInt("length"), hasVideo, emptyList())
    }

    private fun suffix(stream: Stream): String = stream.getFormat()?.getSuffix()?.lowercase().orEmpty()
    private fun height(stream: VideoStream): Int = stream.getHeight().takeIf { it > 0 }
        ?: stream.getResolution().takeWhile { it.isDigit() }.toIntOrNull() ?: 0

    private fun selectVideo(streams: List<VideoStream>, preferred: String): VideoStream? {
        val matches = if (preferred == "auto") streams else streams.filter { suffix(it) == preferred }
        return (matches.ifEmpty { streams }).maxWithOrNull(compareBy<VideoStream> { height(it) }.thenBy { it.getFps() }.thenBy { it.getBitrate() })
    }
    /** The lowest resolution of [streams] (all above the limit), preferring the chosen format at that height. */
    private fun selectLowestAbove(streams: List<VideoStream>, preferred: String): VideoStream? {
        val lowest = streams.minOfOrNull { height(it) } ?: return null
        val atLowest = streams.filter { height(it) == lowest }
        val matches = if (preferred == "auto") atLowest else atLowest.filter { suffix(it) == preferred }
        return (matches.ifEmpty { atLowest }).maxWithOrNull(compareBy<VideoStream> { it.getFps() }.thenBy { it.getBitrate() })
    }
    private fun selectAudio(streams: List<AudioStream>, preferred: String): AudioStream? {
        val matches = if (preferred == "auto") streams else streams.filter { suffix(it) == preferred }
        return (matches.ifEmpty { streams }).maxByOrNull { it.averageBitrate }
    }
    private fun toPage(page: ListExtractor.InfoItemsPage<out InfoItem>) =
        NpPage(page.items.mapNotNull(::toItem), if (page.hasNextPage()) page.nextPage else null)
    private fun toItem(item: InfoItem): NpItem? = when (item) {
        is StreamInfoItem -> NpItem(videoId(item.url), item.name.orEmpty(), item.uploaderName.orEmpty(),
            item.duration.coerceAtLeast(0).toInt(), item.viewCount, item.textualUploadDate.orEmpty(), url = item.url.orEmpty(),
            channelUrl = item.uploaderUrl.orEmpty())
        is PlaylistInfoItem -> NpItem(item.url.orEmpty(), item.name.orEmpty(), item.uploaderName.orEmpty(),
            isPlaylist = true, url = item.url.orEmpty(), count = item.streamCount)
        is ChannelInfoItem -> NpItem(item.url.orEmpty(), item.name.orEmpty(),
            isPlaylist = true, url = item.url.orEmpty(), count = item.streamCount,
            isChannel = true, subscribers = item.subscriberCount)
        else -> null
    }
    private fun videoId(url: String?): String =
        runCatching { ServiceList.YouTube.streamLHFactory.getId(url) }.getOrNull() ?: url.orEmpty()
}
