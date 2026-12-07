package app.rianstudio.norvel.core.account

import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountSessionStoreTest {
    private fun sampleCookie(expiresAt: Long): Cookie = Cookie.Builder()
        .name("sessionid")
        .value("opaque-session-value")
        .expiresAt(expiresAt)
        .hostOnlyDomain("accounts.example.com")
        .path("/")
        .secure()
        .httpOnly()
        .build()

    @Test
    fun roundTripsRetainedLoginAndRejectsExpiredWrongOriginAndCorruptData() {
        val now = 1_764_000_000_000L
        val origin = "https://accounts.example.com/"
        val login = RetainedLogin(
            origin = origin,
            username = "Rian",
            cookies = listOf(sampleCookie(now + 3_600_000L)),
            previousKey = "pub-key-1",
        )

        val encoded = encodeRetainedLogin(login)
        val decoded = decodeRetainedLogin(encoded, "https://accounts.example.com", nowMillis = now)
        assertEquals(origin, decoded?.origin)
        assertEquals("Rian", decoded?.username)
        assertEquals("pub-key-1", decoded?.previousKey)
        assertEquals(1, decoded?.cookies?.size)
        assertEquals("sessionid", decoded?.cookies?.single()?.name)
        assertEquals("opaque-session-value", decoded?.cookies?.single()?.value)

        // Wrong origin is rejected.
        assertNull(decodeRetainedLogin(encoded, "https://other.example:18443/", nowMillis = now))

        // Expired session cookies are filtered out so empty session returns null.
        assertNull(decodeRetainedLogin(encoded, origin, nowMillis = now + 7_200_000L))

        // Corrupt JSON is rejected safely.
        assertNull(decodeRetainedLogin("{not-json".toByteArray(Charsets.UTF_8), origin, nowMillis = now))
    }
}
