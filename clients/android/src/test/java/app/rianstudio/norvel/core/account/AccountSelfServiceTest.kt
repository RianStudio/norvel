package app.rianstudio.norvel.core.account

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSelfServiceTest {
    @Test
    fun parsesServiceConfigWithModernAndLegacyPayloads() {
        val modern = parseServiceConfig(
            JsonParser.parseString("""{"username":null,"csrf":"abc","signup_enabled":true,"invite_required":true}""")
                .asJsonObject,
        )
        assertTrue(modern.signupEnabled)
        assertTrue(modern.inviteRequired)

        val legacy = parseServiceConfig(
            JsonParser.parseString("""{"username":"owner","csrf":"abc"}""").asJsonObject,
        )
        assertFalse(legacy.signupEnabled)
        assertFalse(legacy.inviteRequired)
    }

    @Test
    fun validatesSignUpAndPasswordChangeInputs() {
        assertNotNull(validateSignUpInputs("ab", "strong-password-1", "strong-password-1", false, ""))
        assertNotNull(validateSignUpInputs("valid_user", "short", "short", false, ""))
        assertNotNull(validateSignUpInputs("valid_user", "strong-password-1", "strong-password-2", false, ""))
        assertNotNull(validateSignUpInputs("valid_user", "strong-password-1", "strong-password-1", true, "  "))
        assertNull(validateSignUpInputs("valid.user-1", "strong-password-1", "strong-password-1", true, "INVITE"))

        assertNotNull(validatePasswordChangeInputs("", "new-strong-password-1", "new-strong-password-1"))
        assertNotNull(validatePasswordChangeInputs("old-strong-pw", "short", "short"))
        assertNotNull(validatePasswordChangeInputs("old-strong-pw", "old-strong-pw", "old-strong-pw"))
        assertNotNull(validatePasswordChangeInputs("old-strong-pw", "new-strong-password-1", "new-strong-password-2"))
        assertNull(validatePasswordChangeInputs("old-strong-pw", "new-strong-password-1", "new-strong-password-1"))
    }

    @Test
    fun mapsServerErrorCodesToActionableEnglishMessages() {
        assertTrue(accountErrorMessage(403, "SIGNUP_DISABLED").contains("Self-service sign-up is disabled"))
        assertTrue(accountErrorMessage(403, "INVALID_INVITE_CODE").contains("Invalid invite code"))
        assertTrue(accountErrorMessage(400, "INVALID_USERNAME").contains("3–32"))
        assertTrue(accountErrorMessage(409, "USERNAME_TAKEN").contains("already taken"))
        assertTrue(accountErrorMessage(400, "WEAK_PASSWORD").contains("12 characters"))
        assertTrue(accountErrorMessage(400, "PASSWORD_UNCHANGED").contains("same"))
        assertTrue(accountErrorMessage(401, "INVALID_CREDENTIALS").contains("Incorrect username or password"))
        assertEquals("Too many attempts. Please try again later.", accountErrorMessage(429, "TRY_LATER"))
    }
}
