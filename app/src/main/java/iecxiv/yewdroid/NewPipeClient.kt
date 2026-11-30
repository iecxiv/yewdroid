package iecxiv.yewdroid

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * One result: a video, or a YouTube playlist when [isPlaylist] (then [id] is the playlist URL and [count] the
 * number of videos in it, -1 when unknown).
 */
data class NpItem(
    val id: String,
    val title: String,
    val author: String = "",
    val lengthSec: Int = 0,
    val views: Long = -1,
    val date: String = "",
    val isPlaylist: Boolean = false,
    val url: String = "",
    val count: Long = -1
)

/** A page of results and the reference to the next one (null at the end of the list); [title] names a playlist. */
data class NpPage(val items: List<NpItem>, val next: Page?, val title: String = "")

/** What the player needs to start a video: the stream, its metadata and YouTube's related videos. */
data class NpStream(
    val url: String,
    val title: String,
    val author: String,
    val lengthSec: Int,
    val hasVideo: Boolean,
    val related: List<NpItem>
)

/** HTTP for the extractor, on the platform's own HttpURLConnection (no extra dependency). */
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
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            if (code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
            val raw = if (code >= 400) connection.errorStream else connection.inputStream
            val stream = if (raw != null && connection.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val headers = connection.headerFields.entries
                .filter { it.key != null }
                .associate { it.key!! to it.value }
            return Response(code, connection.responseMessage ?: "", headers, text, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * YouTube search, playlists and stream lookup through NewPipeExtractor. Every call blocks on the network, so they
 * run on the IO dispatcher.
 */
object NewPipeClient {
    @Volatile private var ready = false

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (!ready) {
                NewPipe.init(HttpDownloader, Localization.DEFAULT)
                ready = true
            }
        }
    }

    /** First page of the results for [query]. */
    suspend fun search(query: String): NpPage = withContext(Dispatchers.IO) {
        init()
        val extractor = ServiceList.YouTube.getSearchExtractor(query)
        extractor.fetchPage()
        toPage(extractor.initialPage)
    }

    /** The page after the one that returned [next]. */
    suspend fun searchMore(query: String, next: Page): NpPage = withContext(Dispatchers.IO) {
        init()
        val extractor = ServiceList.YouTube.getSearchExtractor(query)
        toPage(extractor.getPage(next))
    }

    /** First page of the videos of the playlist at [url], with its name. */
    suspend fun playlist(url: String): NpPage = withContext(Dispatchers.IO) {
        init()
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
        NpPage(
            items = info.relatedItems.mapNotNull(::toItem),
            next = if (info.hasNextPage()) info.nextPage else null,
            title = info.name.orEmpty()
        )
    }

    /** The page of the playlist at [url] after the one that returned [next]. */
    suspend fun playlistMore(url: String, next: Page): NpPage = withContext(Dispatchers.IO) {
        init()
        toPage(PlaylistInfo.getMoreItems(ServiceList.YouTube, url, next))
    }

    /** Resolves a video to a playable stream: audio only, or video with sound when [wantVideo] is true. */
    suspend fun resolve(videoId: String, wantVideo: Boolean): NpStream = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$videoId")
        val video = if (wantVideo) {
            info.videoStreams.filter { it.isUrl }.maxByOrNull { height(it.resolution) }
        } else {
            null
        }
        val audio = info.audioStreams.filter { it.isUrl }.maxByOrNull { it.averageBitrate }
        val url = video?.content ?: audio?.content
            ?: throw IllegalStateException("No playable stream for $videoId")
        NpStream(
            url = url,
            title = info.name.orEmpty(),
            author = info.uploaderName.orEmpty(),
            lengthSec = info.duration.coerceAtLeast(0).toInt(),
            hasVideo = video != null,
            related = info.relatedItems.mapNotNull(::toItem)
        )
    }

    private fun height(resolution: String?): Int =
        resolution.orEmpty().takeWhile { it.isDigit() }.toIntOrNull() ?: 0

    private fun toPage(page: ListExtractor.InfoItemsPage<out InfoItem>): NpPage =
        NpPage(page.items.mapNotNull(::toItem), if (page.hasNextPage()) page.nextPage else null)

    private fun toItem(item: InfoItem): NpItem? = when (item) {
        is StreamInfoItem -> NpItem(
            id = videoId(item.url),
            title = item.name.orEmpty(),
            author = item.uploaderName.orEmpty(),
            lengthSec = item.duration.coerceAtLeast(0).toInt(),
            views = item.viewCount,
            date = item.textualUploadDate.orEmpty(),
            url = item.url.orEmpty()
        )
        is PlaylistInfoItem -> NpItem(
            id = item.url.orEmpty(),
            title = item.name.orEmpty(),
            author = item.uploaderName.orEmpty(),
            isPlaylist = true,
            url = item.url.orEmpty(),
            count = item.streamCount
        )
        else -> null
    }

    private fun videoId(url: String?): String =
        runCatching { ServiceList.YouTube.streamLHFactory.getId(url) }.getOrNull() ?: url.orEmpty()
}
