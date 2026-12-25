package eu.kanade.tachiyomi.data.locg

import android.content.Context
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.tokenClient
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.util.system.executeOnIO
import eu.kanade.tachiyomi.util.system.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** What was read on BatCave and can go to League of Comic Geeks */
class LocgPlan(
    private val context: Context,
) {
    private val store = LocgStore(context)
    val dates = StoredDates(context)

    /** With only the release dates that were looked up already, so without going online */
    suspend fun load(): List<LocgEntry> =
        withIOContext {
            LocgExporter(listOfNotNull(metron(isKeptOnly = true), gcd(isKeptOnly = true)), store.onLocg, dates).export(getReadComics())
        }

    /** Metron, if there is a token it accepts */
    fun metron(isKeptOnly: Boolean): MetronApi? =
        store.metronToken
            .takeIf { it.isNotEmpty() && !store.isMetronRefused }
            ?.let { MetronApi(client, it, cache(isKeptOnly)) }

    fun gcd(isKeptOnly: Boolean) = GcdApi(client, cache(isKeptOnly))

    private val client by lazy { Injekt.get<NetworkHelper>().tokenClient() }

    private fun cache(isKeptOnly: Boolean) = TextCache(File(context.filesDir, "release_dates"), isKeptOnly)

    suspend fun getReadComics(): List<ReadComic> {
        val db = Injekt.get<DatabaseHelper>()
        val sourceManager = Injekt.get<SourceManager>()
        val batCave = Injekt.get<TrackManager>().batCave
        return db
            .getMangas()
            .executeOnIO()
            .filter { batCave.accept(sourceManager.getOrStub(it.source)) }
            .mapNotNull { manga ->
                val chapters = db.getChapters(manga).executeOnIO()
                if (chapters.none { it.read }) return@mapNotNull null
                val readAt = db.getHistoryByMangaId(manga.id!!).executeOnIO().associate { it.chapter_id to it.last_read }
                ReadComic(
                    title = manga.originalTitle,
                    publisher = LocgExporter.publisherOf(manga.description.orEmpty()),
                    chapters =
                        chapters
                            .sortedBy { it.chapter_number }
                            .map { ReadChapter(it.name, it.date_upload, readAt[it.id] ?: 0, it.read) },
                )
            }
    }
}
