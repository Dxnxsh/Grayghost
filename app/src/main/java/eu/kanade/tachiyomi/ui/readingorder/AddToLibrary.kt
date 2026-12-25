package eu.kanade.tachiyomi.ui.readingorder

import android.app.Activity
import android.view.View
import com.bluelinelabs.conductor.Controller
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaCategory
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.util.addOrRemoveToFavorites
import eu.kanade.tachiyomi.util.autoAddTrack
import eu.kanade.tachiyomi.util.moveCategories
import eu.kanade.tachiyomi.util.view.snack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date

/**
 * Adds [comics] to the library, the way that is done for one on its own page: with the category the user
 * set as the default, or the question which ones to use.
 */
internal fun addToLibrary(
    comics: List<Manga>,
    view: View,
    activity: Activity,
    controller: Controller,
    onChanged: () -> Unit,
) {
    val db = Injekt.get<DatabaseHelper>()
    val preferences = Injekt.get<PreferencesHelper>()
    // A second tap must not take them out again
    val missing = comics.filter { !it.favorite }
    if (missing.isEmpty()) return
    missing.singleOrNull()?.let { comic ->
        comic.addOrRemoveToFavorites(
            db,
            preferences,
            view,
            activity,
            Injekt.get<SourceManager>(),
            controller,
            onMangaAdded = { onChanged() },
            onMangaMoved = onChanged,
            onMangaDeleted = {},
        )
        return
    }
    val categories = db.getCategories().executeAsBlocking()
    val default = categories.find { it.id == preferences.defaultCategory() }
    db.inTransaction {
        missing.forEach { comic ->
            comic.favorite = true
            comic.date_added = Date().time
            db.insertManga(comic).executeAsBlocking()
        }
        if (default != null) db.setMangaCategories(missing.map { MangaCategory.create(it, default) }, missing)
    }
    missing.forEach { it.autoAddTrack(db, onChanged) }
    onChanged()
    if (default == null && preferences.defaultCategory() != 0 && categories.isNotEmpty()) {
        missing.moveCategories(db, activity, onChanged)
    } else {
        view.snack(R.string.added_to_library)
    }
}
