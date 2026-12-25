package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.preference.Preference
import eu.kanade.tachiyomi.data.preference.PreferenceKeys
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.BuildConfig.APPLICATION_ID as ID

object BackupConst {
    private const val NAME = "BackupRestorer"
    const val EXTRA_URI = "$ID.$NAME.EXTRA_URI"

    // Filter options
    const val BACKUP_CATEGORY = 0x1
    const val BACKUP_CATEGORY_MASK = 0x1
    const val BACKUP_CHAPTER = 0x2
    const val BACKUP_CHAPTER_MASK = 0x2
    const val BACKUP_HISTORY = 0x4
    const val BACKUP_HISTORY_MASK = 0x4
    const val BACKUP_TRACK = 0x8
    const val BACKUP_TRACK_MASK = 0x8
    const val BACKUP_APP_PREFS = 0x10
    const val BACKUP_APP_PREFS_MASK = 0x10
    const val BACKUP_SOURCE_PREFS = 0x20
    const val BACKUP_SOURCE_PREFS_MASK = 0x20
    const val BACKUP_CUSTOM_INFO = 0x40
    const val BACKUP_CUSTOM_INFO_MASK = 0x40
    const val BACKUP_READ_MANGA = 0x80
    const val BACKUP_READ_MANGA_MASK = 0x80
    const val BACKUP_EXTENSION_REPOS = 0x100
    const val BACKUP_EXTENSION_REPOS_MASK = 0x100
    const val BACKUP_PRIVATE_PREFS = 0x200
    const val BACKUP_PRIVATE_PREFS_MASK = 0x200
    const val BACKUP_READING_ORDERS = 0x400
    const val BACKUP_READING_ORDERS_MASK = 0x400

    const val BACKUP_ALL = 0x57F

    // Restore options
    const val RESTORE_LIBRARY = 0x1
    const val RESTORE_LIBRARY_MASK = 0x1
    const val RESTORE_CATEGORY = 0x2
    const val RESTORE_CATEGORY_MASK = 0x2
    const val RESTORE_APP_PREFS = 0x4
    const val RESTORE_APP_PREFS_MASK = 0x4
    const val RESTORE_EXTENSION_REPOS = 0x8
    const val RESTORE_EXTENSION_REPOS_MASK = 0x8
    const val RESTORE_SOURCE_PREFS = 0x10
    const val RESTORE_SOURCE_PREFS_MASK = 0x10
    const val RESTORE_READING_ORDERS = 0x20
    const val RESTORE_READING_ORDERS_MASK = 0x20

    const val RESTORE_ALL = 0x3F

    val EXTENSION_REPO_PREFERENCE_KEYS = setOf("extension_repos", "extension_repo_metadata")

    /** Not restored: a backup from another install would make both delete each other's files */
    val FOLDER_PREFERENCE_KEYS = setOf(PreferenceKeys.downloadsDirectory, PreferenceKeys.backupDirectory)

    /**
     * Whether the app setting [key] is left alone by a restore. BatCave's login is in the cookies, which
     * aren't in a backup: with only its name restored the app would look signed in without being so.
     */
    fun isNotRestored(key: String): Boolean =
        key in EXTENSION_REPO_PREFERENCE_KEYS ||
            key in FOLDER_PREFERENCE_KEYS ||
            (Preference.isPrivate(key) && key.endsWith("_${TrackManager.BATCAVE}"))
}
