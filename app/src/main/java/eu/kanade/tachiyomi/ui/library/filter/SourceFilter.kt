package eu.kanade.tachiyomi.ui.library.filter

/**
 * The library's source filter.
 *
 * @param choice what was chosen: a source's id, [OTHER], or empty for every source.
 * @param counts how many entries the library has from each source.
 */
class SourceFilter(
    private val choice: String,
    counts: Map<Long, Int>,
) {
    private val named = named(counts)

    /** Also off when the source chosen has left the library, as there'd be no button to undo it with */
    val isOff =
        when (choice) {
            "" -> true
            OTHER -> named.size == counts.size
            else -> counts.size < 2 || counts.keys.none { it.toString() == choice }
        }

    fun matches(source: Long): Boolean =
        when {
            isOff -> true
            choice == OTHER -> source !in named
            else -> source.toString() == choice
        }

    companion object {
        const val OTHER = "other"

        /** How many buttons a filter group has room for */
        private const val MAX_BUTTONS = 5

        /** The sources with a button of their own, most used first. The rest share one. */
        fun named(counts: Map<Long, Int>): List<Long> {
            val sources = counts.entries.sortedWith(compareBy({ -it.value }, { it.key })).map { it.key }
            return if (sources.size > MAX_BUTTONS) sources.take(MAX_BUTTONS - 1) else sources
        }

        /** Every choice there is a button for, in order. Empty when there's nothing to choose from. */
        fun choices(counts: Map<Long, Int>): List<String> {
            if (counts.size < 2) return emptyList()
            val named = named(counts)
            return named.map { it.toString() } + listOfNotNull(OTHER.takeIf { named.size < counts.size })
        }
    }
}
