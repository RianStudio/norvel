package app.rianstudio.norvel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kyant.capsule.ContinuousRoundedRectangle
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.EPISODE_STATUS_ACTIVE
import app.rianstudio.norvel.storage.EpisodeMemory
import app.rianstudio.norvel.storage.MAX_STYLE_ANCHORS
import app.rianstudio.norvel.storage.StyleAnchor
import app.rianstudio.norvel.storage.parseStyleAnchors
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelCard
import app.rianstudio.norvel.core.ui.NorvelEmptyStateCard
import app.rianstudio.norvel.core.ui.NorvelSectionHeader
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.NorvelTopBar
import app.rianstudio.norvel.core.ui.norvelString
import app.rianstudio.norvel.core.ui.NorvelTopBar

private val EPISODE_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PersonaMemoryDialog(
    store: DeviceStore,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var noticeError by remember { mutableStateOf(false) }

    var coreTrait by remember { mutableStateOf("") }
    var rapport by remember { mutableStateOf("") }
    var anchors by remember { mutableStateOf<List<StyleAnchor>>(emptyList()) }
    var personaRevision by remember { mutableStateOf(0L) }
    var newAnchorUser by remember { mutableStateOf("") }
    var newAnchorAssistant by remember { mutableStateOf("") }

    var showAllEpisodes by remember { mutableStateOf(false) }
    var episodes by remember { mutableStateOf<List<EpisodeMemory>>(emptyList()) }
    var newEpSummary by remember { mutableStateOf("") }
    var newEpEmotion by remember { mutableStateOf("") }
    var newEpTopics by remember { mutableStateOf("") }
    var newEpImportance by remember { mutableIntStateOf(3) }

    suspend fun reload() {
        val profile = withContext(Dispatchers.IO) { store.readPersonaProfile() }
        val loadedEpisodes = withContext(Dispatchers.IO) {
            store.listEpisodes(includeSuperseded = true, limit = 200)
        }
        coreTrait = profile.coreTrait
        rapport = profile.rapport
        anchors = parseStyleAnchors(profile.styleAnchorsJson)
        personaRevision = profile.revision
        episodes = loadedEpisodes
    }

    LaunchedEffect(Unit) {
        loading = true
        runCatching { reload() }.onFailure {
            notice = "Unlock the device first to view persona and episodic memory."
            noticeError = true
        }
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            topBar = {
                NorvelTopBar(
                    title = norvelString(DesignR.string.norvel_persona_dialog_title),
                    onBack = onDismiss,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { insets ->
            Box(
                Modifier.fillMaxSize().padding(insets).imePadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    Modifier.widthIn(max = 840.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = RianMargin, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (loading || busy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = RianDefaults.progress,
                        )
                    }
                    if (notice.isNotEmpty()) {
                        NorvelStatusBanner(notice, isError = noticeError)
                    }

                    NorvelSectionHeader(norvelString(DesignR.string.norvel_persona_section_core))
                    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                "Your core persona and style anchors are injected into each turn so Norvel keeps a consistent voice when switching between Gemini, DeepSeek, and Claude (rev v$personaRevision).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = coreTrait,
                                onValueChange = { if (it.length <= 400) coreTrait = it },
                                label = { Text(norvelString(DesignR.string.norvel_persona_core_label)) },
                                minLines = 3,
                                enabled = !loading && !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.medium,
                                colors = RianDefaults.textFieldColors(),
                            )
                            OutlinedTextField(
                                value = rapport,
                                onValueChange = { if (it.length <= 400) rapport = it },
                                label = { Text(norvelString(DesignR.string.norvel_persona_rapport_label)) },
                                minLines = 2,
                                enabled = !loading && !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.medium,
                                colors = RianDefaults.textFieldColors(),
                            )

                            Text(
                                "Style Anchors (${anchors.size}/$MAX_STYLE_ANCHORS)",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            anchors.forEachIndexed { index, pair ->
                                NorvelCard(
                                    shape = ContinuousRoundedRectangle(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Column(
                                        Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(norvelString(DesignR.string.norvel_persona_user_prefix_fmt, pair.user), style = MaterialTheme.typography.bodySmall)
                                        Text(
                                            "Norvel: ${pair.assistant}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(
                                                onClick = {
                                                    anchors = anchors.toMutableList().apply { removeAt(index) }
                                                },
                                                enabled = !busy,
                                                colors = RianDefaults.textButtonColors(),
                                            ) {
                                                Text(norvelString(DesignR.string.norvel_action_remove))
                                            }
                                        }
                                    }
                                }
                            }
                            if (anchors.size < MAX_STYLE_ANCHORS) {
                                OutlinedTextField(
                                    value = newAnchorUser,
                                    onValueChange = { if (it.length <= 120) newAnchorUser = it },
                                    label = { Text(norvelString(DesignR.string.norvel_persona_new_user_example)) },
                                    singleLine = true,
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = RianDefaults.textFieldColors(),
                                )
                                OutlinedTextField(
                                    value = newAnchorAssistant,
                                    onValueChange = { if (it.length <= 120) newAnchorAssistant = it },
                                    label = { Text(norvelString(DesignR.string.norvel_persona_new_reply_example)) },
                                    singleLine = true,
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = RianDefaults.textFieldColors(),
                                )
                                OutlinedButton(
                                    onClick = {
                                        val u = newAnchorUser.trim()
                                        val a = newAnchorAssistant.trim()
                                        if (u.isNotEmpty() && a.isNotEmpty()) {
                                            anchors = anchors + StyleAnchor(u, a)
                                            newAnchorUser = ""
                                            newAnchorAssistant = ""
                                        }
                                    },
                                    enabled = !busy && newAnchorUser.isNotBlank() && newAnchorAssistant.isNotBlank(),
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(norvelString(DesignR.string.norvel_persona_add_anchor))
                                }
                            }
                            Button(
                                onClick = {
                                    busy = true
                                    notice = ""
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                store.savePersonaProfile(coreTrait, rapport, anchors)
                                            }
                                        }.onSuccess { saved ->
                                            personaRevision = saved.revision
                                            notice = "Saved persona and style anchors (v${saved.revision})."
                                            noticeError = false
                                        }.onFailure {
                                            notice = "Failed to save persona. Check field lengths and try again."
                                            noticeError = true
                                        }
                                        busy = false
                                    }
                                },
                                enabled = !loading && !busy && coreTrait.isNotBlank(),
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(norvelString(DesignR.string.norvel_persona_save_btn))
                            }
                        }
                    }

                    NorvelSectionHeader(norvelString(DesignR.string.norvel_persona_section_episodes))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !showAllEpisodes,
                            onClick = { showAllEpisodes = false },
                            label = { Text(norvelString(DesignR.string.norvel_persona_filter_active)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = showAllEpisodes,
                            onClick = { showAllEpisodes = true },
                            label = { Text(norvelString(DesignR.string.norvel_persona_filter_all)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }

                    NorvelCard(shape = ContinuousRoundedRectangle(20.dp)) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(norvelString(DesignR.string.norvel_persona_add_episode_title), style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = newEpSummary,
                                onValueChange = { if (it.length <= 360) newEpSummary = it },
                                label = { Text(norvelString(DesignR.string.norvel_persona_episode_summary_label)) },
                                minLines = 2,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.medium,
                                colors = RianDefaults.textFieldColors(),
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = newEpEmotion,
                                    onValueChange = { if (it.length <= 24) newEpEmotion = it },
                                    label = { Text(norvelString(DesignR.string.norvel_persona_emotion_label)) },
                                    singleLine = true,
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = RianDefaults.textFieldColors(),
                                )
                                OutlinedTextField(
                                    value = newEpTopics,
                                    onValueChange = { if (it.length <= 80) newEpTopics = it },
                                    label = { Text(norvelString(DesignR.string.norvel_persona_keywords_label)) },
                                    singleLine = true,
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                    shape = MaterialTheme.shapes.medium,
                                    colors = RianDefaults.textFieldColors(),
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(1, 2, 3, 4, 5).forEach { level ->
                                    FilterChip(
                                        selected = newEpImportance == level,
                                        onClick = { newEpImportance = level },
                                        label = { Text(norvelString(DesignR.string.norvel_persona_importance_fmt, level)) },
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    busy = true
                                    notice = ""
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                store.saveEpisode(
                                                    summary = newEpSummary,
                                                    emotion = newEpEmotion,
                                                    topics = newEpTopics,
                                                    importance = newEpImportance,
                                                )
                                            }
                                            reload()
                                        }.onSuccess {
                                            newEpSummary = ""
                                            newEpEmotion = ""
                                            newEpTopics = ""
                                            notice = "Added episodic memory."
                                            noticeError = false
                                        }.onFailure {
                                            notice = "Failed to add episodic memory. Check your input."
                                            noticeError = true
                                        }
                                        busy = false
                                    }
                                },
                                enabled = !busy && newEpSummary.isNotBlank(),
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(norvelString(DesignR.string.norvel_persona_add_episode_btn))
                            }
                        }
                    }

                    val displayed = episodes.filter { showAllEpisodes || it.status == EPISODE_STATUS_ACTIVE }
                    if (displayed.isEmpty() && !loading) {
                        NorvelEmptyStateCard(
                            title = "No episodic memories yet",
                            description = "Key episodes are extracted automatically when compressing chats, or you can add one above.",
                        )
                    } else {
                        displayed.forEach { ep ->
                            val dateStr = remember(ep.eventAt) {
                                Instant.ofEpochMilli(ep.eventAt)
                                    .atZone(ZoneId.systemDefault())
                                    .format(EPISODE_DATE_FMT)
                            }
                            val active = ep.status == EPISODE_STATUS_ACTIVE
                            NorvelCard(shape = ContinuousRoundedRectangle(18.dp)) {
                                Column(
                                    Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            buildString {
                                                append(dateStr)
                                                append(if (active) " · Active" else " · Superseded")
                                                append(" · Imp ${ep.importance}")
                                            },
                                            style = RianType.mono,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(end = 8.dp),
                                        )
                                        if (ep.emotion.isNotBlank()) {
                                            Text(
                                                ep.emotion,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    Text(ep.summary, style = MaterialTheme.typography.bodyMedium)
                                    if (ep.topics.isNotBlank()) {
                                        Text(
                                            "Keywords: ${ep.topics}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (active) {
                                            TextButton(
                                                onClick = {
                                                    busy = true
                                                    scope.launch {
                                                        runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                store.supersedeEpisode(ep.episodeId)
                                                            }
                                                            reload()
                                                        }
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy,
                                                colors = RianDefaults.textButtonColors(),
                                            ) {
                                                Text(norvelString(DesignR.string.norvel_persona_mark_superseded))
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                busy = true
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            store.deleteEpisode(ep.episodeId)
                                                        }
                                                        reload()
                                                    }
                                                    busy = false
                                                }
                                            },
                                            enabled = !busy,
                                            colors = RianDefaults.textButtonColors(),
                                        ) {
                                            Text(norvelString(DesignR.string.norvel_action_delete))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}
