package dev.syna.servergui.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RecoveryState(
    val pending: Boolean = false,
    val attempted: Boolean = false,
    val recovered: Boolean = false,
    val message: String? = null,
    val problems: List<String> = emptyList(),
    val abandoned: Boolean = false,
) {
    /**
     * Live-path edits stay blocked until recovery has run, or until the
     * operator explicitly abandons a failed recovery.
     */
    val blocksPathEdits: Boolean
        get() = !abandoned && (pending || !attempted || problems.isNotEmpty())

    val failed: Boolean
        get() = problems.isNotEmpty()
}

/**
 * One recovery pass per data layout. Start, backup, and restore all await the
 * same coordinator, so two operations cannot replay or clean the same journal
 * concurrently. The app also kicks it off at start so path edits are blocked
 * while a crash leftover is being resolved.
 */
class RecoveryCoordinator(
    private val recover: (AppConfig) -> RestoreRecoveryResult,
) {
    private val mutex = Mutex()
    private var lastKey: String? = null
    private var lastResult: RestoreRecoveryResult? = null
    private val _state = MutableStateFlow(RecoveryState())
    val state: StateFlow<RecoveryState> = _state.asStateFlow()

    suspend fun await(config: AppConfig): RestoreRecoveryResult {
        val key = keyFor(config)
        return mutex.withLock {
            val cached = lastResult
            if (cached != null && lastKey == key) return@withLock cached
            _state.value = _state.value.copy(
                pending = true,
                attempted = false,
                problems = emptyList(),
                abandoned = false,
            )
            val result = try {
                runCount += 1
                recover(config)
            } catch (error: Exception) {
                RestoreRecoveryResult(
                    problems = listOf(
                        "Could not check for an interrupted restore: " +
                            (error.message ?: error::class.simpleName.orEmpty()),
                    ),
                )
            }
            lastKey = key
            lastResult = result
            _state.value = RecoveryState(
                pending = false,
                attempted = true,
                recovered = result.recovered,
                message = result.message,
                problems = result.problems,
            )
            result
        }
    }

    /** Lets the operator edit paths despite an unrecoverable journal. */
    fun abandon() {
        _state.value = _state.value.copy(abandoned = true)
    }

    /** Records a recovery-blocking problem discovered before the pass. */
    fun markFailed(message: String) {
        _state.value = RecoveryState(
            pending = false,
            attempted = true,
            problems = listOf(message),
        )
    }

    /** Test/diagnostic count of actual recovery passes. */
    internal var runCount: Int = 0
        private set

    private fun keyFor(config: AppConfig): String = runCatching {
        val normalized = config.normalized()
        normalized.resolveLivePaths().components().joinToString("|") { (_, path) ->
            path.toAbsolutePath().normalize().toString()
        }
    }.getOrDefault(config.normalized().databasePath)
}
