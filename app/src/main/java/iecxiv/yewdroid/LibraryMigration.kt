package iecxiv.yewdroid

import android.content.Context
import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class LibraryMigrationState(val running: Boolean = false, val error: String? = null)

/** Process-scoped migration: rotation does not cancel an import or start a second one. */
object LibraryMigration {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(LibraryMigrationState())
    val state: StateFlow<LibraryMigrationState> = _state

    @Synchronized
    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        _state.value = LibraryMigrationState(running = true)
        job = scope.launch {
            try {
                if (!LibraryStore.load(app)) {
                    check(LibraryStore.error.value == null) {
                        LibraryStore.error.value ?: "Existing library cannot be read"
                    }
                    TerminalHub.ensureStarted(app, 100, 24)
                    val sessionReady = withTimeoutOrNull(60_000L) {
                        TerminalHub.client.first { it.ready }
                        true
                    } ?: false
                    check(sessionReady) { "Legacy session did not become ready; retry migration" }
                    val json = Python.getInstance().getModule("yt_client")
                        .callAttr("export_library").toString()
                    LibraryStore.importFromPython(json)
                }
                _state.value = LibraryMigrationState()
            } catch (cancelled: CancellationException) {
                _state.value = LibraryMigrationState(error = "Migration interrupted; retry required")
                throw cancelled
            } catch (error: Exception) {
                _state.value = LibraryMigrationState(
                    error = error.message ?: error.javaClass.simpleName
                )
            }
        }
    }
}
