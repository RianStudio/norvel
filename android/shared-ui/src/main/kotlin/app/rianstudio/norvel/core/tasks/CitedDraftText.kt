package app.rianstudio.norvel.core.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException

internal data class CitedNote(val id: String, val revision: Long, val content: String?)

@Composable
internal fun CitedDraftText(
    draftId: String, text: String, sourceCount: Int,
    readSources: suspend () -> List<CitedNote>?, refresh: () -> Unit,
) {
    var selected by remember(draftId, text) { mutableStateOf<DraftCitation?>(null) }
    val spans = remember(text, sourceCount) { draftCitations(text, sourceCount) }
    val color = MaterialTheme.colorScheme.primary
    val annotated = remember(draftId, text, spans, color) {
        buildAnnotatedString {
            append(text)
            val style = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
            for (span in spans) {
                addLink(LinkAnnotation.Clickable("citation-" + span.start, style) { selected = span }, span.start, span.end)
            }
        }
    }
    Text(annotated)
    val citation = selected ?: return
    var attempt by remember(citation) { mutableIntStateOf(0) }
    var notes by remember(citation, attempt) { mutableStateOf<List<CitedNote>?>(null) }
    var failed by remember(citation, attempt) { mutableStateOf(false) }
    var stale by remember(citation, attempt) { mutableStateOf(false) }
    LaunchedEffect(draftId, citation, attempt) {
        try {
            val current = readSources()
            if (current == null || current.size != sourceCount) stale = true
            else {
                val cited = citation.numbers.map { current[it - 1] }
                if (cited.any { it.content == null }) stale = true else notes = cited
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    AlertDialog(
        onDismissRequest = { selected = null },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Cited Notes") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    stale -> Text("The draft or sources have changed. Please refresh the task.")
                    failed -> Text("Could not verify cited sources on the device.")
                    notes == null -> Text("Verifying sources…")
                    else -> notes?.forEachIndexed { index, note ->
                        Text("Source [${citation.numbers[index]}] · v${note.revision}", style = MaterialTheme.typography.titleSmall)
                        Text(note.id, style = MaterialTheme.typography.bodySmall)
                        Text(checkNotNull(note.content))
                    }
                }
            }
        },
        confirmButton = {
            if (stale) TextButton(onClick = { selected = null; refresh() }) { Text("Refresh Task") }
            else if (failed) TextButton(onClick = { attempt++ }) { Text("Retry") }
        },
        dismissButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
    )
}
