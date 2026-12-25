package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import kotlinx.coroutines.flow.MutableStateFlow
import timber.log.Timber

data class ReaderChapter(
    val chapter: Chapter,
) {
    val stateFlow = MutableStateFlow<State>(State.Wait)
    var state: State
        get() = stateFlow.value
        set(value) {
            stateFlow.value = value
        }

    val pages: List<ReaderPage>?
        get() = (state as? State.Loaded)?.pages

    var pageLoader: PageLoader? = null

    var requestedPage: Int = 0

    /** Set while a reading order is being read, as its chapters are of different comics */
    var listed: ListedIssue? = null

    private var references = 0

    fun ref() {
        references++
    }

    fun unref() {
        references--
        if (references == 0) {
            if (pageLoader != null) {
                Timber.d("Recycling chapter ${chapter.name}")
            }
            pageLoader?.recycle()
            pageLoader = null
            state = State.Wait
        }
    }

    sealed class State {
        object Wait : State()

        object Loading : State()

        class Error(
            val error: Throwable,
        ) : State()

        class Loaded(
            val pages: List<ReaderPage>,
        ) : State()
    }
}

/** What a chapter is called in a reading order, and the comic it is from */
class ListedIssue(
    val title: String,
    val manga: Manga,
) {
    /** The issue after this one when its comic still has to be found, so that it isn't the last one */
    var waitingFor: String? = null

    /** Why [waitingFor] could not be found */
    var problem: String? = null
}
