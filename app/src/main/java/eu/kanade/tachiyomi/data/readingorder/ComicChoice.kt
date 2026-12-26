package eu.kanade.tachiyomi.data.readingorder

/** The comic an issue is read from. A source of null stands for BatCave, which can be missing. */
data class ComicPlace(
    val source: Long?,
    val url: String,
) {
    companion object {
        /** What was chosen for a single issue goes before the comic of its series */
        fun of(
            entry: OrderEntry,
            issues: Map<String, IssueRecord>,
            series: Map<String, SeriesRecord>,
        ): ComicPlace? = entry.own?.place ?: of(issues[entry.issueKey], series[entry.seriesKey])

        fun of(
            issue: IssueRecord?,
            series: SeriesRecord?,
        ): ComicPlace? =
            issue?.comicUrl?.let { ComicPlace(issue.comicSource, it) }
                ?: series?.comic?.let { ComicPlace(it.source, it.url) }
    }
}

/** What has to be saved when the user chose a comic for an issue */
data class ComicChoice(
    /** Null when the series stays with the comic it has */
    val series: SeriesRecord?,
    val issues: Map<String, IssueRecord>,
) {
    companion object {
        /**
         * @param issues all known ones of the series
         * @param numbers of the issues [comic] has
         */
        fun of(
            issues: List<OrderIssue>,
            wanted: OrderEntry,
            comic: OrderComic,
            numbers: Set<String>,
            now: Long,
        ): ComicChoice {
            val place = ComicPlace(comic.source, comic.url)
            // The comic of the series has only some of its issues, so this one is for those it hasn't
            val isGap =
                issues.any { it.entry.issueKey == wanted.issueKey && it.state == IssueState.NO_ISSUE } &&
                    issues.any { it.state == IssueState.READY && it.record.comicUrl == null }
            if (isGap) {
                val filled =
                    issues.filter {
                        it.entry.issueKey == wanted.issueKey ||
                            (it.state == IssueState.NO_ISSUE && !it.record.isSkipped && it.entry.number in numbers)
                    }
                return ComicChoice(
                    series = null,
                    issues =
                        filled.associate {
                            it.entry.issueKey to
                                it.record.copy(comicUrl = comic.url, comicSource = comic.source, chapterUrl = null, isSkipped = false)
                        },
                )
            }
            val changed =
                issues.mapNotNull { issue ->
                    val isWanted = issue.entry.issueKey == wanted.issueKey
                    val isMoved = isWanted || issue.record.comicUrl == null
                    var record = issue.record
                    if (isWanted) record = record.copy(comicUrl = null, comicSource = null, chapterUrl = null, isSkipped = false)
                    // What was read in the comic before stays read
                    if (isMoved && issue.isRead && !record.isTicked && issue.place != place) {
                        record = record.copy(isTicked = true, isPending = true)
                    }
                    if (record == issue.record) null else issue.entry.issueKey to record
                }
            return ComicChoice(
                SeriesRecord(comic.copy(issues = numbers.size), isChosen = true, checkedAt = now),
                changed.toMap(),
            )
        }
    }
}
