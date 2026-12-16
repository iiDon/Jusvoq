package app.jusvoq.android

/** Owned by the serial Live message reader for one call, across socket replacements.
 * Never evict an old ID and thereby make an earlier action executable again.
 */
internal class LiveRequestIds(private val limit: Int = 4096) {
    private val seen = HashSet<String>()

    // Reserve bounded capacity for end requests and cancellation IDs after normal tools fill up.
    fun claim(id: String, priority: Boolean = false): Boolean =
        id.length in 1..256 && id.isNotBlank() && seen.size < (if (priority) limit + 64 else limit) && seen.add(id)
}
