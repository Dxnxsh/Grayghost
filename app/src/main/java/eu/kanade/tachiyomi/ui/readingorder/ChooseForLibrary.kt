package eu.kanade.tachiyomi.ui.readingorder

import android.app.Activity
import android.content.DialogInterface
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.materialAlertDialog

/**
 * Asks which comics of a list go to the library. A list can have dozens of series, and the user seldom wants
 * to follow them all. More can be added while it is open, without losing what is chosen.
 */
internal class ChooseForLibrary(
    activity: Activity,
    onFindRest: () -> Unit,
    onChosen: (List<Manga>) -> Unit,
    onClosed: () -> Unit,
) {
    private var comics = emptyList<Manga>()
    private val chosen = HashSet<Long?>()
    private val names =
        ArrayAdapter<String>(activity, com.google.android.material.R.layout.mtrl_alert_select_dialog_multichoice, android.R.id.text1)
    private val note: TextView = MaterialTextView(activity).apply { setPadding(24.dpToPx, 12.dpToPx, 24.dpToPx, 12.dpToPx) }

    private val bar = LinearProgressIndicator(activity).apply { isIndeterminate = true }

    private val dialog =
        activity
            .materialAlertDialog()
            .setTitle(R.string.order_library_choose)
            .setAdapter(names, null)
            .setPositiveButton(R.string.add) { _, _ -> onChosen(comics.filter { it.id in chosen }) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.order_find_rest, null)
            .setOnDismissListener { onClosed() }
            .create()

    init {
        dialog.show()
        // Otherwise it would close
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { onFindRest() }
        dialog.listView.apply {
            choiceMode = AbsListView.CHOICE_MODE_MULTIPLE
            addFooterView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(note)
                    bar.isVisible = false
                    addView(bar)
                    bar.updateLayoutParams<LinearLayout.LayoutParams> { setMargins(24.dpToPx, 0, 24.dpToPx, 12.dpToPx) }
                },
                null,
                false,
            )
            setOnItemClickListener { _, _, position, _ ->
                val id = comics.getOrNull(position)?.id ?: return@setOnItemClickListener
                if (!chosen.add(id)) chosen.remove(id)
                update()
            }
        }
    }

    /**
     * @param comics that were found and aren't in the library yet
     * @param isMoving whether something is being looked up right now
     * @param text about the ones that are not found yet
     */
    fun show(
        comics: List<Manga>,
        text: String?,
        isMoving: Boolean,
        canFindRest: Boolean,
    ) {
        if (comics.map { it.id } != this.comics.map { it.id }) {
            names.setNotifyOnChange(false)
            names.clear()
            names.addAll(comics.map { it.title })
            names.notifyDataSetChanged()
        }
        this.comics = comics
        note.text = text
        note.isVisible = text != null
        bar.isVisible = isMoving
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isVisible = canFindRest
        update()
    }

    private fun update() {
        comics.forEachIndexed { index, comic -> dialog.listView.setItemChecked(index, comic.id in chosen) }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = comics.any { it.id in chosen }
    }

    fun close() = dialog.dismiss()
}
