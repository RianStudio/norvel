package app.rianstudio.norvel.client

import android.Manifest
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.rianstudio.designsystem.theme.RianDefaults
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.core.account.*
import app.rianstudio.norvel.companion.*

class ClientAccountActivity : AccountActivity() {
    override val accountOrigin get() = getString(R.string.account_origin)

    private var reviewRoute by mutableStateOf(false)
    private var focusGeneration by mutableIntStateOf(0)
    private var pendingMicrophonePermission: ((Boolean) -> Unit)? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingMicrophonePermission?.invoke(granted)
        pendingMicrophonePermission = null
    }

    override fun requestedReviewDevice(): UUID? {
        if (intent.action != OPEN_REMOTE_REVIEWS) return null
        intent.action = null
        val notices = ReviewNotices(this)
        val target = notices.device?.takeUnless { notices.stopping } ?: return null
        reviewRoute = true
        return UUID.fromString(target)
    }

    @Composable
    internal override fun LocalNoticeSettings() { LocalReviewNoticeControl() }

    @Composable
    internal override fun LoginExtraActions() {
        OutlinedButton(
            onClick = { startActivity(Intent(this, ClientActivity::class.java)) },
            colors = RianDefaults.outlinedButtonColors(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("LAN / Relay Pairing") }
    }

    override fun onPause() {
        reviewRoute = false
        focusGeneration++
        super.onPause()
    }

    override fun onDestroy() {
        pendingMicrophonePermission = null
        super.onDestroy()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) focusGeneration++
    }

    override fun onSessionCleared() {
        ClientCacheStore.clearAll(applicationContext)
    }

    @Composable
    internal override fun SignedInShell(state: AccountSessionState, actions: AccountSessionActions): Boolean {
        val direct = reviewRoute && state.detail?.device?.id?.toString() == ReviewNotices(this).device
        ClientShell(
            state = state,
            actions = actions,
            directReview = direct,
            focusGeneration = focusGeneration,
            companionConnect = { deviceId ->
                val keys = checkNotNull(state.keys)
                dialogueConnector(state.api, keys, deviceId)
            },
            fetchHostStatus = { deviceId ->
                val keys = checkNotNull(state.keys)
                hostStatusFetcher(state.api, keys, deviceId)
            },
            openPairingActivity = { startActivity(Intent(this, ClientActivity::class.java)) },
            dictationFactory = { context, hasFocus ->
                AndroidClientDictation(
                    context = context,
                    hasFocus = hasFocus,
                    requestMicrophonePermission = { onResult ->
                        pendingMicrophonePermission = onResult
                        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                    },
                )
            },
        )
        return true
    }

    private fun hostStatusFetcher(
        api: AccountApi,
        keys: AccountMemoryKeys,
        deviceId: UUID,
    ): suspend () -> HostDeviceStatus = {
        withContext(Dispatchers.IO) {
            val grant = api.openMemory(deviceId, keys.publicKey)
            val result = AccountMemoryCommands(api, keys, grant).call("device.status", JsonObject())
            parseHostDeviceStatus(result)
        }
    }

    private fun dialogueConnector(api: AccountApi, keys: AccountMemoryKeys, deviceId: UUID): suspend () -> DialogueChannel = {
        val grant = mapProtocolFailure { withContext(Dispatchers.IO) { api.openMemory(deviceId, keys.publicKey) } }
        val commands = AccountMemoryCommands(api, keys, grant)
        object : DialogueChannel {
            override val supportsSaveNote = true
            override val supportsReferenceNotes = true
            override val supportsCreateTask = true
            override val supportsImageInput = true
            override suspend fun verify() = mapProtocolFailure {
                check(withContext(Dispatchers.IO) { api.currentMemory(grant.id) } == grant)
            }
            override suspend fun prepareSaveNote(): String = mapProtocolFailure {
                withContext(Dispatchers.IO) { commands.prepare(MemoryMutation.Create("")) }
            }
            override suspend fun commitSaveNote(requestId: String, content: String): SavedCompanionNote =
                mapProtocolFailure {
                    withContext(Dispatchers.IO) {
                        val receipt = commands.commit(MemoryMutation.Create(content), requestId)
                        SavedCompanionNote(receipt.id, receipt.revision)
                    }
                }
            override suspend fun searchReferences(query: String): List<CompanionReferenceCandidate> =
                mapProtocolFailure {
                    withContext(Dispatchers.IO) {
                        val normalized = query.trim()
                        try {
                            commands.taskSources(normalized, 0, 10).items.map {
                                CompanionReferenceCandidate(it.id, it.revision, it.excerpt, it.related)
                            }
                        } catch (failure: ProtocolFailure) {
                            if (failure.code != "UNKNOWN_OPERATION") throw failure
                            commands.list(null, normalized).records.map {
                                CompanionReferenceCandidate(it.id, it.revision, it.content.take(160), related = false)
                            }
                        }
                    }
                }
            override suspend fun readReference(memoryId: String): CompanionReferenceDetail =
                mapProtocolFailure {
                    withContext(Dispatchers.IO) {
                        commands.get(memoryId).let {
                            CompanionReferenceDetail(it.id, it.revision, it.content, it.source)
                        }
                    }
                }
            @Volatile var hostSupportsTimeZone = false
            @Volatile var hostSupportsImages = false
            fun Dialogue.rememberCapabilities(): Dialogue = apply {
                if (supportsTimeZone) hostSupportsTimeZone = true
                if (supportsImages) hostSupportsImages = true
            }
            override suspend fun read() = mapProtocolFailure {
                commands.call("conversation.get", JsonObject()).dialogue().rememberCapabilities()
            }
            override suspend fun send(id: UUID, revision: Long, question: String, progress: (String) -> Unit) =
                sendWithReferences(id, revision, question, emptyList(), progress)
            override suspend fun sendWithReferences(
                id: UUID,
                revision: Long,
                question: String,
                references: List<CompanionNoteRef>,
                progress: (String) -> Unit,
            ) = sendTurn(id, revision, question, references, null, progress)
            override suspend fun sendTurn(
                id: UUID,
                revision: Long,
                question: String,
                references: List<CompanionNoteRef>,
                image: CompanionImageAttachment?,
                progress: (String) -> Unit,
            ) = mapProtocolFailure {
                if (image != null && !hostSupportsImages) throw DialogueFailure("UNKNOWN_OPERATION")
                commands.call("conversation.send", JsonObject().apply {
                    addProperty("revision", revision)
                    addProperty("question", question)
                    if (hostSupportsTimeZone) {
                        addProperty("time_zone", ZoneId.systemDefault().id)
                    }
                    if (references.isNotEmpty()) {
                        add("sources", JsonArray().apply {
                            for (ref in references) {
                                add(JsonObject().apply {
                                    addProperty("memory_id", ref.memoryId)
                                    addProperty("revision", ref.revision)
                                })
                            }
                        })
                    }
                    if (image != null) {
                        add("image", JsonObject().apply {
                            addProperty("mime_type", image.mimeType)
                            addProperty("data", image.base64Data)
                        })
                    }
                }, id.toString(), onProgress = { progress(it) }).dialogue().rememberCapabilities()
            }
            override suspend fun updateSummary(revision: Long, summary: String) =
                mapProtocolFailure {
                    commands.call("conversation.summary.update", JsonObject().apply {
                        addProperty("revision", revision)
                        addProperty("summary", summary)
                    }).dialogue().rememberCapabilities()
                }
            override suspend fun compress(revision: Long) =
                mapProtocolFailure {
                    commands.call("conversation.compress", JsonObject().apply {
                        addProperty("revision", revision)
                        if (hostSupportsTimeZone) {
                            addProperty("time_zone", ZoneId.systemDefault().id)
                        }
                    }).dialogue().rememberCapabilities()
                }
            override suspend fun createTaskFromNote(
                taskId: UUID,
                instruction: String,
                note: CompanionNoteRef,
            ): CreatedCompanionTask = mapProtocolFailure {
                withContext(Dispatchers.IO) {
                    val result = commands.call(
                        "task.create",
                        JsonObject().apply {
                            addProperty("task_id", taskId.toString())
                            addProperty("instruction", instruction)
                            add("sources", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("memory_id", note.memoryId)
                                    addProperty("revision", note.revision)
                                })
                            })
                        },
                    )
                    require(result.str("task_id") == taskId.toString())
                    val rev = result.integer("instruction_revision").also { require(it in 1..Int.MAX_VALUE) }.toInt()
                    CreatedCompanionTask(taskId.toString(), rev)
                }
            }
            override suspend fun setTaskReminder(
                taskId: String,
                expectedRevision: Int,
                reminderToken: UUID,
                dueAtEpochMillis: Long,
            ): Long = mapProtocolFailure {
                withContext(Dispatchers.IO) {
                    val result = commands.call(
                        "task.reminder.set",
                        JsonObject().apply {
                            addProperty("task_id", taskId)
                            addProperty("expected_revision", expectedRevision)
                            addProperty("due_at", dueAtEpochMillis)
                        },
                        reminderToken.toString(),
                    )
                    require(result.str("reminder_id") == reminderToken.toString())
                    val committedDue = result.integer("due_at")
                    require(committedDue == dueAtEpochMillis)
                    committedDue
                }
            }
        }
    }

    private suspend fun <T> mapProtocolFailure(block: suspend () -> T): T = try {
        block()
    } catch (failure: ProtocolFailure) {
        throw DialogueFailure(failure.code, failure.retryAfterSeconds)
    } catch (failure: AccountFailure) {
        throw when (failure.status) {
            401 -> DialogueFailure("UNAUTHENTICATED")
            403 -> DialogueFailure("FORBIDDEN")
            404 -> DialogueFailure("REVOKED")
            else -> failure
        }
    }
}
