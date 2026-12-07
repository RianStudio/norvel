package app.rianstudio.norvel.pairing

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val PAIRING_WINDOW_MS = 120_000L
internal const val SESSION_IDLE_MS = 15 * 60_000L
internal const val SESSION_LIMIT_MS = 60 * 60_000L
private const val MAX_CODE_FAILURES = 5

internal sealed interface OwnerState {
    data object Ready : OwnerState
    class Open(val code: String) : OwnerState
    class Pending(val clientId: UUID, val verification: String) : OwnerState
    data object Approved : OwnerState
    data object Connected : OwnerState
    data object Stopped : OwnerState
}

internal class PairingRequest(
    val clientId: UUID,
    val verification: String,
    val claim: String,
)

internal class SessionGrant(val token: String, val scopes: Set<Scope>)
internal class AuthenticatedClient(val clientId: UUID)

internal class PairingAccess(
    val deviceId: UUID,
    private val clock: () -> Long,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Window(val digest: ByteArray, val deadline: Long, var failures: Int = 0)

    private class Candidate(
        val id: UUID,
        val digest: ByteArray,
        val deadline: Long,
        var scopes: Set<Scope>? = null,
    )

    private class Session(
        val id: UUID,
        val digest: ByteArray,
        val scopes: Set<Scope>,
        val deadline: Long,
        var lastUsed: Long,
    )

    private class EndedSession(val digest: ByteArray, val error: AccessError)

    private val owner = MutableStateFlow<OwnerState>(OwnerState.Ready)
    val ownerState = owner.asStateFlow()
    private var window: Window? = null
    private var candidate: Candidate? = null
    private var session: Session? = null
    private var ended: EndedSession? = null
    private var stopped = false

    @Synchronized
    fun open() {
        val now = refresh()
        if (owner.value != OwnerState.Ready) fail(AccessError.CONFLICT)
        val code = secret()
        window = Window(digest(code), now + PAIRING_WINDOW_MS)
        owner.value = OwnerState.Open(code)
    }

    @Synchronized
    fun request(code: String): PairingRequest {
        refresh()
        val current = window ?: fail(AccessError.PAIRING_EXPIRED)
        if (!current.digest.matches(code)) {
            if (++current.failures >= MAX_CODE_FAILURES) reset(AccessError.REVOKED)
            fail(AccessError.UNAUTHENTICATED)
        }
        val claim = secret()
        val id = UUID.randomUUID()
        val verification = random.nextInt(1_000_000).toString().padStart(6, '0')
        window = null
        candidate = Candidate(id, digest(claim), current.deadline)
        owner.value = OwnerState.Pending(id, verification)
        return PairingRequest(id, verification, claim)
    }

    @Synchronized
    fun approve(clientId: UUID, allowMemory: Boolean = false) {
        refresh()
        val current = candidate ?: fail(AccessError.PAIRING_EXPIRED)
        if (current.scopes != null || current.id != clientId) fail(AccessError.CONFLICT)
        current.scopes = if (allowMemory) Scope.entries.toSet() else setOf(Scope.DEVICE_READ)
        owner.value = OwnerState.Approved
    }

    @Synchronized
    fun claim(secret: String): SessionGrant? {
        val now = refresh()
        val current = candidate ?: fail(AccessError.PAIRING_EXPIRED)
        if (!current.digest.matches(secret)) fail(AccessError.UNAUTHENTICATED)
        val scopes = current.scopes ?: return null
        val token = this.secret()
        session = Session(current.id, digest(token), scopes, now + SESSION_LIMIT_MS, now)
        candidate = null
        owner.value = OwnerState.Connected
        return SessionGrant(token, scopes)
    }

    @Synchronized
    fun authenticate(token: String, requiredScope: Scope): AuthenticatedClient {
        val now = refresh()
        val current = session
        if (current == null || !current.digest.matches(token)) {
            ended?.let { if (it.digest.matches(token)) fail(it.error) }
            fail(AccessError.UNAUTHENTICATED)
        }
        if (requiredScope !in current.scopes) fail(AccessError.FORBIDDEN)
        current.lastUsed = now
        return AuthenticatedClient(current.id)
    }

    fun memorySession(token: String): MemorySession {
        val client = authenticate(token, Scope.DEVICE_READ)
        return MemorySession(client.clientId) { scope -> authenticate(token, scope) }
    }

    @Synchronized
    fun revoke() {
        if (!stopped) reset(AccessError.REVOKED)
    }

    @Synchronized
    fun stop() {
        stopped = true
        reset(AccessError.REVOKED)
        ended = null
    }

    @Synchronized
    fun expire() {
        if (!stopped) refresh()
    }

    private fun refresh(): Long {
        if (stopped) fail(AccessError.SERVICE_STOPPED)
        val now = clock()
        val deadline = window?.deadline ?: candidate?.deadline
        if (deadline != null && now >= deadline) reset(AccessError.PAIRING_EXPIRED)
        session?.let {
            if (now >= it.deadline || now - it.lastUsed >= SESSION_IDLE_MS) reset(AccessError.SESSION_EXPIRED)
        }
        return now
    }

    private fun reset(reason: AccessError) {
        session?.let { ended = EndedSession(it.digest, reason) }
        window = null
        candidate = null
        session = null
        owner.value = if (stopped) OwnerState.Stopped else OwnerState.Ready
    }

    private fun secret(): String {
        val bytes = ByteArray(32)
        return try {
            random.nextBytes(bytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun ByteArray.matches(secret: String): Boolean = MessageDigest.isEqual(this, digest(secret))

    private fun digest(secret: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.US_ASCII))

    private fun fail(error: AccessError): Nothing = throw AccessFailure(error)
}
