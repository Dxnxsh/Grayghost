package eu.kanade.tachiyomi.ui.reader.model

sealed class ChapterTransition {
    abstract val from: ReaderChapter
    abstract val to: ReaderChapter?

    /** Taken over at the start, as both change while an issue of a reading order is looked up */
    protected fun shownFor(chapter: ReaderChapter) = chapter.listed?.let { it.waitingFor to it.problem }

    /** The issue that is still being looked up when there is no [to] yet, and why it can't be found */
    abstract val shown: Pair<String?, String?>?

    class Prev(
        override val from: ReaderChapter,
        override val to: ReaderChapter?,
    ) : ChapterTransition() {
        override val shown = null
    }

    class Next(
        override val from: ReaderChapter,
        override val to: ReaderChapter?,
    ) : ChapterTransition() {
        override val shown = shownFor(from)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChapterTransition) return false
        if (from == other.from && to == other.to && to != null) return true
        if (from == other.to && to == other.from && to != null) return true
        if (to == other.to && to == null && from == other.from && other::class == this::class) {
            return shown == other.shown
        }
        return false
    }

    override fun hashCode(): Int {
        var result = from.hashCode()
        result = 31 * result + (to?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String = "${javaClass.simpleName}(from=${from.chapter.url}, to=${to?.chapter?.url})"
}
