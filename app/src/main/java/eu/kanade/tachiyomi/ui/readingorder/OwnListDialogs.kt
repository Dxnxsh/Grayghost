package eu.kanade.tachiyomi.ui.readingorder

import android.app.Activity
import android.content.DialogInterface
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.core.widget.doAfterTextChanged
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.readingorder.OwnList
import eu.kanade.tachiyomi.databinding.ReadingOrderNameBinding
import eu.kanade.tachiyomi.util.system.materialAlertDialog

/** Asks for the name of a list */
internal fun askForName(
    activity: Activity,
    @StringRes title: Int,
    name: String = "",
    onName: (String) -> Unit,
) {
    val binding = ReadingOrderNameBinding.inflate(activity.layoutInflater)
    val dialog =
        activity
            .materialAlertDialog()
            .setTitle(title)
            .setView(binding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                onName(
                    binding.name.text
                        .toString()
                        .trim(),
                )
            }.setNegativeButton(android.R.string.cancel, null)
            .create()

    fun update() {
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = !binding.name.text.isNullOrBlank()
    }
    binding.name.setText(name)
    binding.name.setSelection(binding.name.length())
    binding.name.doAfterTextChanged { update() }
    dialog.setOnShowListener {
        update()
        binding.name.requestFocus()
    }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    dialog.show()
}

/** Asks which of the user's own lists something goes to, one of which can be made for it */
internal fun chooseList(
    activity: Activity,
    store: OrderStore,
    onChosen: (String) -> Unit,
) {
    fun create() =
        askForName(activity, R.string.order_create) { name ->
            val order = OwnList.create(name)
            store.add(order)
            onChosen(order.id)
        }

    val lists = store.getAll().filter { it.isOwn }
    if (lists.isEmpty()) return create()
    val names = lists.map { it.name } + activity.getString(R.string.order_new)
    activity
        .materialAlertDialog()
        .setTitle(R.string.order_add_to)
        .setItems(names.toTypedArray()) { _, index -> lists.getOrNull(index)?.let { onChosen(it.id) } ?: create() }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
