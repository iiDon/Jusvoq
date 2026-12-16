package app.jusvoq.android

/** A delayed model hang-up is valid only for the input and session that requested it. */
internal class PendingEnd {
    class Ticket(val requestId: String?)

    private var revision = Any()
    private var pending: Ticket? = null

    @Synchronized fun snapshot(): Any = revision

    @Synchronized fun schedule(expected: Any, requestId: String?): Ticket? {
        if (expected !== revision || pending != null) return null
        return Ticket(requestId).also { pending = it }
    }

    @Synchronized fun invalidate() {
        revision = Any()
        pending = null
    }

    @Synchronized fun cancel(id: String) {
        if (pending?.requestId == id) invalidate()
    }

    @Synchronized fun consume(ticket: Ticket): Boolean {
        if (pending !== ticket) return false
        invalidate()
        return true
    }
}
