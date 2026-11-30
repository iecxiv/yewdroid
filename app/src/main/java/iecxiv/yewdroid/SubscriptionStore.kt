package iecxiv.yewdroid

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A followed channel: [key] identifies it (the channel id when the URL has one), [url] opens it. */
data class Subscription(val key: String, val url: String, val name: String)

/** Subscriptions kept in subscriptions.json. A file that exists but cannot be read is never overwritten. */
object SubscriptionStore {
    private val lock = Mutex()
    private var file: File? = null
    private val _items = MutableStateFlow<List<Subscription>?>(null)
    val items: StateFlow<List<Subscription>?> = _items
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** The channel id of a YouTube channel URL, or the URL without a trailing slash. */
    fun keyOf(url: String): String {
        val marker = "/channel/"
        val at = url.indexOf(marker)
        return if (at >= 0) url.substring(at + marker.length).substringBefore('/').substringBefore('?')
        else url.trim().trimEnd('/')
    }

    suspend fun load(context: Context): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (_items.value != null) return@withLock true
            val target = File(context.applicationContext.filesDir, "subscriptions.json")
            file = target
            try {
                val exists = target.exists() || File(target.path + ".bak").exists()
                val loaded = if (exists) {
                    decode(AtomicFile(target).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
                } else emptyList()
                _items.value = loaded
                _error.value = null
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _error.value = failure.message ?: failure.javaClass.simpleName
                false
            }
        }
    }

    suspend fun add(url: String, name: String): Boolean = change { current ->
        val key = keyOf(url)
        if (key.isEmpty() || current.any { it.key == key }) current
        else current + Subscription(key, url, name.ifBlank { url })
    }

    suspend fun remove(key: String): Boolean = change { current -> current.filter { it.key != key } }

    /** Saves first; the new list is published only if it was saved. */
    private suspend fun change(transform: (List<Subscription>) -> List<Subscription>): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val current = _items.value ?: return@withLock false
                try {
                    val next = transform(current)
                    if (next != current) write(checkNotNull(file), next)
                    _items.value = next
                    _error.value = null
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _error.value = failure.message ?: failure.javaClass.simpleName
                    false
                }
            }
        }

    private fun decode(raw: String): List<Subscription> {
        val array = JSONObject(raw).getJSONArray("subscriptions")
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            Subscription(item.getString("key"), item.getString("url"), item.getString("name"))
        }
    }

    private fun write(target: File, list: List<Subscription>) {
        val array = JSONArray(list.map {
            JSONObject().put("key", it.key).put("url", it.url).put("name", it.name)
        })
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try {
            stream.write(JSONObject().put("subscriptions", array).toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}
