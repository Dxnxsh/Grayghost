package eu.kanade.tachiyomi.ui.setting

import android.app.Activity
import android.widget.Toast
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.locg.MetronApi
import eu.kanade.tachiyomi.data.preference.asImmediateFlowIn
import eu.kanade.tachiyomi.data.track.EnhancedTrackService
import eu.kanade.tachiyomi.data.track.IssueSyncJob
import eu.kanade.tachiyomi.data.track.IssueSyncStatus
import eu.kanade.tachiyomi.data.track.IssueTrackService
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.data.track.TrackPreferences
import eu.kanade.tachiyomi.data.track.TrackService
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiApi
import eu.kanade.tachiyomi.data.track.batcave.BatCave
import eu.kanade.tachiyomi.data.track.batcave.BatCaveApi
import eu.kanade.tachiyomi.data.track.hikka.HikkaApi
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBakaApi
import eu.kanade.tachiyomi.data.track.metron.Metron
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeListApi
import eu.kanade.tachiyomi.data.track.shikimori.ShikimoriApi
import eu.kanade.tachiyomi.data.track.versedb.VerseDbApi
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withUIContext
import eu.kanade.tachiyomi.util.view.snack
import eu.kanade.tachiyomi.widget.preference.TrackLoginDialog
import eu.kanade.tachiyomi.widget.preference.TrackLogoutDialog
import eu.kanade.tachiyomi.widget.preference.TrackerPreference
import eu.kanade.tachiyomi.widget.preference.showTokenDialog
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import eu.kanade.tachiyomi.data.preference.PreferenceKeys as Keys

class SettingsTrackingController :
    SettingsController(),
    TrackLoginDialog.Listener,
    TrackLogoutDialog.Listener {
    private val trackManager: TrackManager by injectLazy()
    val trackPreferences: TrackPreferences by injectLazy()
    private var isSigningInToBatCave = false

    override fun setupPreferenceScreen(screen: PreferenceScreen) =
        screen.apply {
            titleRes = R.string.tracking

            switchPreference {
                key = Keys.autoUpdateTrack
                titleRes = R.string.update_tracking_after_reading
                defaultValue = true
            }
            switchPreference {
                key = Keys.trackMarkedAsRead
                titleRes = R.string.update_tracking_marked_read
                defaultValue = false
            }
            preferenceCategory {
                titleRes = R.string.services

                trackPreference(trackManager.myAnimeList) {
                    activity?.openInBrowser(MyAnimeListApi.authUrl(), trackManager.myAnimeList.getLogoColor(), true)
                }
                trackPreference(trackManager.aniList) {
                    activity?.openInBrowser(AnilistApi.authUrl(), trackManager.aniList.getLogoColor(), true)
                }
                preference {
                    key = "update_anilist_scoring"
                    isPersistent = false
                    isIconSpaceReserved = true
                    title = context.getString(R.string.update_tracking_scoring_type, context.getString(R.string.anilist))

                    preferences
                        .getStringPref(trackManager.aniList.getUsername())
                        .asImmediateFlowIn(viewScope) {
                            isVisible = it.isNotEmpty()
                        }

                    onClick {
                        viewScope.launchIO {
                            val (result, error) = trackManager.aniList.updatingScoring()
                            if (result) {
                                view?.snack(R.string.scoring_type_updated)
                            } else {
                                view?.snack(
                                    context.getString(
                                        R.string.could_not_update_scoring_,
                                        error?.localizedMessage.orEmpty(),
                                    ),
                                )
                            }
                        }
                    }
                }
                trackPreference(trackManager.kitsu) {
                    val dialog = TrackLoginDialog(trackManager.kitsu, R.string.email)
                    dialog.targetController = this@SettingsTrackingController
                    dialog.showDialog(router)
                }
                trackPreference(trackManager.mangaUpdates) {
                    val dialog = TrackLoginDialog(trackManager.mangaUpdates, R.string.username)
                    dialog.targetController = this@SettingsTrackingController
                    dialog.showDialog(router)
                }
                trackPreference(trackManager.shikimori) {
                    activity?.openInBrowser(ShikimoriApi.authUrl(), trackManager.shikimori.getLogoColor(), true)
                }
                trackPreference(trackManager.bangumi) {
                    activity?.openInBrowser(BangumiApi.authUrl(), trackManager.bangumi.getLogoColor(), true)
                }
                trackPreference(trackManager.hikka) {
                    activity?.openInBrowser(HikkaApi.authUrl(), trackManager.hikka.getLogoColor(), true)
                }
                trackPreference(trackManager.mangaBaka) {
                    activity?.openInBrowser(MangaBakaApi.authUrl(), trackManager.mangaBaka.getLogoColor(), true)
                }
                infoPreference(R.string.tracking_info)
            }
            preferenceCategory {
                titleRes = R.string.enhanced_services
                val sourceManager = Injekt.get<SourceManager>()
                val enhancedTrackers =
                    trackManager.services
                        .filter { service ->
                            if (service !is EnhancedTrackService) return@filter false
                            sourceManager.getCatalogueSources().any { service.accept(it) }
                        }
                enhancedTrackers.forEach { trackPreference(it) }
                infoPreference(R.string.enhanced_tracking_info)
            }
        }

    private inline fun PreferenceGroup.trackPreference(
        service: TrackService,
        crossinline login: () -> Unit = { },
    ): TrackerPreference =
        add(
            TrackerPreference(context).apply {
                key = trackPreferences.trackUsername(service).key()
                title = context.getString(service.nameRes())
                iconRes = service.getLogo()
                iconColor = service.getLogoColor()
                if (service is IssueTrackService) showSending(service)
                onClick {
                    if (service is BatCave && !service.isLogged) {
                        signInToBatCave(openSite = true)
                    } else if (service is IssueTrackService && !service.isLogged) {
                        signInWithToken(service)
                    } else if (service.isLogged) {
                        if (service is EnhancedTrackService) {
                            service.logout()
                            updatePreference(service)
                        } else {
                            val dialog = TrackLogoutDialog(service)
                            dialog.targetController = this@SettingsTrackingController
                            dialog.showDialog(router)
                        }
                    } else {
                        if (service is EnhancedTrackService) {
                            service.loginNoop()
                            updatePreference(service)
                        } else {
                            login()
                        }
                    }
                }
            },
        )

    /** Keeps the row up to date with what is being sent */
    private fun TrackerPreference.showSending(service: IssueTrackService) {
        if (service.isLogged) IssueSyncJob.checkIfUnknown(context, service.id)
        IssueSyncJob
            .getStatus(context, service.id)
            .onEach { status ->
                val step = (status as? IssueSyncStatus.Sending)?.step
                progress = step?.let { it.done to it.total }
                summary =
                    when (status) {
                        null -> null
                        is IssueSyncStatus.Sending ->
                            if (status.step.total > 0) {
                                context.getString(
                                    R.string.issue_sync_step,
                                    status.step.done + 1,
                                    status.step.total,
                                    status.step.title,
                                )
                            } else {
                                context.getString(R.string.issue_sync_starting)
                            }
                        IssueSyncStatus.Waiting -> context.getString(R.string.issue_sync_waiting)
                        IssueSyncStatus.Refused -> context.getString(R.string.issue_sync_refused)
                        is IssueSyncStatus.Finished -> {
                            val isAllSent = status.missing == 0 && status.failed == 0
                            listOfNotNull(
                                context.getString(
                                    if (isAllSent) R.string.issue_sync_finished else R.string.issue_sync_checked,
                                ),
                                context.getString(R.string.issue_sync_missing, status.missing).takeIf { status.missing > 0 },
                                context.getString(R.string.issue_sync_failed, status.failed).takeIf { status.failed > 0 },
                            ).joinToString(" · ")
                        }
                    }
            }.launchIn(viewScope)
    }

    private fun signInWithToken(service: IssueTrackService) {
        val isMetron = service is Metron
        val info = if (isMetron) R.string.metron_tracker_info else R.string.versedb_token_info
        val done = if (isMetron) R.string.metron_signed_in else R.string.versedb_signed_in
        val url = if (isMetron) MetronApi.TOKEN_URL else VerseDbApi.TOKEN_URL
        activity?.showTokenDialog(service.nameRes(), info, url) { token ->
            launchIO {
                val result = runCatching { service.signIn(token) }
                withUIContext {
                    val activity = activity ?: return@withUIContext
                    val text =
                        result.fold(
                            { activity.getString(done, it) },
                            { it.message ?: activity.getString(R.string.unknown_error) },
                        )
                    activity.toast(text, Toast.LENGTH_LONG)
                    updatePreference(service)
                }
            }
        }
    }

    /** Uses the account signed in to in the WebView; opens the site when there is none yet. */
    private fun signInToBatCave(openSite: Boolean) {
        val service = trackManager.batCave
        launchIO {
            val result = runCatching { service.signIn() }
            withUIContext {
                val activity = activity ?: return@withUIContext
                val account = result.getOrNull()
                when {
                    account != null -> activity.toast(activity.getString(R.string.batcave_signed_in, account))
                    openSite -> {
                        isSigningInToBatCave = true
                        activity.startActivity(
                            WebViewActivity.newIntent(
                                activity,
                                BatCaveApi.BASE_URL,
                                title = activity.getString(R.string.batcave),
                            ),
                        )
                    }
                    else ->
                        activity.toast(
                            result.exceptionOrNull()?.message ?: activity.getString(R.string.batcave_not_signed_in),
                        )
                }
                updatePreference(service)
            }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        super.onActivityResumed(activity)
        if (isSigningInToBatCave) {
            isSigningInToBatCave = false
            signInToBatCave(openSite = false)
        }
        updatePreference(trackManager.myAnimeList)
        updatePreference(trackManager.aniList)
        updatePreference(trackManager.shikimori)
        updatePreference(trackManager.bangumi)
        updatePreference(trackManager.hikka)
        updatePreference(trackManager.mangaBaka)
    }

    private fun updatePreference(service: TrackService) {
        val pref = findPreference(trackPreferences.trackUsername(service).key()) as? TrackerPreference
        pref?.notifyChanged()
    }

    override fun trackLoginDialogClosed(service: TrackService) {
        updatePreference(service)
    }

    override fun trackLogoutDialogClosed(service: TrackService) {
        updatePreference(service)
    }
}
