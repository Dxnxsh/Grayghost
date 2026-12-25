package eu.kanade.tachiyomi.data.track

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Track

/**
 * A track service that knows which individual chapters were read and the page each was left at,
 * instead of only the last chapter. Chapters that were skipped stay unread.
 */
interface ChapterSyncTrackService {
    /** Takes over what was read elsewhere into [chapters], and returns the ones that changed. */
    fun applyRemote(
        track: Track,
        chapters: List<Chapter>,
    ): List<Chapter>

    /** Sends what was read here in [chapters] and isn't on the service yet. */
    suspend fun sendLocal(
        track: Track,
        chapters: List<Chapter>,
    )

    /** Sends the page [chapter] was left at. */
    suspend fun sendPage(chapter: Chapter)
}
