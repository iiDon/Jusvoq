package app.jusvoq.android

import kotlinx.coroutines.CancellationException

/**
 * Runs the planner for [Brain.plan] and keeps the steps it confirmed. If it fails after some ran, the error names them,
 * so the live model does not delegate the same task again from the start.
 */
internal suspend fun <T> withDoneReport(turns: suspend (MutableList<String>) -> T): T {
    val done = ArrayList<String>()
    try {
        return turns(done)
    } catch (e: ActionFailed) {
        throw plannerStopped(e, done)
    }
}

/**
 * The line the live model receives when a delegated task ends. [state] is told "done", "failed" or "stopped".
 * Cancellation passes through: a stopped task sends no note. [ifFailed] is added whole after a failure.
 */
internal suspend fun delegatedNote(id: Int, state: (String) -> Unit, ifFailed: String = "", plan: suspend () -> String): String {
    var ended = "done"
    val note = try {
        plan()
    } catch (e: CancellationException) {
        state("stopped")
        throw e
    } catch (e: Exception) {
        ended = "failed"
        e.message ?: e.javaClass.simpleName
    }
    state(ended)
    return "[note] Delegated task #$id ended ($ended): ${note.take(400)}" + if (ended == "failed") ifFailed else ""
}
