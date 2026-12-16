package app.jusvoq.android

/** A delayed model hang-up is valid only for the input and session that requested it. */
internal class PendingEnd {
    class Ticket(val requestId: String?, val onCorrection: () -> Unit)

    private var revision = Any()
    private var pending: Ticket? = null

    @Synchronized fun snapshot(): Any = revision

    @Synchronized fun owns(id: String) = pending?.requestId == id

    @Synchronized fun schedule(expected: Any, requestId: String?, onCorrection: () -> Unit = {}): Ticket? {
        if (expected !== revision || pending != null) return null
        return Ticket(requestId, onCorrection).also { pending = it }
    }

    @Synchronized fun invalidate(): Ticket? {
        revision = Any()
        return pending.also { pending = null }
    }

    fun correct() { invalidate()?.onCorrection?.invoke() }

    @Synchronized fun cancel(id: String) {
        if (pending?.requestId == id) invalidate()
    }

    @Synchronized fun consume(ticket: Ticket): Boolean {
        if (pending !== ticket) return false
        invalidate()
        return true
    }
}
