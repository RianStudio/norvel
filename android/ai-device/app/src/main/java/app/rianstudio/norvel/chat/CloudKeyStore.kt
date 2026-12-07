package app.rianstudio.norvel.chat

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.Strictness
import java.io.File
import app.rianstudio.norvel.core.account.KeystoreAesGcm

internal data class SavedCloudConfig(
    val activeProvider: ModelProvider? = null,
    val autoEnable: Boolean = false,
    val keys: Map<ModelProvider, String> = emptyMap(),
    val selectedModels: Map<ModelProvider, String> = emptyMap(),
    val verifiedModels: Map<ModelProvider, List<String>> = emptyMap(),
) {
    fun selectedModelFor(provider: ModelProvider): String =
        selectedModels[provider]?.takeIf(::validModelId) ?: provider.defaultModelId

    fun verifiedModelsFor(provider: ModelProvider): List<String> =
        verifiedModels[provider].orEmpty()

    val activeModelId: String?
        get() = activeProvider?.let(::selectedModelFor)
}

private val cloudKeyGson = GsonBuilder().setStrictness(Strictness.STRICT).create()

private data class StoredCloudConfig(
    val version: Int = 2,
    val activeProvider: String? = null,
    val autoEnable: Boolean = false,
    val keys: Map<String, String>? = null,
    val selectedModels: Map<String, String>? = null,
    val verifiedModels: Map<String, List<String>>? = null,
)

internal fun encodeSavedCloudConfig(config: SavedCloudConfig): ByteArray {
    val cleanKeys = buildMap {
        for ((provider, rawKey) in config.keys) {
            val trimmed = rawKey.trim()
            if (validKey(trimmed)) put(provider.name, trimmed)
        }
    }
    val cleanSelected = buildMap {
        for ((provider, rawModel) in config.selectedModels) {
            if (!cleanKeys.containsKey(provider.name)) continue
            val trimmed = rawModel.trim()
            if (validModelId(trimmed)) put(provider.name, trimmed)
        }
    }
    val cleanVerified = buildMap {
        for ((provider, models) in config.verifiedModels) {
            if (!cleanKeys.containsKey(provider.name)) continue
            val validList = models.asSequence()
                .map { it.trim() }
                .filter(::validModelId)
                .distinct()
                .take(MAX_VERIFIED_MODELS)
                .toList()
            if (validList.isNotEmpty()) put(provider.name, validList)
        }
    }
    val payload = StoredCloudConfig(
        version = 2,
        activeProvider = config.activeProvider?.name,
        autoEnable = config.autoEnable,
        keys = cleanKeys,
        selectedModels = cleanSelected,
        verifiedModels = cleanVerified,
    )
    return cloudKeyGson.toJson(payload).toByteArray(Charsets.UTF_8)
}

internal fun decodeSavedCloudConfig(bytes: ByteArray): SavedCloudConfig {
    val parsed = runCatching {
        cloudKeyGson.fromJson(bytes.toString(Charsets.UTF_8), StoredCloudConfig::class.java)
    }.getOrNull() ?: return SavedCloudConfig()
    if (parsed.version != 1 && parsed.version != 2) return SavedCloudConfig()
    val validKeys = buildMap {
        for ((name, rawKey) in parsed.keys.orEmpty()) {
            val provider = runCatching { ModelProvider.valueOf(name) }.getOrNull() ?: continue
            val trimmed = rawKey.trim()
            if (validKey(trimmed)) put(provider, trimmed)
        }
    }
    val validSelected = buildMap {
        for ((name, rawModel) in parsed.selectedModels.orEmpty()) {
            val provider = runCatching { ModelProvider.valueOf(name) }.getOrNull() ?: continue
            if (!validKeys.containsKey(provider)) continue
            val trimmed = rawModel.trim()
            if (validModelId(trimmed)) put(provider, trimmed)
        }
    }
    val validVerified = buildMap {
        for ((name, models) in parsed.verifiedModels.orEmpty()) {
            val provider = runCatching { ModelProvider.valueOf(name) }.getOrNull() ?: continue
            if (!validKeys.containsKey(provider)) continue
            val cleanList = models.asSequence()
                .mapNotNull { it?.trim() }
                .filter(::validModelId)
                .distinct()
                .take(MAX_VERIFIED_MODELS)
                .toList()
            if (cleanList.isNotEmpty()) put(provider, cleanList)
        }
    }
    val active = parsed.activeProvider?.let { name ->
        runCatching { ModelProvider.valueOf(name) }.getOrNull()
    }
    val autoEnable = parsed.autoEnable && active != null && validKeys.containsKey(active)
    return SavedCloudConfig(
        activeProvider = active,
        autoEnable = autoEnable,
        keys = validKeys,
        selectedModels = validSelected,
        verifiedModels = validVerified,
    )
}

internal object CloudKeyStore {
    private const val KEY_ALIAS = "norvel.cloud.keys.v1"
    private const val FILE_NAME = "norvel_cloud_keys.enc"

    private fun file(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    @Synchronized
    fun load(context: Context): SavedCloudConfig {
        val plain = runCatching { KeystoreAesGcm.readEncrypted(file(context), KEY_ALIAS) }.getOrNull()
            ?: return SavedCloudConfig()
        return try {
            decodeSavedCloudConfig(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun persist(context: Context, config: SavedCloudConfig): SavedCloudConfig {
        val plain = encodeSavedCloudConfig(config)
        return try {
            runCatching {
                if (config.keys.isEmpty()) {
                    KeystoreAesGcm.delete(file(context))
                } else {
                    KeystoreAesGcm.writeEncrypted(file(context), KEY_ALIAS, plain)
                }
            }
            config
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun saveVerifiedProvider(
        context: Context,
        provider: ModelProvider,
        apiKey: String,
        models: List<String>,
        selectedModel: String,
        activate: Boolean = false,
        autoEnable: Boolean = false,
    ): SavedCloudConfig {
        val trimmed = apiKey.trim()
        require(validKey(trimmed))
        val cleanModels = models.asSequence()
            .map { it.trim() }
            .filter(::validModelId)
            .distinct()
            .take(MAX_VERIFIED_MODELS)
            .toList()
        val chosenModel = selectedModel.trim().takeIf { validModelId(it) && (cleanModels.isEmpty() || it in cleanModels) }
            ?: cleanModels.firstOrNull()
            ?: provider.defaultModelId
        val current = load(context)
        val nextActive = if (activate) provider else current.activeProvider
        val nextAuto = if (activate) autoEnable else current.autoEnable && nextActive != null
        val updated = current.copy(
            activeProvider = nextActive,
            autoEnable = nextAuto,
            keys = current.keys + (provider to trimmed),
            selectedModels = current.selectedModels + (provider to chosenModel),
            verifiedModels = if (cleanModels.isNotEmpty()) {
                current.verifiedModels + (provider to cleanModels)
            } else {
                current.verifiedModels - provider
            },
        )
        return persist(context, updated)
    }

    @Synchronized
    fun saveKey(
        context: Context,
        provider: ModelProvider,
        apiKey: String,
        autoEnable: Boolean = true,
        modelId: String? = null,
    ): SavedCloudConfig {
        val trimmed = apiKey.trim()
        require(validKey(trimmed))
        val current = load(context)
        val chosen = modelId?.trim()?.takeIf(::validModelId)
            ?: current.selectedModels[provider]?.takeIf(::validModelId)
        val updatedSelected = if (chosen != null) {
            current.selectedModels + (provider to chosen)
        } else {
            current.selectedModels
        }
        val keyChanged = current.keys[provider] != trimmed
        val updatedVerified = if (keyChanged) current.verifiedModels - provider else current.verifiedModels
        val updated = current.copy(
            activeProvider = provider,
            autoEnable = autoEnable,
            keys = current.keys + (provider to trimmed),
            selectedModels = updatedSelected,
            verifiedModels = updatedVerified,
        )
        return persist(context, updated)
    }

    @Synchronized
    fun setAutoEnable(context: Context, enabled: Boolean): SavedCloudConfig {
        val current = load(context)
        val validAuto = enabled && current.activeProvider != null && current.keys.containsKey(current.activeProvider)
        return persist(context, current.copy(autoEnable = validAuto))
    }

    @Synchronized
    fun clearKey(context: Context, provider: ModelProvider): SavedCloudConfig {
        val current = load(context)
        val remaining = current.keys - provider
        val nextActive = if (current.activeProvider == provider) null else current.activeProvider
        val nextAuto = current.autoEnable && nextActive != null && remaining.containsKey(nextActive)
        return persist(
            context,
            current.copy(
                activeProvider = nextActive,
                autoEnable = nextAuto,
                keys = remaining,
                selectedModels = current.selectedModels - provider,
                verifiedModels = current.verifiedModels - provider,
            ),
        )
    }
}
