package iecxiv.yewdroid

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.resume

/**
 * What the playback queue needs to know about the network: whether there is a working connection, whether a
 * failure was caused by the lack of one, and how long to wait before trying again.
 */
object NetworkWatcher {
    private val RETRY_SECONDS = listOf(2, 5, 10, 20, 30)

    /** Failures with a network that looks fine (an IOException anyway) are retried this many times, then they count as errors. */
    private const val MAX_ONLINE_RETRIES = 5

    /** Wait before retry number [attempt] (0 is the first), in milliseconds. */
    fun retryMillis(attempt: Int): Long = RETRY_SECONDS[attempt.coerceIn(0, RETRY_SECONDS.size - 1)] * 1000L

    /** True when Android reports a network that has been checked and reaches the internet. */
    fun isOnline(context: Context): Boolean {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * True when [failure] was caused by the network: there is no connection, or the failure is an IOException (or
     * hides one) and fewer than [MAX_ONLINE_RETRIES] retries were made while the network looked fine.
     */
    fun isNetworkFailure(context: Context, failure: Throwable, attempt: Int): Boolean {
        if (!isOnline(context)) return true
        if (attempt >= MAX_ONLINE_RETRIES) return false
        var cause: Throwable? = failure
        var depth = 0
        while (cause != null && depth < 10) {
            if (cause is IOException) return true
            cause = cause.cause
            depth++
        }
        return false
    }

    /**
     * Waits [millis] before the next try. Without a connection it ends sooner, as soon as Android reports one, so the
     * queue goes on the moment the signal comes back.
     */
    suspend fun waitBeforeRetry(context: Context, millis: Long) {
        if (isOnline(context)) delay(millis) else awaitOnline(context, millis)
    }

    private suspend fun awaitOnline(context: Context, millis: Long) {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            delay(millis)
            return
        }
        withTimeoutOrNull(millis) {
            var registered: ConnectivityManager.NetworkCallback? = null
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                                continuation.isActive
                            ) {
                                continuation.resume(Unit)
                            }
                        }
                    }
                    registered = callback
                    manager.registerDefaultNetworkCallback(callback)
                }
            } finally {
                registered?.let { runCatching { manager.unregisterNetworkCallback(it) } }
            }
        }
    }
}
