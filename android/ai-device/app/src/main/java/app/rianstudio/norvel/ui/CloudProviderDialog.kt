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
            Text(if (switching) "管理与切换云端模型" else "选择供应商并验证 API Key")
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (configuredList.isNotEmpty()) {
                    Text(
                        "已保存 ${configuredList.size} 个供应商：${configuredList.joinToString("、") { it.label }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = RianTheme.colors.success,
                    )
                }
                Text("选择 AI 模型供应商", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (provider in ModelProvider.entries) {
                        val hasSaved = savedConfig.keys.containsKey(provider)
                        val isActive = provider == activeProvider
                        val chipText = when {
                            isActive -> "${provider.label} · 当前"
                            hasSaved -> "${provider.label} · 已保存"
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
                        "切换供应商或模型会完整保留当前唯一会话、全部共同经历与近期原话。请先验证 API Key，再选择要使用的具体模型。"
                    } else {
                        "填入 ${selectedProvider.label} 的 API Key 并点击验证，通过后即可选择可用模型。密钥将使用设备硬件 Keystore 加密保存；锁屏即暂停调用。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (savedKeyForSelected != null) {
                    Text(
                        if (savedConfig.verifiedModelsFor(selectedProvider).isEmpty()) {
                            "已保存 ${selectedProvider.label} 密钥，但尚未拉取模型列表；请点击下方「验证 API Key」获取可用模型。"
                        } else {
                            "已在本机加密保存 ${selectedProvider.label} 密钥；可直接点「切换模型」或重新验证更新模型列表，也可输入新密钥覆盖。"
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
                                    verifyError = "验证 ${targetProvider.label} API Key 失败，请检查网络与密钥。"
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
                                verifying -> "正在验证…"
                                isCurrentKeyVerified -> "重新验证"
                                else -> "验证 API Key"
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
                        ) { Text("清除密钥") }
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
                Text(if (switching) "启用所选模型并继续对话" else "允许回复和压缩")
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
            ) { Text("取消") }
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
            "请先验证 API Key，验证通过后即可选择 ${provider.label} 的可用模型。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Text(
        "验证通过，共 ${options.size} 个可用模型 · 当前已选：$selectedModelId",
        style = MaterialTheme.typography.bodySmall,
        color = RianTheme.colors.success,
    )
    if (options.size > 6) {
        OutlinedTextField(
            state = searchInput,
            label = { Text("搜索模型编号") },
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
                    "没有匹配的模型。",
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
                                    if (option.supportsImages) add("支持图片")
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
                                    "已选",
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
