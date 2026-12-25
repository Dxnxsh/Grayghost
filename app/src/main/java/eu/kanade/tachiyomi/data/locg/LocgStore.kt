package eu.kanade.tachiyomi.data.locg

import android.content.Context
import androidx.core.content.edit

/** What the exports for League of Comic Geeks remember. Not part of backups. */
class LocgStore(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("locg", Context.MODE_PRIVATE)

    var metronToken: String
        get() = preferences.getString("metron_token", "").orEmpty()
        set(value) =
            preferences.edit {
                putString("metron_token", value)
                remove("metron_refused")
            }

    /** Metron doesn't accept the token any more */
    var isMetronRefused: Boolean
        get() = preferences.getBoolean("metron_refused", false)
        set(value) = preferences.edit { putBoolean("metron_refused", value) }

    /** When the Grand Comics Database can be asked again */
    var gcdPausedUntil: Long
        get() = preferences.getLong("gcd_paused_until", 0)
        set(value) = preferences.edit { putLong("gcd_paused_until", value) }

    /** When looking up release dates continues, or 0 */
    var continuesAt: Long
        get() = preferences.getLong("continues_at", 0)
        set(value) = preferences.edit { putLong("continues_at", value) }

    /** Why looking up release dates ended early, or empty */
    var problem: String
        get() = preferences.getString("problem", "").orEmpty()
        set(value) = preferences.edit { putString("problem", value) }

    /** Read according to League of Comic Geeks' own export */
    var onLocg: Set<String>
        get() = getSet("on_locg")
        set(value) = preferences.edit { putStringSet("on_locg", value) }

    var exported: Set<String>
        get() = getSet("exported")
        set(value) = preferences.edit { putStringSet("exported", value) }

    /** What the user doesn't want in the file */
    var unticked: Set<String>
        get() = getSet("unticked")
        set(value) = preferences.edit { putStringSet("unticked", value) }

    var markRead: Boolean
        get() = preferences.getBoolean("mark_read", true)
        set(value) = preferences.edit { putBoolean("mark_read", value) }

    var markOwned: Boolean
        get() = preferences.getBoolean("mark_owned", true)
        set(value) = preferences.edit { putBoolean("mark_owned", value) }

    private fun getSet(key: String): Set<String> = preferences.getStringSet(key, null).orEmpty().toSet()
}
