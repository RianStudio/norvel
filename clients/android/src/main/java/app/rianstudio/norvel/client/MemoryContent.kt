package app.rianstudio.norvel.client

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import com.rianstudio.designsystem.theme.rianSegmentShape
import java.text.DateFormat
import java.util.Date
import app.rianstudio.norvel.core.ui.NorvelStatusBanner

internal sealed interface MemoryScreen {
    sealed interface Read : MemoryScreen
    data object Loading : Read
    class Page(val page: MemoryPage) : Read
    class Detail(val record: MemoryRecord) : Read
    class Error(val message: Int) : Read
    data object Draft : MemoryScreen
    data object Unconfirmed : MemoryScreen
    class Committed(val receipt: MutationReceipt, val removed: Boolean) : MemoryScreen
}

@Composable
internal fun MemoryHeader(close: () -> Unit) {
    Text(stringResource(R.string.client_memories), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
    TextButton(onClick = close, colors = RianDefaults.textButtonColors(), modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.client_back_to_device))
    }
}

@Composable
internal fun MemoryContent(
    screen: MemoryScreen.Read,
    laterPage: Boolean,
    list: (String?) -> Unit,
    read: (String) -> Unit,
    backToList: () -> Unit,
    write: (() -> Unit)?,
    delete: ((String) -> Unit)?,
    filtered: Boolean = false,
) {
    when (screen) {
        MemoryScreen.Loading -> LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = RianDefaults.progress,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        is MemoryScreen.Page -> MemoryListPane(screen.page, laterPage, list, read, write, filtered)
        is MemoryScreen.Detail -> MemoryDetailPane(screen.record, backToList, delete)
        is MemoryScreen.Error -> {
            NorvelStatusBanner(
                stringResource(screen.message),
                isError = true,
                actionLabel = stringResource(R.string.client_memory_back),
                onAction = backToList,
            )
        }
    }
}

@Composable
internal fun MemoryListPane(
    page: MemoryPage,
    laterPage: Boolean,
    list: (String?) -> Unit,
    read: (String) -> Unit,
    write: (() -> Unit)?,
    filtered: Boolean,
) {
    if (write != null) MemoryButton(R.string.client_mutation_new, write)
    if (page.records.isEmpty()) {
        NorvelStatusBanner(
            stringResource(if (filtered) R.string.client_memory_no_matches else R.string.client_memory_empty),
            isError = false,
        )
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            page.records.forEachIndexed { index, record ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = rianSegmentShape(index, page.records.size),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(record.content, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            MemorySource(record)
                            TextButton(
                                onClick = { read(record.id) },
                                colors = RianDefaults.textButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.client_memory_open)) }
                        }
                    }
                }
            }
        }
    }
    page.next?.let { cursor ->
        MemoryAction(R.string.client_memory_next) { list(cursor) }
    }
    MemoryAction(if (laterPage) R.string.client_memory_first else R.string.client_memory_refresh) { list(null) }
}

@Composable
internal fun MemoryDetailPane(
    record: MemoryRecord,
    backToList: () -> Unit,
    delete: ((String) -> Unit)?,
    showBackButton: Boolean = true,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SelectionContainer {
                Text(record.content, style = MaterialTheme.typography.bodyLarge)
            }
            MemorySource(record)
            val updated = remember(record.updatedAt) { DateFormat.getDateTimeInstance().format(Date(record.updatedAt)) }
            Text(
                stringResource(R.string.client_memory_updated, updated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.client_memory_id), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(record.id, style = RianType.mono) }
            Text(stringResource(R.string.client_memory_source_id), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(record.sourceId, style = RianType.mono) }
        }
    }
    if (delete != null) DeleteMemoryAction(record, delete)
    if (showBackButton) MemoryAction(R.string.client_memory_back, backToList)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoryDraft(draft: TextFieldState, save: (String) -> Unit, cancel: () -> Unit) {
    val body = validMemoryDraft(draft.text)
    OutlinedTextField(
        state = draft,
        label = { Text(stringResource(R.string.client_mutation_content)) },
        modifier = Modifier.fillMaxWidth(),
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
        inputTransformation = InputTransformation.maxLengthReject(MAX_MEMORY_BYTES),
        colors = RianDefaults.textFieldColors(),
        isError = draft.text.isNotBlank() && body == null,
        supportingText = { Text(stringResource(R.string.client_mutation_limit, MAX_MEMORY_BYTES)) },
    )
    Button(
        onClick = { body?.let(save) },
        enabled = body != null,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.client_mutation_save)) }
    MemoryAction(R.string.client_memory_back, cancel)
}

@Composable
internal fun MemoryReview(retry: (() -> Unit)?, confirm: (() -> Unit)?) {
    Text(stringResource(R.string.client_mutation_review), style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
        })
    if (retry != null) {
        Text(stringResource(R.string.client_mutation_retry_hint))
        MemoryButton(R.string.client_mutation_retry, retry)
    } else {
        Text(stringResource(R.string.client_mutation_review_hint))
        if (confirm != null) MemoryAction(R.string.client_mutation_review_done, confirm)
    }
}

@Composable
internal fun MemoryCommitted(shown: MemoryScreen.Committed, list: () -> Unit) {
    val status = when {
        shown.removed -> R.string.client_mutation_deleted
        shown.receipt.deleted -> R.string.client_mutation_already_deleted
        else -> R.string.client_mutation_saved
    }
    Text(stringResource(status, shown.receipt.revision), color = RianTheme.colors.success,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Text(stringResource(R.string.client_memory_id), style = MaterialTheme.typography.labelMedium)
    Text(shown.receipt.id, style = RianType.mono)
    MemoryAction(R.string.client_memory_back, list)
}

@Composable
private fun DeleteMemoryAction(record: MemoryRecord, delete: (String) -> Unit) {
    var confirming by remember(record.id) { mutableStateOf(false) }
    MemoryAction(R.string.client_mutation_delete) { confirming = true }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.client_mutation_delete_title)) },
            text = { Text(record.content, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            dismissButton = {
                TextButton(onClick = { confirming = false }, colors = RianDefaults.textButtonColors()) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        delete(record.id)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.client_mutation_delete)) }
            },
        )
    }
}

@Composable
private fun MemoryButton(label: Int, action: () -> Unit) {
    Button(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
private fun MemorySource(record: MemoryRecord) {
    val source = stringResource(if (record.source == "device") R.string.client_memory_device else R.string.client_memory_client)
    Text(stringResource(R.string.client_memory_source, source, record.revision), style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun MemoryAction(label: Int, action: () -> Unit) {
    OutlinedButton(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = RianDefaults.outlinedButtonColors()) {
        Text(stringResource(label))
    }
}
