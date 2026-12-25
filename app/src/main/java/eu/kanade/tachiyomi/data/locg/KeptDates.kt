package eu.kanade.tachiyomi.data.locg

import android.content.Context
import androidx.core.content.edit

/** Release dates that were found, by the key of their [LocgEntry]. They are kept for good, as they hardly ever change. */
interface KeptDates {
    operator fun get(key: String): Edition?

    operator fun set(
        key: String,
        edition: Edition,
    )
}

class StoredDates(
    context: Context,
) : KeptDates {
    // A new name starts over, for when dates were matched wrongly
    private val preferences = context.getSharedPreferences("locg_dates_1", Context.MODE_PRIVATE)

    override fun get(key: String): Edition? = preferences.getString(key, null)?.let(::decode)

    override fun set(
        key: String,
        edition: Edition,
    ) = preferences.edit { putString(key, encode(edition)) }

    companion object {
        fun encode(edition: Edition) =
            listOf(edition.releaseDate, if (edition.isHardcover) "HC" else "", edition.publisher).joinToString("|")

        fun decode(text: String): Edition? {
            val parts = text.split("|", limit = 3)
            return if (parts.size == 3) Edition(parts[2], parts[0], parts[1] == "HC") else null
        }
    }
}
