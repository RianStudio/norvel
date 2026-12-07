package app.rianstudio.norvel.client

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DesktopStage { SETUP, CONNECTING, VERIFY, CONNECTED }

internal data class DesktopState(
    val stage: DesktopStage = DesktopStage.SETUP,
    val fingerprint: String? = null,
    val verification: String? = null,
    val deviceId: String? = null,
    val canRead: Boolean = false,
    val canWrite: Boolean = false,
    val canDelete: Boolean = false,
    val loading: Boolean = false,
    val submitting: Boolean = false,
    val requiresReview: Boolean = false,
    val hasPendingMutation: Boolean = false,
    val receipt: MutationReceipt? = null,
    val page: MemoryPage? = null,
    val detail: MemoryRecord? = null,
    val message: String? = null,
) {
    val busy get() = loading || submitting
    val canSubmitDraft get() = canWrite && !busy && !requiresReview && detail == null
    val canConfirmDelete get() = canDelete && !busy && !requiresReview && detail != null
    val canRetry get() = hasPendingMutation && !busy
    val canCompleteReview get() = requiresReview && !hasPendingMutation && !busy && detail == null && page != null
}

/** Commands and callbacks run on the event dispatch thread. Network work runs in the shared transport. */
internal class DesktopSession(
    private val review: DesktopReview = DesktopReview(),
    private val render: (DesktopState) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
    })
    private var connectionWork: Job? = null
    private var memoryWork: Job? = null
    private var certificateWork: Job? = null
    private var mutationWork: Job? = null
    private var leaf: TrustedLeaf? = null
    private var active: Active? = null
    private var pending: PendingMutation? = null

    private data class Active(val device: DeviceConnection, val grant: Grant)
    private data class PendingMutation(val id: String, val action: MemoryMutation, val handle: DesktopReview.Handle)

    var state = DesktopState(requiresReview = review.isRequired())
        private set(value) {
            field = value
            render(value)
        }

    fun importCertificate(path: Path) {
        if (state.stage != DesktopStage.SETUP) return
        reset()
        state = state.copy(loading = true)
        certificateWork = scope.launch {
            try {
                val selected = withContext(Dispatchers.IO) {
                    require(Files.isRegularFile(path))
                    Files.newInputStream(path).use(TrustedLeaf::read)
                }
                ensureActive()
                leaf = selected
                state = state.copy(fingerprint = selected.fingerprint, loading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = state.copy(loading = false, message = "请选择有效的设备叶证书文件。")
            }
        }
    }

    fun connect(address: String, input: String, fingerprintConfirmed: Boolean) {
        val certificate = leaf ?: return
        if (state.stage != DesktopStage.SETUP || !fingerprintConfirmed || state.loading) return
        val origin = deviceOrigin(address)
        if (origin == null) {
            state = state.copy(message = "请输入设备显示的局域网 HTTPS 地址。")
            return
        }
        val code = input.trim()
        if (!shortSecret.matches(code)) {
            state = state.copy(message = "请输入设备显示的一次性配对码。")
            return
        }
        state = state.copy(stage = DesktopStage.CONNECTING, message = null)
        connectionWork = scope.launch {
            try {
                val device = withContext(Dispatchers.IO) { DeviceConnection(DesktopTransport(origin, certificate)) }
                val candidate = device.request(code)
                ensureActive()
                state = state.copy(stage = DesktopStage.VERIFY, verification = candidate.verification)
                val startedAt = System.nanoTime()
                var grant = device.claim(candidate)
                while (grant == null && System.nanoTime() - startedAt < 120_000_000_000L) {
                    delay(2_000)
                    grant = device.claim(candidate)
                }
                if (grant == null) throw ProtocolFailure("PAIRING_EXPIRED")
                device.check(candidate, grant)
                ensureActive()
                active = Active(device, grant)
                val canRead = "memory:read" in grant.scopes
                state = DesktopState(
                    stage = DesktopStage.CONNECTED, deviceId = candidate.deviceId, canRead = canRead,
                    canWrite = "memory:write" in grant.scopes, canDelete = "memory:delete" in grant.scopes,
                    requiresReview = review.isRequired(),
                )
                if (canRead) refresh()
                while (true) {
                    delay(5_000)
                    device.check(candidate, grant)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                reset(messageFor(failure))
            }
        }
    }

    fun refresh() = loadPage(null)

    fun nextPage() {
        state.page?.next?.let { loadPage(it) }
    }

    fun openMemory(id: String) {
        if (state.page?.records?.none { it.id == id } != false) return
        read { state.copy(detail = it.device.get(it.grant, id)) }
    }

    fun closeMemory() {
        if (state.submitting) return
        memoryWork?.cancel()
        memoryWork = null
        state = state.copy(detail = null, loading = false, message = null)
    }

    fun submitDraft(text: CharSequence) {
        if (!state.canSubmitDraft) return
        val content = validMemoryDraft(text)
        if (content == null) {
            state = state.copy(message = "请输入有效正文，最多 4096 个 UTF-8 字节。")
            return
        }
        startMutation(MemoryMutation.Create(content))
    }

    fun deleteMemory(id: String) {
        if (state.canConfirmDelete && state.detail?.id == id) startMutation(MemoryMutation.Delete(id))
    }

    fun retryMutation() {
        val session = active ?: return
        val request = pending ?: return
        if (!state.canRetry) return
        state = state.copy(submitting = true, message = null)
        mutationWork = scope.launch { sendMutation(session, request) }
    }

    fun completeReview() {
        if (!state.canCompleteReview) return
        try {
            review.open().use { it.clear() }
            state = state.copy(requiresReview = false, message = null)
        } catch (_: Exception) {
            state = state.copy(message = reviewStorageMessage)
        }
    }

    fun reset(message: String? = null) {
        connectionWork?.cancel()
        connectionWork = null
        memoryWork?.cancel()
        memoryWork = null
        certificateWork?.cancel()
        certificateWork = null
        mutationWork?.cancel()
        mutationWork = null
        releasePending()
        active = null
        leaf = null
        state = DesktopState(message = message, requiresReview = review.isRequired())
    }

    fun close() {
        reset()
        scope.cancel()
    }

    private fun startMutation(action: MemoryMutation) {
        val session = active ?: return
        if (state.busy || state.requiresReview || action.scope !in session.grant.scopes) return
        state = state.copy(submitting = true, receipt = null, message = null)
        mutationWork = scope.launch {
            val handle = try {
                review.open()
            } catch (_: Exception) {
                state = state.copy(submitting = false, requiresReview = review.isRequired(), message = reviewStorageMessage)
                return@launch
            }
            try {
                if (handle.isRequired()) {
                    state = state.copy(submitting = false, requiresReview = true)
                    return@launch
                }
                val id = session.device.prepare(session.grant, action)
                ensureActive()
                try {
                    handle.record()
                } catch (_: Exception) {
                    state = state.copy(submitting = false, requiresReview = review.isRequired(), message = reviewStorageMessage)
                    return@launch
                }
                val request = PendingMutation(id, action, handle)
                pending = request
                state = state.copy(requiresReview = true, hasPendingMutation = true)
                sendMutation(session, request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutationFailure(failure)
            } finally {
                if (pending?.handle !== handle) closeReview(handle)
            }
        }
    }

    private suspend fun sendMutation(session: Active, request: PendingMutation) {
        try {
            val receipt = session.device.mutate(session.grant, request.id, request.action)
            currentCoroutineContext().ensureActive()
            val stored = runCatching { request.handle.clear() }.isSuccess
            releasePending()
            state = state.copy(
                submitting = false, requiresReview = !stored, hasPendingMutation = false, receipt = receipt,
                page = null, detail = null, message = if (stored) null else reviewStorageMessage,
            )
            loadPage(null, keepMessage = !stored)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            mutationFailure(failure)
        }
    }

    private fun mutationFailure(failure: Exception) {
        val message = messageFor(failure)
        if (failure is SSLException || failure is ProtocolFailure && failure.code in sessionFailures) {
            reset(message)
            return
        }
        val needsDeviceReview = state.requiresReview && failure is ProtocolFailure &&
            failure.code in setOf("FORBIDDEN", "CONFLICT", "REQUEST_EXPIRED")
        if (needsDeviceReview) releasePending()
        state = state.copy(
            submitting = false, hasPendingMutation = pending != null,
            page = if (needsDeviceReview) null else state.page,
            detail = if (needsDeviceReview) null else state.detail,
            message = message.takeUnless { pending != null && failure is IOException },
        )
    }

    private fun releasePending() {
        val previous = pending
        pending = null
        if (previous != null) closeReview(previous.handle)
    }

    private fun loadPage(cursor: String?, keepMessage: Boolean = false) = read(keepMessage) {
        state.copy(page = it.device.list(it.grant, cursor), detail = null)
    }

    private fun read(keepMessage: Boolean = false, request: suspend (Active) -> DesktopState) {
        val session = active ?: return
        if (!state.canRead || state.busy) return
        state = state.copy(loading = true, message = state.message.takeIf { keepMessage })
        memoryWork = scope.launch {
            try {
                val result = request(session)
                ensureActive()
                state = result.copy(loading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = messageFor(failure)
                if (failure is ProtocolFailure && failure.code in memoryFailures) {
                    state = state.copy(page = null, detail = null, loading = false, message = message)
                } else {
                    reset(message)
                }
            }
        }
    }
}

private fun closeReview(handle: DesktopReview.Handle) { runCatching { handle.close() } }

private const val reviewStorageMessage = "请检查本机存储，或关闭正在变更记忆的另一窗口。"
private const val offlineMessage = "设备不可达。请检查局域网和设备服务。"
private const val certificateMessage = "设备证书验证失败。请核对地址和证书。"
private val sessionFailures = setOf("REVOKED", "UNAUTHENTICATED", "SESSION_EXPIRED", "SERVICE_STOPPED")

private val memoryFailures = setOf("FORBIDDEN", "NOT_FOUND", "DEVICE_LOCKED", "KEY_UNAVAILABLE", "STORAGE_UNAVAILABLE", "RATE_LIMITED")

private fun messageFor(failure: Exception): String = when (failure) {
    is CertificateException -> certificateMessage
    is SSLException -> when (failure.kind()) {
        TlsFailure.CERTIFICATE -> certificateMessage
        TlsFailure.NETWORK -> offlineMessage
        TlsFailure.NEGOTIATION -> "无法建立安全连接。请检查网络、设备服务和证书。"
    }
    is IOException -> offlineMessage
    is ProtocolFailure -> when (failure.code) {
        "REVOKED", "UNAUTHENTICATED", "SESSION_EXPIRED" -> "设备授权已撤销或会话已过期。请重新配对。"
        "PAIRING_EXPIRED" -> "配对已过期。请在 Android 上重新开启配对。"
        "DEVICE_LOCKED" -> "请解锁 Android 设备后重试。"
        "FORBIDDEN" -> "设备未授予此记忆操作的权限。"
        "NOT_FOUND" -> "这条记忆已无法读取。请刷新列表。"
        "KEY_UNAVAILABLE", "STORAGE_UNAVAILABLE" -> "Android 设备暂时无法读取记忆。"
        "RATE_LIMITED" -> "请求过于频繁，请稍后再试。"
        "SERVICE_STOPPED" -> "设备服务已停止。请重新开启配对。"
        "CONFLICT", "REQUEST_EXPIRED" -> "原请求无法重试。请到设备核对记录。"
        else -> "设备返回的响应无效。请重新连接。"
    }
    else -> "无法建立设备连接。请重试。"
}
