package app.rianstudio.norvel.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.R
import app.rianstudio.norvel.chat.ChatFailure
import app.rianstudio.norvel.chat.ModelProvider
import app.rianstudio.norvel.chat.RemoteModelOption
import app.rianstudio.norvel.chat.SavedCloudConfig
import app.rianstudio.norvel.chat.verifyProviderKeyAndFetchModels
import app.rianstudio.norvel.chat.validKey
import app.rianstudio.norvel.chat.validModelId

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudProviderConfigDialog(
    savedConfig: SavedCloudConfig,
    activeProvider: ModelProvider?,
    activeModelId: String?,
    onDismiss: () -> Unit,
    onProviderVerified: (
        provider: ModelProvider,
        apiKey: String,
        models: List<String>,
        selectedModel: String,
    ) -> Unit,
    onClearSavedKey: (ModelProvider) -> Unit,
    onConfirmActivate: (provider: ModelProvider, apiKey: String, modelId: String) -> Unit,
) {
    val switching = activeProvider != null
    val initialProvider = remember {
        when {
            activeProvider != null -> {
                val othersConfigured = savedConfig.keys.keys.filter { it != activeProvider }
                if (othersConfigured.isNotEmpty()) othersConfigured.first()
                else if (activeProvider == ModelProvider.DEEPSEEK) ModelProvider.GOOGLE_AI_STUDIO
                else ModelProvider.DEEPSEEK
            }
            savedConfig.activeProvider != null -> savedConfig.activeProvider
            savedConfig.keys.isNotEmpty() -> savedConfig.keys.keys.first()
            else -> ModelProvider.DEEPSEEK
        }
    }

    var selectedProvider by remember { mutableStateOf(initialProvider) }
    val keyInput = remember { TextFieldState() }
    val searchInput = remember { TextFieldState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var verifying by remember { mutableStateOf(false) }
    var verifyError by remember { mutableStateOf("") }
    var verifyJob by remember { mutableStateOf<Job?>(null) }

    var verifiedKey by remember { mutableStateOf<String?>(null) }
    var verifiedOptions by remember { mutableStateOf<List<RemoteModelOption>>(emptyList()) }
    var selectedModelId by remember { mutableStateOf(initialProvider.defaultModelId) }

    fun loadProviderSnapshot(provider: ModelProvider, config: SavedCloudConfig) {
        val savedKey = config.keys[provider]
        val savedModels = config.verifiedModelsFor(provider)
        if (savedKey != null && savedModels.isNotEmpty()) {
            verifiedKey = savedKey
            verifiedOptions = savedModels.map { id ->
                RemoteModelOption(id = id, supportsImages = provider.supportsImagesFor(id))
            }
            val preferred = if (provider == activeProvider && !activeModelId.isNullOrBlank()) {
                activeModelId
            } else {
                config.selectedModelFor(provider)
            }
            selectedModelId = preferred.takeIf { it in savedModels } ?: savedModels.first()
        } else {
            verifiedKey = null
            verifiedOptions = emptyList()
            selectedModelId = provider.defaultModelId
        }
    }

    LaunchedEffect(Unit) {
        loadProviderSnapshot(initialProvider, savedConfig)
    }

    DisposableEffect(Unit) {
        onDispose {
            verifyJob?.cancel()
            keyInput.clearText()
            searchInput.clearText()
        }
    }

    val savedKeyForSelected = savedConfig.keys[selectedProvider]
    val typedKey = keyInput.text.toString().trim()
    val effectiveKey = typedKey.ifEmpty { savedKeyForSelected.orEmpty() }
    val isCurrentKeyVerified = effectiveKey.isNotEmpty() &&
        effectiveKey == verifiedKey &&
        verifiedOptions.isNotEmpty() &&
        validModelId(selectedModelId) &&
        verifiedOptions.any { it.id == selectedModelId }

    val configuredList = ModelProvider.entries.filter { savedConfig.keys.containsKey(it) }

    AlertDialog(
        onDismissRequest = {
            verifyJob?.cancel()
            keyInput.clearText()
            onDismiss()
        },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = {
            Text(if (switching) "Manage & Switch Cloud Models" else "Choose Provider & Verify API Key")
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (configuredList.isNotEmpty()) {
                    Text(
                        "Saved ${configuredList.size} provider${if (configuredList.size == 1) "" else "s"}: ${configuredList.joinToString(", ") { it.label }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = RianTheme.colors.success,
                    )
                }
                Text("Select AI Model Provider", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (provider in ModelProvider.entries) {
                        val hasSaved = savedConfig.keys.containsKey(provider)
                        val isActive = provider == activeProvider
                        val chipText = when {
                            isActive -> "${provider.label} · Active"
                            hasSaved -> "${provider.label} · Saved"
                            else -> provider.label
                        }
                        FilterChip(
                            selected = provider == selectedProvider,
                            onClick = {
                                if (provider != selectedProvider) {
                                    verifyJob?.cancel()
                                    verifyJob = null
                                    verifying = false
                                    verifyError = ""
                                    keyInput.clearText()
                                    searchInput.clearText()
                                    selectedProvider = provider
                                    loadProviderSnapshot(provider, savedConfig)
                                }
                            },
                            label = { Text(chipText) },
                        )
                    }
                }
                Text(
                    if (switching) {
                        "Switching providers or models keeps your continuous conversation, Shared Memory, and recent turns intact. Verify your API key, then choose a model."
                    } else {
                        "Enter your ${selectedProvider.label} API key and verify it to choose a model. Keys are encrypted with Android hardware Keystore and paused when the screen locks."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (savedKeyForSelected != null) {
                    Text(
                        if (savedConfig.verifiedModelsFor(selectedProvider).isEmpty()) {
                            "A ${selectedProvider.label} key is saved, but models haven't been fetched yet. Tap \"Verify API Key\" below."
                        } else {
                            "A ${selectedProvider.label} key is saved locally. Tap \"Switch Model\" or re-verify to refresh models, or enter a new key to overwrite."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ProviderKeyField(keyInput, selectedProvider.keyLabel)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        enabled = !verifying && validKey(effectiveKey),
                        onClick = {
                            val targetProvider = selectedProvider
                            val targetKey = effectiveKey
                            verifyJob?.cancel()
                            verifying = true
                            verifyError = ""
                            verifyJob = scope.launch {
                                try {
                                    val fetched = withContext(Dispatchers.IO) {
                                        verifyProviderKeyAndFetchModels(targetProvider, targetKey)
                                    }
                                    val ids = fetched.map { it.id }
                                    val previousPreferred = savedConfig.selectedModels[targetProvider]
                                    val chosen = previousPreferred?.takeIf { it in ids }
                                        ?: targetProvider.defaultModelId.takeIf { it in ids }
                                        ?: ids.first()
                                    verifiedKey = targetKey
                                    verifiedOptions = fetched
                                    selectedModelId = chosen
                                    keyInput.clearText()
                                    onProviderVerified(targetProvider, targetKey, ids, chosen)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: ChatFailure) {
                                    verifyError = chatIssueMessage(resources, targetProvider, failure.issue) +
                                        failure.retryAfterSeconds?.let {
                                            " " + resources.getString(R.string.chat_retry_after, it)
                                        }.orEmpty()
                                } catch (_: Exception) {
                                    verifyError = "Failed to verify ${targetProvider.label} API key. Check your network and key."
                                } finally {
                                    verifying = false
                                }
                            }
                        },
                        colors = RianDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            when {
                                verifying -> "Verifying…"
                                isCurrentKeyVerified -> "Re-verify"
                                else -> "Verify API Key"
                            },
                        )
                    }
                    if (savedKeyForSelected != null) {
                        TextButton(
                            enabled = !verifying,
                            onClick = {
                                val target = selectedProvider
                                verifyJob?.cancel()
                                verifying = false
                                verifyError = ""
                                keyInput.clearText()
                                searchInput.clearText()
                                verifiedKey = null
                                verifiedOptions = emptyList()
                                selectedModelId = target.defaultModelId
                                onClearSavedKey(target)
                            },
                            colors = RianDefaults.textButtonColors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Clear Key") }
                    }
                }
                if (verifyError.isNotEmpty()) {
                    Text(
                        verifyError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                VerifiedModelListSection(
                    provider = selectedProvider,
                    verified = isCurrentKeyVerified,
                    options = verifiedOptions,
                    selectedModelId = selectedModelId,
                    searchInput = searchInput,
                    onSelectModel = { selectedModelId = it },
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !verifying && isCurrentKeyVerified,
                onClick = {
                    val provider = selectedProvider
                    val key = effectiveKey
                    val chosen = selectedModelId
                    keyInput.clearText()
                    searchInput.clearText()
                    onConfirmActivate(provider, key, chosen)
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (switching) "Use Selected Model" else "Enable Replies & Compression")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    verifyJob?.cancel()
                    keyInput.clearText()
                    onDismiss()
                },
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Cancel") }
        },
    )
}

@Composable
internal fun VerifiedModelListSection(
    provider: ModelProvider,
    verified: Boolean,
    options: List<RemoteModelOption>,
    selectedModelId: String,
    searchInput: TextFieldState,
    onSelectModel: (String) -> Unit,
) {
    if (!verified) {
        Text(
            "Verify your API key first to select an available ${provider.label} model.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Text(
        "Verified · ${options.size} model${if (options.size == 1) "" else "s"} available · Selected: $selectedModelId",
        style = MaterialTheme.typography.bodySmall,
        color = RianTheme.colors.success,
    )
    if (options.size > 6) {
        OutlinedTextField(
            state = searchInput,
            label = { Text("Search model ID") },
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            colors = RianDefaults.textFieldColors(),
        )
    }
    val query = searchInput.text.toString().trim().lowercase()
    val filtered = remember(options, query) {
        if (query.isEmpty()) options
        else options.filter {
            it.id.lowercase().contains(query) ||
                (it.displayName?.lowercase()?.contains(query) == true)
        }
    }
    Surface(
        Modifier.fillMaxWidth().heightIn(max = 220.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (filtered.isEmpty()) {
                Text(
                    "No matching models.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            } else {
                for (option in filtered) {
                    val isSelected = option.id == selectedModelId
                    Surface(
                        Modifier.fillMaxWidth().clickable { onSelectModel(option.id) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    option.id,
                                    style = RianType.mono,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                val subtitle = buildList {
                                    val name = option.displayName?.takeIf { !it.equals(option.id, ignoreCase = true) }
                                    if (name != null) add(name)
                                    if (option.supportsImages) add("Supports images")
                                }.joinToString(" · ")
                                if (subtitle.isNotEmpty()) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (isSelected) {
                                Text(
                                    "Selected",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
