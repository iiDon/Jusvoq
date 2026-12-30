package app.jusvoq.android

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Applies only to the current chat tool, including any nested find, scroll and draw steps. */
internal class ChatInputGuard(
    /** Waits while the user is still talking. For an action of several steps, before the one that changes something. */
    private val rest: suspend () -> Unit = {},
    private val corrected: () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChatInputGuard>

    suspend fun awaitCurrent() {
        rest()
        requireCurrent()
    }

    fun requireCurrent() {
        if (corrected()) throw ActionFailed("Request changed. Review the latest request and screen before continuing.")
    }
}

internal suspend inline fun <T> Mutex.withCurrentInput(block: () -> T): T = withLock {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[ChatInputGuard]?.requireCurrent()
    block()
}
