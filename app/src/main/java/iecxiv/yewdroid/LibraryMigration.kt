package iecxiv.yewdroid

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
                    LibraryStore.importFromLegacyFiles(app.filesDir)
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
