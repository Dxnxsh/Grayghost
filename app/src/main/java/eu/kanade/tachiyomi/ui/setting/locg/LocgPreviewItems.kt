package eu.kanade.tachiyomi.ui.setting.locg

import eu.kanade.tachiyomi.data.locg.LeftOutReason
import eu.kanade.tachiyomi.data.locg.LocgEntry

/** A line of the preview */
sealed interface LocgPreviewItem {
    val id: String

    data class Header(
        val section: LocgSection,
        val count: Int,
        val description: String,
    ) : LocgPreviewItem {
        override val id = section.name
    }

    data class Comic(
        val section: LocgSection,
        val title: String,
        val labels: String,
        /** Why all of it is left out, when that is the same */
        val reason: LeftOutReason?,
        val keys: Set<String>,
        val ticked: Int,
        val isExpanded: Boolean,
    ) : LocgPreviewItem {
        override val id = comicId(section, title)
    }

    data class Issue(
        val section: LocgSection,
        val entry: LocgEntry,
        val isTicked: Boolean,
    ) : LocgPreviewItem {
        override val id = "$section|issue|${entry.key}"
    }

    companion object {
        fun comicId(
            section: LocgSection,
            title: String,
        ) = "$section|comic|$title"
    }
}

enum class LocgSection {
    READY,
    WAITING,
    LEFT_OUT,
    ;

    fun has(entry: LocgEntry) =
        when (this) {
            READY -> entry.row != null
            WAITING -> entry.isWaiting
            LEFT_OUT -> entry.reason != null
        }
}

/** The lines for [entries]; a section without any is left out */
fun previewItems(
    entries: List<LocgEntry>,
    unticked: Set<String>,
    expanded: Set<String>,
    describe: (LocgSection, List<LocgEntry>) -> String,
): List<LocgPreviewItem> =
    LocgSection.entries.flatMap { section ->
        val inSection = entries.filter(section::has)
        if (inSection.isEmpty()) return@flatMap emptyList()
        val lines =
            inSection.groupBy { it.comic }.flatMap { (title, issues) ->
                val isExpanded = LocgPreviewItem.comicId(section, title) in expanded
                val comic =
                    LocgPreviewItem.Comic(
                        section = section,
                        title = title,
                        labels = issues.joinToString { shortLabel(it.label) },
                        reason = issues.map { it.reason }.distinct().singleOrNull(),
                        keys = issues.mapTo(LinkedHashSet()) { it.key },
                        ticked = issues.count { it.key !in unticked },
                        isExpanded = isExpanded,
                    )
                val shown = if (isExpanded) issues else emptyList()
                listOf(comic) + shown.map { LocgPreviewItem.Issue(section, it, it.key !in unticked) }
            }
        listOf(LocgPreviewItem.Header(section, inSection.size, describe(section, inSection))) + lines
    }

private val shortRegex = Regex("""(?:\d{4} Annual )?#[^#]+$|Vol\. \d+.*$""")

/** "#21" for "Absolute Batman #21" */
private fun shortLabel(label: String) = shortRegex.find(label)?.value ?: label
