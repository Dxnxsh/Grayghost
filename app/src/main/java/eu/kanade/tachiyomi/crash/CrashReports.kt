package eu.kanade.tachiyomi.crash

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import timber.log.Timber

/** Sends crashes to the developer, only when the user agreed to it. */
object CrashReports {
    /** False in builds without a google-services.json, which can't send anything. */
    fun isAvailable(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        if (!isAvailable(context)) return
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            // Crashes from before the user agreed are never sent
            crashlytics.deleteUnsentReports()
            crashlytics.setCrashlyticsCollectionEnabled(enabled)
        } catch (e: Exception) {
            Timber.e(e)
        }
    }
}
