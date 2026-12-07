package app.rianstudio.norvel.pairing

import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingAccessTest {
    private var now = 0L
    private val access = PairingAccess(UUID.randomUUID(), { now })

    @Test
    fun ownerApprovalIsBoundToOneCandidateAndClaim() {
        val code = open()
        val request = access.request(code)
        assertTrue(request.verification.matches(Regex("[0-9]{6}")))
        assertNull(access.claim(request.claim))
        assertError(AccessError.PAIRING_EXPIRED) { access.request(code) }
        assertError(AccessError.CONFLICT) { access.approve(UUID.randomUUID()) }
        assertError(AccessError.UNAUTHENTICATED) { access.claim("wrong") }
        access.approve(request.clientId)
        val grant = checkNotNull(access.claim(request.claim))
        assertEquals(setOf(Scope.DEVICE_READ), grant.scopes)
        assertEquals(request.clientId, access.authenticate(grant.token, Scope.DEVICE_READ).clientId)
        assertError(AccessError.PAIRING_EXPIRED) { access.claim(request.claim) }
        assertError(AccessError.FORBIDDEN) { access.authenticate(grant.token, Scope.MEMORY_WRITE) }
        assertError(AccessError.UNAUTHENTICATED) { access.authenticate("wrong", Scope.DEVICE_READ) }
    }

    @Test
    fun deadlinesAndFailedAttemptsClosePairingWindows() {
        val code = open()
        repeat(5) { assertError(AccessError.UNAUTHENTICATED) { access.request("wrong") } }
        assertError(AccessError.PAIRING_EXPIRED) { access.request(code) }

        val expiredCode = open()
        now += PAIRING_WINDOW_MS
        assertError(AccessError.PAIRING_EXPIRED) { access.request(expiredCode) }
        val request = access.request(open())
        access.approve(request.clientId)
        now += PAIRING_WINDOW_MS
        assertError(AccessError.PAIRING_EXPIRED) { access.claim(request.claim) }
    }

    @Test
    fun rejectionRevocationAndStopInvalidateCredentials() {
        val rejected = access.request(open())
        access.revoke()
        assertError(AccessError.PAIRING_EXPIRED) { access.claim(rejected.claim) }

        val old = pair()
        access.revoke()
        val active = pair()
        assertError(AccessError.REVOKED) { access.authenticate(old.token, Scope.DEVICE_READ) }
        access.authenticate(active.token, Scope.DEVICE_READ)
        access.stop()
        assertError(AccessError.SERVICE_STOPPED) { access.authenticate(active.token, Scope.DEVICE_READ) }
        val restarted = PairingAccess(access.deviceId, { now })
        assertError(AccessError.UNAUTHENTICATED) { restarted.authenticate(active.token, Scope.DEVICE_READ) }
    }

    @Test
    fun idleAndAbsoluteLimitsUseMonotonicTime() {
        val idle = pair()
        now += SESSION_IDLE_MS
        assertError(AccessError.SESSION_EXPIRED) { access.authenticate(idle.token, Scope.DEVICE_READ) }

        val active = pair()
        val started = now
        repeat(5) {
            now += 10 * 60_000L
            access.authenticate(active.token, Scope.DEVICE_READ)
        }
        now = started + SESSION_LIMIT_MS
        assertError(AccessError.SESSION_EXPIRED) { access.authenticate(active.token, Scope.DEVICE_READ) }
    }

    @Test
    fun concurrentAttemptsOnlyConsumeCredentialsOnce() {
        val code = open()
        val request = onlyWinner { access.request(code) }
        access.approve(request.clientId)
        onlyWinner { checkNotNull(access.claim(request.claim)) }
    }

    private fun open(): String {
        access.open()
        return (access.ownerState.value as OwnerState.Open).code
    }

    private fun pair(): SessionGrant {
        val request = access.request(open())
        access.approve(request.clientId)
        return checkNotNull(access.claim(request.claim))
    }

    private fun assertError(error: AccessError, action: () -> Unit) {
        assertEquals(error, assertThrows(AccessFailure::class.java) { action() }.error)
    }

    private fun <T : Any> onlyWinner(action: () -> T): T {
        val executor = Executors.newFixedThreadPool(4)
        return try {
            executor.invokeAll(List(4) {
                Callable {
                    try {
                        action()
                    } catch (failure: AccessFailure) {
                        assertEquals(AccessError.PAIRING_EXPIRED, failure.error)
                        null
                    }
                }
            }).mapNotNull { it.get(5, TimeUnit.SECONDS) }.single()
        } finally {
            executor.shutdownNow()
        }
    }
}
