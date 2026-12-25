package eu.kanade.tachiyomi.data.track.metron

import android.content.Context
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.core.content.edit
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.tokenClient
import eu.kanade.tachiyomi.data.locg.LocgStore
import eu.kanade.tachiyomi.data.locg.MetronApi
import eu.kanade.tachiyomi.data.track.IssueRead
import eu.kanade.tachiyomi.data.track.IssueTrackService
import java.io.File

/** Adds the issues read here to the Metron collection, as read at the time they were read. */
class Metron(
    private val context: Context,
    id: Int,
) : IssueTrackService(context, id, "metron_sent") {
    private val store by lazy { LocgStore(context) }

    // With the answers that looking up release dates got
    private fun api(token: String = getPassword()) =
        MetronApi(networkService.tokenClient(), token, TextCache(File(context.filesDir, "release_dates")))

    @StringRes
    override fun nameRes() = R.string.metron

    override fun getLogo() = R.drawable.ic_tracker_metron

    override fun getTrackerColor() = Color.rgb(0, 105, 120)

    override fun getLogoColor() = Color.TRANSPARENT

    override suspend fun findSeries(title: String) = api().findSeries(title)

    override fun seriesUrl(series: CatalogueSeries) = "https://metron.cloud/series/${series.id}/"

    override suspend fun loadIssues(seriesId: Long) = api().getSeriesIssues(seriesId)

    override suspend fun sendReads(
        seriesId: Long,
        reads: List<IssueRead>,
    ) = api().sendReads(seriesId, reads) { sent.edit { putBoolean(it.issueId.toString(), true) } }

    override suspend fun signIn(token: String): String {
        api(token).checkToken()
        // Looking up release dates needs one too
        store.metronToken = token
        // Metron doesn't tell whose token it is
        return ACCOUNT.also { saveToken(it, token) }
    }

    override fun logout() {
        if (store.metronToken == getPassword()) store.metronToken = ""
        super.logout()
    }

    private companion object {
        const val ACCOUNT = "Metron"
    }
}
