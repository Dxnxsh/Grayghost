package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.preference.PreferenceKeys
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.data.track.TrackPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupConstTest {
    @Test
    fun `BatCave does not look signed in after a restore, other trackers stay signed in`() {
        assertTrue(BackupConst.isNotRestored(TrackPreferences.trackUsername(TrackManager.BATCAVE)))
        assertTrue(BackupConst.isNotRestored("__PRIVATE_pref_mangasync_password_1001"))
        assertFalse(BackupConst.isNotRestored(TrackPreferences.trackUsername(TrackManager.METRON)))
        assertFalse(BackupConst.isNotRestored(TrackPreferences.trackUsername(1)))
    }

    @Test
    fun `folders are not restored, other settings are`() {
        assertTrue(BackupConst.isNotRestored(PreferenceKeys.downloadsDirectory))
        assertFalse(BackupConst.isNotRestored(PreferenceKeys.themeDarkAmoled))
    }
}
