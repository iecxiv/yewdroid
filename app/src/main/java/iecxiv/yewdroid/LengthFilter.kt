package iecxiv.yewdroid

/**
 * The optional limit on the length of the tracks the app adds by itself (suggestions, the rest of a page) and,
 * if the user asks for it, of the search results. A track of unknown length (0) is a live stream, and it is left
 * out too while a limit is on. The limit is off by default.
 */
object LengthFilter {
    /** The limit in seconds; 0 when there is none. */
    fun maxSec(): Int = DownloadHub.appContext?.let { UiPrefs.maxLengthMinutes(it) * 60 } ?: 0

    /** True when [item] may be queued under [limit] seconds (0 or less means no limit). */
    fun allowed(item: NpItem, limit: Int = maxSec()): Boolean = limit <= 0 || item.lengthSec in 1..limit

    /** The search page without the long videos, when the limit and the search switch are both on. */
    fun forSearch(page: NpPage): NpPage {
        val ctx = DownloadHub.appContext ?: return page
        val limit = UiPrefs.maxLengthMinutes(ctx) * 60
        if (limit <= 0 || !UiPrefs.hideLongInSearch(ctx)) return page
        return page.copy(items = page.items.filter { it.isPlaylist || allowed(it, limit) })
    }
}
