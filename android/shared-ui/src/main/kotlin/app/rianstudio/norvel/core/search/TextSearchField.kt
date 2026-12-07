package app.rianstudio.norvel.core.search

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction

@Composable
internal fun TextSearchField(
    draft: TextFieldState, query: String, enabled: Boolean, label: String, actionLabel: String, applyQuery: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    val term = draft.text.toString().trim()
    val valid = '\u0000' !in term && Charsets.UTF_8.newEncoder().canEncode(term) && term.encodeToByteArray().size <= 256
    val canSearch = enabled && term.isNotEmpty() && valid && term != query
    val submit = {
        focus.clearFocus()
        applyQuery(term)
    }
    OutlinedTextField(state = draft, enabled = enabled, label = { Text(label) },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        onKeyboardAction = { if (canSearch) submit() },
        inputTransformation = InputTransformation { if (length > 256) revertAllChanges() },
        isError = !valid,
        supportingText = if (valid) null else { { Text("Enter valid text up to 256 UTF-8 bytes") } })
    Row {
        TextButton(enabled = canSearch, onClick = submit) {
            Text(actionLabel)
        }
        if (query.isNotEmpty()) TextButton(enabled = enabled, onClick = {
            focus.clearFocus()
            draft.clearText()
            applyQuery("")
        }) { Text("Clear Search") }
    }
}
