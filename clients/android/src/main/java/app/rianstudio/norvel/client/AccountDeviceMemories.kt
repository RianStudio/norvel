package app.rianstudio.norvel.client

import app.rianstudio.norvel.core.search.TextSearchField

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.MemoryAccess
import app.rianstudio.norvel.core.ui.NorvelListDetailPane
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelWindowClass

@Composable
internal fun DeviceMemoryBrowser(
    api: AccountApi,
    keys: AccountMemoryKeys,
    device: UUID,
    windowClass: NorvelWindowClass = NorvelWindowClass.COMPACT,
    sectionControls: @Composable () -> Unit = {},
    heroCard: @Composable (Int?) -> Unit = {},
    emptyDetail: @Composable () -> Unit = {},
    initialMemories: List<CachedMemoryItem>? = null,
    onMemoriesLoaded: (List<CachedMemoryItem>) -> Unit = {},
    onStateChanged: (hasDetail: Boolean, onBack: (() -> Unit)?, onRefresh: () -> Unit) -> Unit = { _, _, _ -> },
) {
    val preferences = LocalContext.current.getSharedPreferences("memory_operation", Context.MODE_PRIVATE)
    val scope = rememberCoroutineScope()
    val memory = remember(api, keys, device) { AccountDeviceMemories(api, keys, device, scope, preferences) }
    DisposableEffect(memory) {
        memory.list(null)
        onDispose { memory.close() }
    }
    val active = memory.grant
    LaunchedEffect(memory, active) { if (active != null) memory.monitor(active) }
    var lastPage by remember(memory) {
        mutableStateOf(
            initialMemories?.let { list ->
                MemoryPage(records = list.map { it.toMemoryRecord() }, next = null)
            },
        )
    }
    val current = memory.screen
    LaunchedEffect(current) {
        if (current is MemoryScreen.Page) {
            lastPage = current.page
            if (memory.cursor == null && memory.query.isEmpty()) {
                onMemoriesLoaded(
                    current.page.records.map {
                        CachedMemoryItem(it.id, it.content, it.source, it.sourceId, it.createdAt, it.updatedAt, it.revision)
                    },
                )
            }
        }
    }
    val hasDetail = current !is MemoryScreen.Page && current !is MemoryScreen.Loading && !(current is MemoryScreen.Error && lastPage == null)
    val backToList: () -> Unit = { memory.list(memory.cursor) }
    LaunchedEffect(hasDetail, memory.cursor) {
        onStateChanged(hasDetail, if (hasDetail) backToList else null) { memory.list(memory.cursor) }
    }
    BackHandler(enabled = hasDetail) { backToList() }

    NorvelListDetailPane(
        windowClass = windowClass,
        hasSelection = hasDetail,
        listPane = {
            val horizontal = if (windowClass == NorvelWindowClass.COMPACT) RianMargin else 16.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = horizontal, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                sectionControls()
                heroCard(lastPage?.records?.size)
                if (memory.review && current is MemoryScreen.Page) MemoryReview(null, memory::acknowledge)
                val pageToShow = (current as? MemoryScreen.Page)?.page ?: lastPage
                if (pageToShow?.supportsSearch == true) {
                    TextSearchField(memory.searchDraft, memory.query, true, "Search note content", "Search Notes", memory::search)
                }
                when {
                    current is MemoryScreen.Loading && lastPage == null -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                    }
                    current is MemoryScreen.Error && lastPage == null -> {
                        NorvelStatusBanner(
                            stringResource(current.message),
                            isError = true,
                            actionLabel = stringResource(R.string.client_memory_refresh),
                            onAction = { memory.list(memory.cursor) },
                        )
                    }
                    pageToShow != null -> {
                        if (current is MemoryScreen.Loading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                        }
                        MemoryListPane(
                            page = pageToShow,
                            laterPage = memory.cursor != null,
                            list = memory::list,
                            read = memory::read,
                            write = if (memory.review) null else memory::draft,
                            filtered = memory.query.isNotEmpty(),
                        )
                    }
                }
            }
        },
        detailPane = {
            val horizontal = if (windowClass == NorvelWindowClass.COMPACT) RianMargin else 24.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = horizontal, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (current) {
                    is MemoryScreen.Detail -> MemoryDetailPane(
                        record = current.record,
                        backToList = backToList,
                        delete = if (memory.review) null else { id -> memory.change(MemoryMutation.Delete(id)) },
                        showBackButton = windowClass == NorvelWindowClass.COMPACT,
                    )
                    MemoryScreen.Draft -> MemoryDraft(memory.text, { memory.change(MemoryMutation.Create(it)) }, { memory.list(null) })
                    MemoryScreen.Unconfirmed -> MemoryReview(memory::retry, null)
                    is MemoryScreen.Committed -> MemoryCommitted(current) { memory.list(null) }
                    is MemoryScreen.Error -> NorvelStatusBanner(
                        stringResource(current.message),
                        isError = true,
                        actionLabel = stringResource(R.string.client_memory_back),
                        onAction = backToList,
                    )
                    else -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = RianDefaults.progress)
                }
            }
        },
        emptyDetail = emptyDetail,
    )
}

private class AccountDeviceMemories(
    private val api: AccountApi,
    private val keys: AccountMemoryKeys,
    private val device: UUID,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
) {
    // Only the boolean for this account-directory device is written to excluded preferences.
    private val marker = "account_review_$device"
    val text = TextFieldState()
    val searchDraft = TextFieldState()
    var query by mutableStateOf("")
        private set
    var review by mutableStateOf(preferences.getBoolean(marker, false))
        private set
    var screen by mutableStateOf<MemoryScreen>(MemoryScreen.Loading)
        private set
    var grant by mutableStateOf<MemoryAccess?>(null)
        private set
    var cursor: String? = null
        private set
    private var job: Job? = null
    private data class Prepared(val requestId: String, val mutation: MemoryMutation)
    private var pending: Prepared? = null

    fun list(next: String?) = operate { showPage(next) }

    fun search(term: String) = operate {
        query = term
        showPage(null)
    }

    private suspend fun showPage(next: String?) {
        cursor = next
        screen = MemoryScreen.Page(commands().list(next, query))
    }

    fun read(id: String) = operate {
        screen = MemoryScreen.Detail(commands().get(id))
    }

    fun draft() {
        if (!review) {
            text.clearText()
            screen = MemoryScreen.Draft
        }
    }

    fun change(mutation: MemoryMutation) {
        if (review) return
        operate {
            text.clearText()
            val id = commands().prepare(mutation)
            if (!mark(true)) return@operate
            val prepared = Prepared(id, mutation)
            pending = prepared
            submit(prepared)
        }
    }

    fun retry() {
        val prepared = pending ?: return
        operate { submit(prepared) }
    }

    private suspend fun submit(prepared: Prepared) {
        val original = checkNotNull(grant)
        check(withContext(Dispatchers.IO) { api.currentMemory(original.id) } == original)
        val mutation = prepared.mutation
        val receipt = commands().commit(mutation, prepared.requestId)
        if (!mark(false)) {
            screen = MemoryScreen.Unconfirmed
            return
        }
        pending = null
        screen = MemoryScreen.Committed(receipt, mutation is MemoryMutation.Delete)
    }

    fun acknowledge() {
        if (pending == null && review) operate {
            if (mark(false)) showPage(null)
        }
    }

    private suspend fun mark(required: Boolean): Boolean {
        val saved = withContext(Dispatchers.IO) {
            preferences.edit().apply { if (required) putBoolean(marker, true) else remove(marker) }.commit()
        }
        if (saved) review = required else screen = MemoryScreen.Error(R.string.client_mutation_local_failure)
        return saved
    }

    private suspend fun commands(): AccountMemoryCommands {
        val access = grant ?: withContext(Dispatchers.IO) { api.openMemory(device, keys.publicKey) }.also { grant = it }
        return AccountMemoryCommands(api, keys, access)
    }

    private fun operate(action: suspend () -> Unit) {
        if (job?.isActive == true) return
        screen = MemoryScreen.Loading
        job = scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                screen = if (pending != null) MemoryScreen.Unconfirmed else MemoryScreen.Error(when {
                    failure is ProtocolFailure && failure.code in setOf("DEVICE_LOCKED", "STORAGE_UNAVAILABLE", "KEY_UNAVAILABLE") ->
                        R.string.client_memory_storage_error
                    failure is ProtocolFailure -> R.string.client_protocol_error
                    else -> R.string.client_account_memory_unavailable
                })
            }
        }
    }

    suspend fun monitor(expected: MemoryAccess) {
        while (true) {
            delay(4_000)
            try {
                val current = withContext(Dispatchers.IO) { api.currentMemory(expected.id) }
                if (current == expected) continue
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                if (failure !is AccountFailure || failure.status >= 500) {
                    // Hide any displayed memory while the login cannot be checked.
                    // Keep the original ticket so a submitted change can still be verified.
                    if (job?.isActive != true) {
                        text.clearText()
                        clearSearch()
                        screen = if (pending != null) MemoryScreen.Unconfirmed
                            else MemoryScreen.Error(R.string.client_account_memory_unavailable)
                    }
                    continue
                }
            } catch (_: IllegalArgumentException) {
                // An invalid key binding ends this session.
            }
            close()
            screen = MemoryScreen.Error(R.string.client_account_memory_unavailable)
            return
        }
    }

    private fun clearSearch() {
        searchDraft.clearText()
        query = ""
        cursor = null
    }

    fun close() {
        job?.cancel()
        clearSearch()
        text.clearText()
        pending = null
        grant = null
    }
}
