package app.rianstudio.norvel.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudKeyStoreTest {
    @Test
    fun roundTripsMultiProviderKeysSelectedAndVerifiedModelsAndFiltersInvalidEntries() {
        val initial = SavedCloudConfig(
            activeProvider = ModelProvider.OPENAI,
            autoEnable = true,
            keys = mapOf(
                ModelProvider.DEEPSEEK to "sk-deepseek-valid-1234",
                ModelProvider.GOOGLE_AI_STUDIO to "AIzaSyValidKey123456",
                ModelProvider.OPENAI to "sk-openai-valid-1234",
                ModelProvider.ANTHROPIC to "sk-ant-valid-1234",
            ),
            selectedModels = mapOf(
                ModelProvider.OPENAI to "gpt-4.1",
                ModelProvider.ANTHROPIC to "claude-opus-4-1",
                ModelProvider.DEEPSEEK to "../invalid-id",
            ),
            verifiedModels = mapOf(
                ModelProvider.OPENAI to listOf("gpt-4o-mini", "gpt-4.1", "../bad", "gpt-4.1"),
                ModelProvider.ANTHROPIC to listOf("claude-sonnet-4-5", "claude-opus-4-1"),
            ),
        )

        val encoded = encodeSavedCloudConfig(initial)
        val decoded = decodeSavedCloudConfig(encoded)
        assertEquals(ModelProvider.OPENAI, decoded.activeProvider)
        assertTrue(decoded.autoEnable)
        assertEquals("sk-deepseek-valid-1234", decoded.keys[ModelProvider.DEEPSEEK])
        assertEquals("AIzaSyValidKey123456", decoded.keys[ModelProvider.GOOGLE_AI_STUDIO])
        assertEquals("sk-openai-valid-1234", decoded.keys[ModelProvider.OPENAI])
        assertEquals("sk-ant-valid-1234", decoded.keys[ModelProvider.ANTHROPIC])
        assertEquals("gpt-4.1", decoded.selectedModelFor(ModelProvider.OPENAI))
        assertEquals("claude-opus-4-1", decoded.selectedModelFor(ModelProvider.ANTHROPIC))
        assertEquals("deepseek-flash", decoded.selectedModelFor(ModelProvider.DEEPSEEK))
        assertEquals(listOf("gpt-4o-mini", "gpt-4.1"), decoded.verifiedModelsFor(ModelProvider.OPENAI))
        assertEquals("gpt-4.1", decoded.activeModelId)

        // Legacy V1 payloads still decode cleanly with saved keys intact.
        val legacyV1 = """
            {"version":1,"activeProvider":"GOOGLE_AI_STUDIO","autoEnable":true,"keys":{"DEEPSEEK":"sk-ds-1","GOOGLE_AI_STUDIO":"AIza-1"}}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val decodedV1 = decodeSavedCloudConfig(legacyV1)
        assertEquals(ModelProvider.GOOGLE_AI_STUDIO, decodedV1.activeProvider)
        assertTrue(decodedV1.autoEnable)
        assertEquals("AIza-1", decodedV1.keys[ModelProvider.GOOGLE_AI_STUDIO])
        assertEquals(GEMINI_MODEL, decodedV1.selectedModelFor(ModelProvider.GOOGLE_AI_STUDIO))
        assertTrue(decodedV1.verifiedModelsFor(ModelProvider.GOOGLE_AI_STUDIO).isEmpty())

        // autoEnable is forced false if activeProvider has no saved key.
        val missingActive = SavedCloudConfig(
            activeProvider = ModelProvider.GOOGLE_AI_STUDIO,
            autoEnable = true,
            keys = mapOf(ModelProvider.DEEPSEEK to "sk-deepseek-valid-1234"),
        )
        val decodedMissing = decodeSavedCloudConfig(encodeSavedCloudConfig(missingActive))
        assertEquals(ModelProvider.GOOGLE_AI_STUDIO, decodedMissing.activeProvider)
        assertFalse(decodedMissing.autoEnable)

        // Corrupt payload safely returns empty config.
        val corrupt = decodeSavedCloudConfig("corrupt".toByteArray(Charsets.UTF_8))
        assertNull(corrupt.activeProvider)
        assertFalse(corrupt.autoEnable)
        assertTrue(corrupt.keys.isEmpty())
    }
}
