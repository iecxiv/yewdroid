package iecxiv.yewdroid

import android.content.Context

/**
 * Startup preferences kept in plain SharedPreferences: they are read synchronously, before any screen
 * exists, and the Python download queue reads the clear-on-close flag from the same file.
 */
object UiPrefs {
    const val TAB_SEARCH = "search"
    const val TAB_PLAYLISTS = "playlists"
    const val TAB_HISTORY = "history"

    private const val FILE = "yewdroid_ui"
    private const val KEY_TAB = "default_tab"
    private const val KEY_CLEAR = "clear_downloads_on_close"
    private const val KEY_RESUME = "resume_enabled"
    private const val KEY_MAX_LENGTH = "max_length_minutes"
    private const val KEY_HIDE_LONG = "hide_long_in_search"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The tab shown when the app opens: search, playlists or history. */
    fun defaultTab(context: Context): String =
        prefs(context).getString(KEY_TAB, TAB_SEARCH) ?: TAB_SEARCH

    fun saveDefaultTab(context: Context, tab: String) {
        prefs(context).edit().putString(KEY_TAB, tab).apply()
    }

    /** Whether the downloads list is emptied when the app is closed (and on the next start). */
    fun clearDownloadsOnClose(context: Context): Boolean = prefs(context).getBoolean(KEY_CLEAR, false)

    fun saveClearDownloadsOnClose(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLEAR, value).apply()
    }

    /** Whether the app offers to continue the last queue when it opens. On unless the user turns it off. */
    fun resumeEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_RESUME, true)

    fun saveResumeEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_RESUME, value).apply()
    }

    /** Longest track (minutes) the app adds to the queue by itself; 0 means no limit. */
    fun maxLengthMinutes(context: Context): Int = prefs(context).getInt(KEY_MAX_LENGTH, 0)

    fun saveMaxLengthMinutes(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_MAX_LENGTH, value).apply()
    }

    /** Whether the same limit also hides long videos in the search results. */
    fun hideLongInSearch(context: Context): Boolean = prefs(context).getBoolean(KEY_HIDE_LONG, false)

    fun saveHideLongInSearch(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_LONG, value).apply()
    }
}
