package eu.kanade.tachiyomi.data.track.versedb

import android.content.Context
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.core.content.edit
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.tokenClient
import eu.kanade.tachiyomi.data.track.IssueRead
import eu.kanade.tachiyomi.data.track.IssueTrackService
import eu.kanade.tachiyomi.data.track.SeriesIssues
import kotlinx.coroutines.delay

/** Marks the issues read here as read on VerseDB on the day they were read, and as owned. */
class VerseDb(
    context: Context,
    id: Int,
) : IssueTrackService(context, id, "versedb_sent") {
    private val api by lazy { VerseDbApi(networkService.tokenClient(), ::getPassword) }

    @StringRes
    override fun nameRes() = R.string.versedb

    override fun getLogo() = R.drawable.ic_tracker_versedb

    override fun getTrackerColor() = Color.rgb(74, 20, 140)

    override fun getLogoColor() = Color.TRANSPARENT

    override suspend fun findSeries(title: String) = api.findSeries(title)

    override fun seriesUrl(series: CatalogueSeries) = "https://versedb.com/series/${series.id}/${series.slug}"

    override suspend fun loadIssues(seriesId: Long): SeriesIssues {
        val issues = api.getIssues(seriesId)
        val numbers = issues.map { it.key }.distinct()
        return SeriesIssues(
            issues.size,
            numbers.mapNotNull { number -> issues.findNumber(number)?.let { number to it.id } }.toMap(),
        )
    }

    override suspend fun sendReads(
        seriesId: Long,
        reads: List<IssueRead>,
    ) = reads.forEachIndexed { index, read ->
        if (index > 0) delay(PAUSE_MS)
        val key = read.issueId.toString()
        if (!sent.contains(key)) {
            api.markRead(read.issueId, read.time?.let(ComicTitles::day))
            sent.edit { putBoolean(key, false) }
        }
        if (!api.isInCollection(read.issueId)) api.addToCollection(read.issueId)
        sent.edit { putBoolean(key, true) }
    }

    override suspend fun signIn(token: String): String = api.getAccount(token).also { saveToken(it, token) }

    private companion object {
        const val PAUSE_MS = 500L
    }
}
