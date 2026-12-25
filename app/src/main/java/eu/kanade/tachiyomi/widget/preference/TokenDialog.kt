package eu.kanade.tachiyomi.widget.preference

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.annotation.StringRes
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.openInBrowser

/** Asks for an API token, which the user can get at [url]. */
fun Activity.showTokenDialog(
    @StringRes title: Int,
    @StringRes message: Int,
    url: String,
    onToken: (String) -> Unit,
) {
    val input =
        EditText(this).apply {
            setHint(R.string.token)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
    val frame =
        FrameLayout(this).apply {
            setPadding(24.dpToPx, 8.dpToPx, 24.dpToPx, 0)
            addView(input)
        }
    materialAlertDialog()
        .setTitle(title)
        .setMessage(message)
        .setView(frame)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val token = input.text.filterNot(Char::isWhitespace).toString()
            if (token.isNotEmpty()) onToken(token)
        }.setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.get_token) { _, _ -> openInBrowser(url) }
        .show()
}
