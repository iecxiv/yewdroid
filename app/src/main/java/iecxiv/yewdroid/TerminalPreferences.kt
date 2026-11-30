package iecxiv.yewdroid

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException

private val Context.terminalDataStore by preferencesDataStore(name = "terminal_preferences")

/**
 * What is left of the terminal preferences: the recent searches, the language the yewtube messages are shown in and
 * the old auto-queue switch (the queue mode follows it until one is chosen).
 */
object TerminalPreferences {
    private const val MAX_HISTORY = 500
    private const val MAX_SEARCHES = 30
    /** Translation languages of the yewtube messages: "system" follows the phone, anything else is a language code. */
    private val LANGUAGES = setOf("system", "es")
    private val searchHistoryKey = stringPreferencesKey("search_history_json")
    private val translateKey = booleanPreferencesKey("translate_output")
    private val terminalLanguageKey = stringPreferencesKey("terminal_language")
    private val autoQueueKey = booleanPreferencesKey("client_autoqueue")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Search history edits are applied in order (each one transforms the stored list).
    private val searchWrites = Channel<Pair<Context, (List<String>) -> List<String>>>(Channel.UNLIMITED)
    private val translateWrites = Channel<Pair<Context, Boolean>>(Channel.CONFLATED)
    private val languageWrites = Channel<Pair<Context, String>>(Channel.CONFLATED)
    private val autoQueueWrites = Channel<Pair<Context, Boolean>>(Channel.CONFLATED)

    init {
        scope.launch {
            for ((context, change) in searchWrites) {
                try {
                    context.terminalDataStore.edit { values ->
                        values[searchHistoryKey] = JSONArray(change(decodeHistory(values[searchHistoryKey]))).toString()
                    }
                } catch (error: IOException) {
                    Log.e("TerminalPreferences", "Cannot save search history", error)
                    TerminalHub.onWrite("\n" + context.getString(R.string.pref_search_history_save_failed) + "\n")
                }
            }
        }
        scope.launch {
            for ((context, enabled) in translateWrites) {
                try {
                    context.terminalDataStore.edit { it[translateKey] = enabled }
                } catch (error: IOException) {
                    Log.e("TerminalPreferences", "Cannot save output language", error)
                    TerminalHub.onWrite("\n" + context.getString(R.string.pref_language_save_failed) + "\n")
                }
            }
        }
        scope.launch {
            for ((context, choice) in languageWrites) {
                try {
                    context.terminalDataStore.edit { it[terminalLanguageKey] = choice }
                } catch (error: IOException) {
                    Log.e("TerminalPreferences", "Cannot save terminal language", error)
                    TerminalHub.onWrite("\n" + context.getString(R.string.pref_terminal_language_save_failed) + "\n")
                }
            }
        }
        scope.launch {
            for ((context, enabled) in autoQueueWrites) {
                try {
                    context.terminalDataStore.edit { it[autoQueueKey] = enabled }
                } catch (error: IOException) {
                    Log.e("TerminalPreferences", "Cannot save auto-queue", error)
                    TerminalHub.onWrite("\n" + context.getString(R.string.pref_autoqueue_save_failed) + "\n")
                }
            }
        }
    }

    fun translateOutput(context: Context): Flow<Boolean> = context.applicationContext.terminalDataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e("TerminalPreferences", "Cannot read output language", error)
                emit(emptyPreferences())
            } else throw error
        }
        .map { values -> values[translateKey] ?: false }

    fun saveTranslateOutput(context: Context, enabled: Boolean) {
        translateWrites.trySend(context.applicationContext to enabled)
    }

    fun terminalLanguage(context: Context): Flow<String> = context.applicationContext.terminalDataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e("TerminalPreferences", "Cannot read terminal language", error)
                emit(emptyPreferences())
            } else throw error
        }
        .map { values -> values[terminalLanguageKey]?.takeIf { it in LANGUAGES } ?: "system" }

    fun saveTerminalLanguage(context: Context, choice: String) {
        if (choice in LANGUAGES) languageWrites.trySend(context.applicationContext to choice)
    }

    /** Whether tapping a result also queues the rest of the page (on by default). */
    fun clientAutoQueue(context: Context): Flow<Boolean> = context.applicationContext.terminalDataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e("TerminalPreferences", "Cannot read auto-queue", error)
                emit(emptyPreferences())
            } else throw error
        }
        .map { values -> values[autoQueueKey] ?: true }

    fun saveClientAutoQueue(context: Context, enabled: Boolean) {
        autoQueueWrites.trySend(context.applicationContext to enabled)
    }

    /** Recent searches of the native client, most recent first. */
    fun searchHistory(context: Context): Flow<List<String>> = context.applicationContext.terminalDataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e("TerminalPreferences", "Cannot read search history", error)
                emit(emptyPreferences())
            } else throw error
        }
        .map { values -> decodeHistory(values[searchHistoryKey]) }

    /** Adds [query] on top; an equal entry (ignoring case) moves up instead of repeating. */
    fun addSearch(context: Context, query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        searchWrites.trySend(context.applicationContext to { list ->
            (listOf(text) + list.filterNot { it.equals(text, ignoreCase = true) }).take(MAX_SEARCHES)
        })
    }

    fun removeSearch(context: Context, query: String) {
        searchWrites.trySend(context.applicationContext to { list -> list.filterNot { it == query } })
    }

    fun clearSearches(context: Context) {
        searchWrites.trySend(context.applicationContext to { _ -> emptyList() })
    }

    private fun decodeHistory(raw: String?): List<String> {
        if (raw == null) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (index in (array.length() - MAX_HISTORY).coerceAtLeast(0) until array.length()) {
                    val line = array.opt(index) as? String
                    if (line != null && line.isNotBlank()) add(line)
                }
            }
        } catch (error: JSONException) {
            Log.e("TerminalPreferences", "Invalid search history JSON", error)
            emptyList()
        }
    }
}
