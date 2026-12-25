package eu.kanade.tachiyomi.ui.setting

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.preference.PreferenceScreen
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.backup.BackupConst
import eu.kanade.tachiyomi.data.backup.BackupCreatorJob
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.locg.LocgExporter
import eu.kanade.tachiyomi.data.locg.LocgFile
import eu.kanade.tachiyomi.data.locg.LocgLookupJob
import eu.kanade.tachiyomi.data.locg.LocgStore
import eu.kanade.tachiyomi.data.locg.MetronApi
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.setting.locg.LocgPreviewController
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.disableItems
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withUIContext
import eu.kanade.tachiyomi.util.view.requestFilePermissionsSafe
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import eu.kanade.tachiyomi.widget.preference.showTokenDialog
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.IOException

class SettingsBackupController : SettingsController() {
    /**
     * Flags containing information of what to backup.
     */
    private var backupFlags = 0

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)
        requestFilePermissionsSafe(500, preferences)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) =
        screen.apply {
            titleRes = R.string.backup_and_restore

            preference {
                key = "pref_create_backup"
                titleRes = R.string.create_backup
                summaryRes = R.string.can_be_used_to_restore

                onClick {
                    if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                        context.toast(R.string.restore_miui_warning, Toast.LENGTH_LONG)
                    }

                    if (!BackupCreatorJob.isManualJobRunning(context)) {
                        showBackupCreateDialog()
                    } else {
                        context.toast(R.string.backup_in_progress)
                    }
                }
            }
            preference {
                key = "pref_restore_backup"
                titleRes = R.string.restore_backup
                summaryRes = R.string.restore_from_backup_file

                onClick {
                    if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                        context.toast(R.string.restore_miui_warning, Toast.LENGTH_LONG)
                    }

                    if (!BackupRestoreJob.isRunning(context)) {
                        (activity as? MainActivity)?.getExtensionUpdates(true)
                        val intent = Intent(Intent.ACTION_GET_CONTENT)
                        intent.addCategory(Intent.CATEGORY_OPENABLE)
                        intent.type = "*/*"
                        val title = resources?.getString(R.string.select_backup_file)
                        val chooser = Intent.createChooser(intent, title)
                        startActivityForResult(chooser, CODE_BACKUP_RESTORE)
                    } else {
                        context.toast(R.string.restore_in_progress)
                    }
                }
            }

            preferenceCategory {
                titleRes = R.string.automatic_backups

                intListPreference(activity) {
                    bindTo(preferences.backupInterval())
                    titleRes = R.string.backup_frequency
                    entriesRes =
                        arrayOf(
                            R.string.manual,
                            R.string.every_6_hours,
                            R.string.every_12_hours,
                            R.string.daily,
                            R.string.every_2_days,
                            R.string.weekly,
                        )
                    entryValues = listOf(0, 6, 12, 24, 48, 168)

                    onChange { newValue ->
                        val interval = newValue as Int
                        BackupCreatorJob.setupTask(context, interval)
                        true
                    }
                }
                preference {
                    bindTo(preferences.backupsDirectory())
                    titleRes = R.string.backup_location

                    onClick {
                        try {
                            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            startActivityForResult(intent, CODE_BACKUP_DIR)
                        } catch (e: ActivityNotFoundException) {
                            activity?.toast(R.string.file_picker_error)
                        }
                    }

                    visibleIf(preferences.backupInterval()) { it > 0 }

                    preferences
                        .backupsDirectory()
                        .asFlow()
                        .onEach { path ->
                            val dir = UniFile.fromUri(context, path.toUri())
                            summary = dir.filePath + "/automatic"
                        }.launchIn(viewScope)
                }
                intListPreference(activity) {
                    bindTo(preferences.numberOfBackups())
                    titleRes = R.string.max_auto_backups
                    entries = (1..5).map(Int::toString)
                    entryRange = 1..5

                    visibleIf(preferences.backupInterval()) { it > 0 }
                }
            }

            locgCategory()

            infoPreference(R.string.backup_info)
        }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        inflater.inflate(R.menu.settings_backup, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_backup_help -> activity?.openInBrowser(HELP_URL)
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        if (data != null && resultCode == Activity.RESULT_OK) {
            val activity = activity ?: return
            val uri = data.data

            if (uri == null) {
                activity.toast(R.string.backup_restore_invalid_uri)
                return
            }

            when (requestCode) {
                CODE_BACKUP_DIR -> {
                    // Get UriPermission so it's possible to write files
                    val flags =
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION

                    activity.contentResolver.takePersistableUriPermission(uri, flags)
                    preferences.backupsDirectory().set(uri.toString())
                }

                CODE_LOCG_READ -> readLocgExport(uri)

                CODE_BACKUP_CREATE -> {
                    val flags =
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION

                    activity.contentResolver.takePersistableUriPermission(uri, flags)
                    activity.toast(R.string.creating_backup)
                    BackupCreatorJob.startNow(activity, uri, backupFlags)
                }

                CODE_BACKUP_RESTORE -> {
                    (activity as? MainActivity)?.showNotificationPermissionPrompt(true)
                    showBackupRestoreDialog(uri)
                }
            }
        }
    }

    private fun PreferenceScreen.locgCategory() {
        val store = LocgStore(context)
        preferenceCategory {
            titleRes = R.string.locg

            preference {
                key = "pref_locg_export"
                titleRes = R.string.locg_export
                summaryRes = R.string.locg_export_info

                onClick { router.pushController(LocgPreviewController().withFadeTransaction()) }
            }
            preference {
                key = PREF_LOCG_SKIP
                titleRes = R.string.locg_skip
                summary = locgSkipSummary(context, store)

                onClick {
                    startLocgPicker(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                        CODE_LOCG_READ,
                    )
                }
            }
            preference {
                key = "pref_metron_token"
                titleRes = R.string.metron_token
                summaryRes =
                    when {
                        store.metronToken.isEmpty() -> R.string.metron_token_missing
                        store.isMetronRefused -> R.string.metron_token_refused
                        else -> R.string.metron_token_set
                    }

                onClick {
                    activity?.showTokenDialog(R.string.metron_token, R.string.metron_token_info, MetronApi.TOKEN_URL) { token ->
                        store.metronToken = token
                        summaryRes = R.string.metron_token_set
                        // Don't wait for the Grand Comics Database any longer
                        if (store.continuesAt > 0) LocgLookupJob.start(context, isRestart = true)
                    }
                }
            }
        }
    }

    private fun locgSkipSummary(
        context: Context,
        store: LocgStore,
    ): String {
        val count = store.onLocg.size
        return if (count == 0) context.getString(R.string.locg_skip_info) else context.getString(R.string.locg_skip_count, count)
    }

    private fun startLocgPicker(
        intent: Intent,
        code: Int,
    ) {
        try {
            startActivityForResult(intent, code)
        } catch (e: ActivityNotFoundException) {
            activity?.toast(R.string.file_picker_error)
        }
    }

    private fun readLocgExport(uri: Uri) {
        val context = activity?.applicationContext ?: return
        launchIO {
            val store = LocgStore(context)
            val result =
                runCatching {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't open the file")
                    store.onLocg = LocgExporter.keysOf(input.use(LocgFile::read))
                }
            withUIContext {
                result.exceptionOrNull()?.let { context.toast(it.message ?: context.getString(R.string.unknown_error)) }
                findPreference(PREF_LOCG_SKIP)?.summary = locgSkipSummary(context, store)
            }
        }
    }

    fun createBackup(flags: Int) {
        backupFlags = flags
        try {
            // Use Android's built-in file creator
            val intent =
                Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/*")
                    .putExtra(Intent.EXTRA_TITLE, Backup.getBackupFilename())

            startActivityForResult(intent, CODE_BACKUP_CREATE)
        } catch (e: ActivityNotFoundException) {
            activity?.toast(R.string.file_picker_error)
        }
    }

    private fun showBackupCreateDialog() {
        val activity = activity ?: return
        val options =
            arrayOf(
                R.string.library_entries,
                R.string.categories,
                R.string.chapters,
                R.string.tracking,
                R.string.history,
                R.string.custom_manga_info,
                R.string.all_read_manga,
                R.string.app_settings,
                R.string.source_settings,
                R.string.extension_repos,
                R.string.reading_orders,
                R.string.private_settings,
            ).map { activity.getString(it) }
        val privateSettingsIndex = options.lastIndex

        activity
            .materialAlertDialog()
            .setTitle(R.string.what_should_backup)
            .setMultiChoiceItems(
                options.toTypedArray(),
                List(options.size) { index -> index != privateSettingsIndex }.toBooleanArray(),
            ) { dialog, position, _ ->
                if (position == 0) {
                    val listView = (dialog as AlertDialog).listView
                    listView.setItemChecked(position, true)
                }
            }.setPositiveButton(R.string.create) { dialog, _ ->
                val listView = (dialog as AlertDialog).listView
                var flags = 0
                for (i in 1 until listView.count) {
                    if (listView.isItemChecked(i)) {
                        when (i) {
                            1 -> flags = flags or BackupConst.BACKUP_CATEGORY
                            2 -> flags = flags or BackupConst.BACKUP_CHAPTER
                            3 -> flags = flags or BackupConst.BACKUP_TRACK
                            4 -> flags = flags or BackupConst.BACKUP_HISTORY
                            5 -> flags = flags or BackupConst.BACKUP_CUSTOM_INFO
                            6 -> flags = flags or BackupConst.BACKUP_READ_MANGA
                            7 -> flags = flags or BackupConst.BACKUP_APP_PREFS
                            8 -> flags = flags or BackupConst.BACKUP_SOURCE_PREFS
                            9 -> flags = flags or BackupConst.BACKUP_EXTENSION_REPOS
                            10 -> flags = flags or BackupConst.BACKUP_READING_ORDERS
                            11 -> flags = flags or BackupConst.BACKUP_PRIVATE_PREFS
                        }
                    }
                }
                createBackup(flags)
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
            .apply {
                disableItems(arrayOf(options.first()))
            }
    }

    private fun showBackupRestoreDialog(uri: Uri) {
        val activity = activity ?: return

        try {
            val results = BackupFileValidator().validate(activity, uri)

            var message = activity.getString(R.string.restore_content_full)
            if (results.missingSources.isNotEmpty()) {
                message += "\n\n${activity.getString(R.string.restore_missing_sources)}\n${
                    results.missingSources.joinToString(
                        "\n",
                    ) { "- $it" }
                }"
            }
            if (results.missingTrackers.isNotEmpty()) {
                message += "\n\n${activity.getString(R.string.restore_missing_trackers)}\n${
                    results.missingTrackers.joinToString(
                        "\n",
                    ) { "- $it" }
                }"
            }

            activity
                .materialAlertDialog()
                .setTitle(R.string.restore_backup)
                .setMessage(message)
                .setPositiveButton(R.string.restore) { _, _ ->
                    showRestoreOptionsDialog(uri)
                }.setNegativeButton(android.R.string.cancel, null)
                .show()
        } catch (e: Exception) {
            activity
                .materialAlertDialog()
                .setTitle(R.string.invalid_backup_file)
                .setMessage(e.message)
                .setPositiveButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showRestoreOptionsDialog(uri: Uri) {
        val activity = activity ?: return
        val options =
            arrayOf(
                R.string.library_entries,
                R.string.categories,
                R.string.app_settings,
                R.string.extension_repos,
                R.string.source_settings,
                R.string.reading_orders,
            ).map { activity.getString(it) }

        activity
            .materialAlertDialog()
            .setTitle(R.string.what_should_restore)
            .setMultiChoiceItems(
                options.toTypedArray(),
                options.map { true }.toBooleanArray(),
            ) { dialog, _, _ ->
                val listView = (dialog as AlertDialog).listView
                val anyChecked = (0 until listView.count).any { listView.isItemChecked(it) }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = anyChecked
            }.setPositiveButton(R.string.restore) { dialog, _ ->
                val listView = (dialog as AlertDialog).listView
                var flags = 0
                for (i in 0 until listView.count) {
                    if (listView.isItemChecked(i)) {
                        when (i) {
                            0 -> flags = flags or BackupConst.RESTORE_LIBRARY
                            1 -> flags = flags or BackupConst.RESTORE_CATEGORY
                            2 -> flags = flags or BackupConst.RESTORE_APP_PREFS
                            3 -> flags = flags or BackupConst.RESTORE_EXTENSION_REPOS
                            4 -> flags = flags or BackupConst.RESTORE_SOURCE_PREFS
                            5 -> flags = flags or BackupConst.RESTORE_READING_ORDERS
                        }
                    }
                }
                val context = applicationContext
                if (context != null) {
                    activity.toast(R.string.restoring_backup)
                    BackupRestoreJob.start(context, uri, flags)
                }
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

private const val CODE_BACKUP_DIR = 503
private const val CODE_BACKUP_CREATE = 504
private const val CODE_BACKUP_RESTORE = 505
private const val CODE_LOCG_READ = 507

private const val PREF_LOCG_SKIP = "pref_locg_skip"

private const val HELP_URL = "https://mihon.app/docs/guides/backups"
