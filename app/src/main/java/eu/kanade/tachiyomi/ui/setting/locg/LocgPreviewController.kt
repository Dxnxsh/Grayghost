package eu.kanade.tachiyomi.ui.setting.locg

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.isVisible
import androidx.core.view.marginBottom
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.locg.LocgEntry
import eu.kanade.tachiyomi.data.locg.LocgFile
import eu.kanade.tachiyomi.data.locg.LocgLookupJob
import eu.kanade.tachiyomi.data.locg.LocgPlan
import eu.kanade.tachiyomi.data.locg.LocgRow
import eu.kanade.tachiyomi.data.locg.LocgStore
import eu.kanade.tachiyomi.databinding.LocgPreviewControllerBinding
import eu.kanade.tachiyomi.ui.base.controller.BaseController
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withUIContext
import eu.kanade.tachiyomi.util.view.scrollViewWith
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date
import kotlin.math.roundToInt

/** Shows what the file for League of Comic Geeks will have, and saves it. */
class LocgPreviewController :
    BaseController<LocgPreviewControllerBinding>(),
    LocgPreviewAdapter.Listener {
    private lateinit var store: LocgStore
    private var adapter: LocgPreviewAdapter? = null
    private var menu: Menu? = null

    /** Everything that was read, or null until it is known */
    private var entries: List<LocgEntry>? = null
    private var lookupState: WorkInfo.State? = null
    private var isExportedShown = false
    private val expanded = mutableSetOf<String>()

    override val isMarkedRead get() = store.markRead
    override val isMarkedOwned get() = store.markOwned

    private val isLookingUp get() = lookupState?.isFinished == false

    override fun createBinding(inflater: LayoutInflater) = LocgPreviewControllerBinding.inflate(inflater)

    override fun getTitle(): String? = activity?.getString(R.string.locg_export)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        val context = view.context
        store = LocgStore(context)
        adapter = LocgPreviewAdapter(this, DateFormat.getDateInstance(DateFormat.MEDIUM))
        binding.recycler.adapter = adapter
        binding.recycler.layoutManager = LinearLayoutManager(context)
        binding.recycler.itemAnimator = null
        val fabMargin = binding.fab.marginBottom
        val fabSpace = (FAB_SPACE_DP * context.resources.displayMetrics.density).roundToInt()
        scrollViewWith(
            binding.recycler,
            padBottom = true,
            afterInsets = { insets ->
                val bottom = insets.getInsets(systemBars()).bottom
                binding.fab.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = bottom + fabMargin }
                binding.recycler.updatePadding(bottom = bottom + fabSpace)
            },
        )
        binding.fab.setOnClickListener { chooseFile() }

        viewScope.launch {
            load(context)
            if (getShownEntries().any { it.isWaiting }) LocgLookupJob.start(context, isWithExported = isExportedShown)
            // Every change means a date may have been found
            LocgLookupJob.getInfo(context).conflate().collect { infos ->
                lookupState = (infos.find { !it.state.isFinished } ?: infos.lastOrNull())?.state
                load(context)
                delay(REFRESH_MS)
            }
        }
    }

    override fun onAttach(view: View) {
        super.onAttach(view)
        LocgLookupJob.isPreviewOpen = true
    }

    override fun onDetach(view: View) {
        LocgLookupJob.isPreviewOpen = false
        super.onDetach(view)
    }

    override fun onDestroyView(view: View) {
        adapter = null
        menu = null
        super.onDestroyView(view)
    }

    private suspend fun load(context: Context) {
        try {
            entries = LocgPlan(context.applicationContext).load()
        } catch (e: IOException) {
            Timber.e(e)
            context.toast(e.message)
        }
        show()
    }

    private fun getShownEntries(): List<LocgEntry> {
        val exported = if (isExportedShown) emptySet() else store.exported
        return entries.orEmpty().filter { it.key !in exported }
    }

    private fun show() {
        val adapter = adapter ?: return
        val shown = getShownEntries()
        val unticked = store.unticked
        adapter.submitList(previewItems(shown, unticked, expanded, ::describe))
        binding.progress.isVisible = entries == null
        if (entries != null && shown.isEmpty()) {
            binding.emptyView.show(R.drawable.ic_check_24dp, R.string.locg_nothing_new)
        } else {
            binding.emptyView.hide()
        }
        val count = shown.count { it.row != null && it.key !in unticked }
        binding.fab.text = activity?.getString(R.string.locg_save, count)
        binding.fab.isVisible = count > 0 && (store.markRead || store.markOwned)
        updateMenu()
    }

    private fun describe(
        section: LocgSection,
        entries: List<LocgEntry>,
    ): String {
        val context = activity ?: return ""
        if (section != LocgSection.WAITING) return ""
        val hasMetron = store.metronToken.isNotEmpty() && !store.isMetronRefused
        val hours = entries.distinctBy { it.comic }.size * REQUESTS_PER_COMIC / REQUESTS_PER_HOUR
        val continuesAt = store.continuesAt
        return listOfNotNull(
            when {
                lookupState == WorkInfo.State.RUNNING -> context.getString(R.string.locg_waiting_running)
                isLookingUp && continuesAt > System.currentTimeMillis() -> {
                    val time =
                        android.text.format.DateFormat
                            .getTimeFormat(context)
                            .format(Date(continuesAt))
                    context.getString(R.string.locg_waiting_until, time)
                }
                isLookingUp -> context.getString(R.string.locg_waiting_connection)
                store.problem.isNotEmpty() -> context.getString(R.string.locg_waiting_problem, store.problem)
                else -> context.getString(R.string.locg_waiting_stopped)
            },
            if (store.isMetronRefused) context.getString(R.string.metron_token_refused) else null,
            if (!hasMetron && hours > 0) context.getString(R.string.locg_waiting_hours, hours) else null,
        ).joinToString("\n")
    }

    override fun onMarksChanged(
        isRead: Boolean,
        isOwned: Boolean,
    ) {
        store.markRead = isRead
        store.markOwned = isOwned
        show()
    }

    override fun onExpand(id: String) {
        if (!expanded.remove(id)) expanded += id
        show()
    }

    override fun onTick(
        keys: Set<String>,
        isTicked: Boolean,
    ) {
        store.unticked = if (isTicked) store.unticked - keys else store.unticked + keys
        show()
        // A checkbox changes itself when it is tapped, even if its line stays the same
        adapter?.notifyDataSetChanged()
    }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        inflater.inflate(R.menu.locg_preview, menu)
        this.menu = menu
        updateMenu()
    }

    private fun updateMenu() {
        val menu = menu ?: return
        menu.findItem(R.id.action_show_exported)?.apply {
            isVisible = ::store.isInitialized && store.exported.isNotEmpty()
            isChecked = isExportedShown
        }
        val hasReady = entries != null && getShownEntries().any { it.row != null }
        menu.findItem(R.id.action_tick_all)?.isVisible = hasReady
        menu.findItem(R.id.action_untick_all)?.isVisible = hasReady
        val isWaiting = entries != null && getShownEntries().any { it.isWaiting }
        menu.findItem(R.id.action_look_up)?.isVisible = isWaiting && !isLookingUp
        menu.findItem(R.id.action_stop)?.isVisible = isLookingUp
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val context = activity ?: return false
        when (item.itemId) {
            R.id.action_show_exported -> {
                val hadWaiting = getShownEntries().any { it.isWaiting }
                isExportedShown = !isExportedShown
                show()
                if (isExportedShown && !hadWaiting && getShownEntries().any { it.isWaiting }) {
                    LocgLookupJob.start(context, isRestart = true, isWithExported = true)
                }
            }
            R.id.action_tick_all, R.id.action_untick_all -> {
                val keys = getShownEntries().filter { it.row != null }.mapTo(HashSet()) { it.key }
                onTick(keys, isTicked = item.itemId == R.id.action_tick_all)
            }
            R.id.action_look_up -> LocgLookupJob.start(context, isRestart = true, isWithExported = isExportedShown)
            R.id.action_stop -> LocgLookupJob.stop(context)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun chooseFile() {
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .putExtra(Intent.EXTRA_TITLE, "locg-import-${LocalDate.now()}.xlsx")
        try {
            startActivityForResult(intent, CODE_SAVE)
        } catch (e: ActivityNotFoundException) {
            activity?.toast(R.string.file_picker_error)
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        val uri = data?.data ?: return
        val context = activity?.applicationContext ?: return
        if (requestCode == CODE_SAVE && resultCode == Activity.RESULT_OK) launchIO { save(context, uri) }
    }

    private suspend fun save(
        context: Context,
        uri: Uri,
    ) {
        val store = LocgStore(context)
        val result =
            runCatching {
                // Android may have closed the app while the file was being chosen
                if (entries == null) entries = LocgPlan(context).load()
                val exported = if (isExportedShown) emptySet() else store.exported
                val unticked = store.unticked
                val rows = LinkedHashMap<String, LocgRow>()
                entries.orEmpty().filter { it.key !in exported && it.key !in unticked }.forEach { entry ->
                    entry.row?.let { rows[entry.key] = it.copy(isRead = store.markRead, inCollection = store.markOwned) }
                }
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Can't write the file")
                output.use { LocgFile.write(rows.values.toList(), it) }
                store.exported += rows.keys
                rows.size to entries.orEmpty().count { it.isWaiting && it.key !in exported }
            }
        // Android made the file already, when the user chose its place
        if (result.isFailure) runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        withUIContext {
            result.onFailure {
                Timber.e(it)
                context.toast(it.message)
            }
            result.onSuccess { (count, waiting) ->
                isExportedShown = false
                val left = if (waiting > 0) context.getString(R.string.locg_saved_waiting, waiting) + "\n\n" else ""
                activity
                    ?.materialAlertDialog()
                    ?.setTitle(context.resources.getString(R.string.locg_saved, count))
                    ?.setMessage(left + context.getString(R.string.locg_saved_info))
                    ?.setPositiveButton(android.R.string.ok, null)
                    ?.show()
            }
            if (isAttached) show()
        }
    }

    private companion object {
        const val CODE_SAVE = 508
        const val FAB_SPACE_DP = 88
        const val REFRESH_MS = 1500L

        /** The Grand Comics Database, without an account */
        const val REQUESTS_PER_HOUR = 30
        const val REQUESTS_PER_COMIC = 2
    }
}
