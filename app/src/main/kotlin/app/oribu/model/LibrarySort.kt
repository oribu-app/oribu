package app.oribu.model

import java.text.Collator

enum class LibrarySort(
    private val key: (MediaItem) -> Comparable<*>?,
) {
    TITLE({ titleKey(it) }),
    ADDED({ it.addedDate }),
    LAST_ACTIVITY({ it.lastActivityDate ?: it.addedDate }),
    COMPLETED({ it.completionDate }),
    RELEASED({ it.releaseDate }),
    RATING({ it.rating }),
    ;

    /** Items without the value go last in either direction, and the ones that tie go by title. */
    fun sort(
        items: List<MediaItem>,
        descending: Boolean = false,
    ): List<MediaItem> {
        val order = Comparator<Pair<MediaItem, Comparable<*>?>> { a, b -> compareValues(a.second, b.second) }
        val (known, unknown) =
            items
                .sortedBy { titleKey(it) }
                .map { it to key(it) }
                .partition { it.second != null }
        return (known.sortedWith(if (descending) order.reversed() else order) + unknown).map { it.first }
    }
}

data class SortChoice(
    val sort: LibrarySort,
    val descending: Boolean,
) {
    val prefValue get() = "${sort.name}:${if (descending) DESCENDING else ASCENDING}"

    companion object {
        private const val ASCENDING = "asc"
        private const val DESCENDING = "desc"

        fun fromPref(value: String?): SortChoice? {
            val name = value?.substringBefore(':')
            val sort = LibrarySort.entries.firstOrNull { it.name == name } ?: return null
            return SortChoice(sort, value?.substringAfter(':') == DESCENDING)
        }
    }
}

/** Letters with accents sort next to the ones without. */
private fun titleKey(item: MediaItem) = Collator.getInstance().getCollationKey(item.title)
