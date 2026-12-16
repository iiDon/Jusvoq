package app.jusvoq.android

/** Owned by the serial Live message reader for one call, across socket replacements.
 * Never evict an old ID and thereby make an earlier action executable again.
 */
internal class LiveRequestIds(private val limit: Int = 4096) {
    private val seen = HashSet<String>()

    fun claim(id: String): Boolean =
        id.length in 1..256 && id.isNotBlank() && seen.size < limit && seen.add(id)
}
