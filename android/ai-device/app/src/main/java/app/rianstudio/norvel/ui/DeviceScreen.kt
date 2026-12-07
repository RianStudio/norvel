package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import kotlinx.coroutines.delay
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.DeviceSnapshot
import app.rianstudio.norvel.storage.MAX_MEMORY_BYTES
import app.rianstudio.norvel.storage.StoreIssue
import app.rianstudio.norvel.design.R as DesignR

internal sealed interface Screen {
    data object Loading : Screen
    data object Setup : Screen
    data class Ready(val snapshot: DeviceSnapshot, val saved: Boolean = false, val invalid: Boolean = false) : Screen
    data class Error(val issue: StoreIssue) : Screen
}

@Composable
internal fun DeviceScreen(
    screen: Screen,
    draft: TextFieldState,
    initialize: () -> Unit,
    retry: () -> Unit,
    save: () -> Unit,
    manageMemories: () -> Unit,
    openBackup: () -> Unit,
    pairing: @Composable (String) -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val titleHeight = (56 * LocalDensity.current.fontScale.coerceIn(1f, 2f)).dp

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.device_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                },
                expandedHeight = titleHeight,
                colors = RianDefaults.topAppBarColors(),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val margin = if (maxWidth < 600.dp) RianMargin else 24.dp
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = margin)
                    .padding(top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (screen) {
                    Screen.Loading -> LoadingContent()
                    Screen.Setup -> {
                        Text(stringResource(R.string.initialize_description))
                        PrimaryAction(stringResource(R.string.initialize), initialize)
                    }
                    is Screen.Error -> StorageError(screen.issue, retry)
                    is Screen.Ready -> {
                        ReadyContent(screen, draft, save)
                        OutlinedButton(
                            onClick = manageMemories,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            colors = RianDefaults.outlinedButtonColors(),
                        ) {
                            Text(stringResource(R.string.manage_memories))
                        }
                        pairing(screen.snapshot.identity.deviceId)
                    }
                }
                if (screen != Screen.Loading) {
                    OutlinedButton(
                        onClick = openBackup,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = RianDefaults.outlinedButtonColors(),
                    ) {
                        Text(stringResource(R.string.backup_entry))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingContent() {
    var showProgress by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1_000)
        showProgress = true
    }
    if (showProgress) {
        Text(stringResource(R.string.working), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        LinearWavyProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

@Composable
internal fun StorageError(issue: StoreIssue, retry: () -> Unit) {
    StatusMessage(DesignR.drawable.ic_rs_error, stringResource(issue.messageResource()), MaterialTheme.colorScheme.error)
    OutlinedButton(
        onClick = retry,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        colors = RianDefaults.outlinedButtonColors(),
    ) {
        Text(stringResource(R.string.retry))
    }
}

internal fun StoreIssue.messageResource(): Int = when (this) {
    StoreIssue.LOCKED -> R.string.storage_locked
    StoreIssue.KEY_UNAVAILABLE -> R.string.keys_unavailable
    StoreIssue.STORAGE_UNAVAILABLE -> R.string.storage_unavailable
    StoreIssue.INVALID_TEXT -> R.string.memory_invalid
}

@Composable
private fun ReadyContent(screen: Screen.Ready, draft: TextFieldState, save: () -> Unit) {
    OutlinedTextField(
        state = draft,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.memory_label)) },
        isError = screen.invalid,
        supportingText = if (screen.invalid) {
            {
                StatusMessage(
                    DesignR.drawable.ic_rs_error,
                    stringResource(R.string.memory_invalid),
                    MaterialTheme.colorScheme.error,
                )
            }
        } else {
            null
        },
        inputTransformation = InputTransformation {
            if (length > MAX_MEMORY_BYTES) revertAllChanges()
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
        shape = MaterialTheme.shapes.medium,
        colors = RianDefaults.textFieldColors(),
    )

    PrimaryAction(stringResource(R.string.save_memory), save, enabled = draft.text.isNotBlank())
    if (screen.saved) {
        StatusMessage(DesignR.drawable.ic_rs_success, stringResource(R.string.memory_saved), RianTheme.colors.success)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.latest_memory),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        val latest = screen.snapshot.latest
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (latest == null) {
                    Text(stringResource(R.string.no_memory), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    SelectionContainer {
                        Text(latest.content, style = MaterialTheme.typography.bodyLarge)
                    }
                    MachineValue(stringResource(R.string.memory_id), latest.memoryId)
                    MachineValue(stringResource(R.string.memory_revision), latest.revision.toString())
                }
            }
        }
    }
    MachineValue(stringResource(R.string.device_id), screen.snapshot.identity.deviceId)
}

@Composable
private fun MachineValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(value, style = RianType.mono)
        }
    }
}

@Composable
private fun StatusMessage(icon: Int, message: String, color: Color) {
    Row(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp), tint = color)
        Text(message, color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PrimaryAction(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(label)
    }
}
