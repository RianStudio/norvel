package app.rianstudio.norvel.chat

import com.google.gson.JsonParser
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.companion.DEFAULT_IMAGE_PROMPT
import app.rianstudio.norvel.companion.Exchange
import app.rianstudio.norvel.companion.MAX_COMPANION_IMAGE_RAW_BYTES
import app.rianstudio.norvel.companion.formatStoredImageQuestion
import app.rianstudio.norvel.companion.validCompanionImagePayload

class CompanionImageTest {
    @Test
    fun validCompanionImagePayloadAcceptsAllowedMimeAndRejectsInvalidOrOversized() {
        val sample = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        assertNotNull(validCompanionImagePayload("image/jpeg", sample))
        assertNotNull(validCompanionImagePayload("image/png", sample))
        assertNotNull(validCompanionImagePayload("image/webp", sample))

        assertNull(validCompanionImagePayload("image/gif", sample))
        assertNull(validCompanionImagePayload("image/jpeg", ""))
        assertNull(validCompanionImagePayload("image/jpeg", "not!base64"))

        val oversized = Base64.getEncoder().encodeToString(ByteArray(MAX_COMPANION_IMAGE_RAW_BYTES + 1) { 7 })
        assertNull(validCompanionImagePayload("image/jpeg", oversized))
    }

    @Test
    fun formatStoredImageQuestionSummarizesWithoutStoringImageBytes() {
        assertEquals("[图片]", formatStoredImageQuestion(""))
        assertEquals("[图片]", formatStoredImageQuestion(DEFAULT_IMAGE_PROMPT))
        assertEquals("[图片] 看看这是什么植物", formatStoredImageQuestion("  看看这是什么植物 "))
    }

    @Test
    fun buildCompanionContextAttachesImageOnlyToCurrentUserTurn() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 11, 26, 19, 30, 0, 0, zone).toInstant().toEpochMilli()
        val img = ModelImage("image/jpeg", Base64.getEncoder().encodeToString(byteArrayOf(9, 8, 7)))
        val messages = buildCompanionContext(
            instruction = "指令",
            summary = "背景",
            recent = listOf(Exchange("t-1", "上一句", "上一答", at = now - 60_000L)),
            prompt = "帮我看下这张图",
            nowMillis = now,
            zoneId = zone,
            includeTurnAnchor = true,
            currentImage = img,
        )

        assertTrue(messages.dropLast(1).all { it.images.isEmpty() })
        val last = messages.last()
        assertEquals("user", last.role)
        assertEquals("帮我看下这张图", last.content)
        assertEquals(listOf(img), last.images)
    }

    @Test
    fun geminiChatSerializesInlineDataPartAlongWithPromptText() {
        val b64 = Base64.getEncoder().encodeToString(byteArrayOf(11, 22, 33))
        val method = GeminiChat::class.java.getDeclaredMethod("request", String::class.java, List::class.java)
        method.isAccessible = true
        val req = method.invoke(
            GeminiChat(OkHttpClient()),
            "fixture-key",
            listOf(
                ModelMessage("system", "Persona"),
                ModelMessage("user", "看图", listOf(ModelImage("image/jpeg", b64))),
            ),
        ) as Request
        val buf = okio.Buffer()
        req.body!!.writeTo(buf)
        val payload = JsonParser.parseString(buf.readUtf8()).asJsonObject
        val parts = payload.getAsJsonArray("contents")[0].asJsonObject.getAsJsonArray("parts")
        assertEquals(2, parts.size())
        assertEquals("看图", parts[0].asJsonObject["text"].asString)
        val inlineData = parts[1].asJsonObject.getAsJsonObject("inlineData")
        assertEquals("image/jpeg", inlineData["mimeType"].asString)
        assertEquals(b64, inlineData["data"].asString)
    }
}
