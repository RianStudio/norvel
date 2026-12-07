package app.rianstudio.norvel.client

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceConnectionTest {
    @Test
    fun acceptsOnlyCanonicalPrivateDeviceOrigins() {
        assertEquals("https://192.168.1.8:18443", deviceOrigin(" https://192.168.1.8:18443/ ").toString())
        assertEquals("https://172.31.0.2:18443", deviceOrigin("https://172.31.0.2:18443").toString())
        for (origin in listOf("http://192.168.1.8:18443", "https://192.168.1.8", "https://192.168.01.8:18443",
            "https://192.168.1.8:18443/path", "https://192.168.1.8:18443/?token=x", "https://192.168.1.8:18443/#fragment",
            "https://user@192.168.1.8:18443", "https://127.0.0.1:18443", "https://8.8.8.8:18443",
            "https://172.32.0.2:18443", "https://example.test:18443")) {
            assertNull(origin, deviceOrigin(origin))
        }
    }

    @Test
    fun acceptsFullWidthSeparatorsFromTheKeyboardWithoutChangingDeviceConstraints() {
        assertEquals(
            "https://192.168.1.8:18443",
            deviceOrigin("HTTPS\uFF1A\uFF0F\uFF0F192.168.1.8\uFF1A18443").toString(),
        )
        for (origin in listOf(
            "HTTP\uFF1A\uFF0F\uFF0F192.168.1.8\uFF1A18443",
            "HTTPS\uFF1A\uFF0F\uFF0F8.8.8.8\uFF1A18443",
            "HTTPS\uFF1A\uFF0F\uFF0F192.168.1.8\uFF1A18444",
            "HTTPS\uFF1A\uFF0F\uFF0F192.168.1.8\uFF1A18443\uFF0Fpath",
        )) {
            assertNull(origin, deviceOrigin(origin))
        }
    }

    @Test
    fun validatesProtocolEnvelopeAndRevocation() {
        val failure = assertThrows(ProtocolFailure::class.java) {
            envelope(403, """{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}""".encodeToByteArray())
        }
        assertEquals("REVOKED", failure.code)
        for (body in listOf("""{"protocol_version":"1","ok":true,"result":{}}""",
            """{"protocol_version":1,"ok":true,"result":{}}[]""",
            """{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}""")) {
            assertThrows(ProtocolFailure::class.java) { envelope(200, body.encodeToByteArray()) }
        }
    }

    @Test
    fun bindsStatusAndGrantedScopesToTheApprovedSession() {
        val device = "00000000-0000-4000-8000-000000000001"
        val client = "00000000-0000-4000-8000-000000000002"
        val secret = "A".repeat(43)
        val approved = candidate(JsonParser.parseString(
            """{"device_id":"$device","client_id":"$client","verification":"012345","claim":"$secret"}""",
        ).asJsonObject)
        val status = JsonParser.parseString("""{"device_id":"$device","client_id":"$client","state":"ready"}""").asJsonObject
        validateStatus(200, status, approved)
        status.addProperty("client_id", device)
        assertThrows(ProtocolFailure::class.java) { validateStatus(200, status, approved) }
        assertEquals(setOf("device:read"), grant(JsonParser.parseString(
            """{"token":"$secret","scopes":["device:read"]}""",
        ).asJsonObject).scopes)
        assertThrows(ProtocolFailure::class.java) { grant(JsonParser.parseString(
            """{"token":"$secret","scopes":["memory:read"]}""",
        ).asJsonObject) }
    }

    @Test
    fun bindsMemoryResponseToTheCurrentRequest() {
        val body = """{"protocol_version":1,"ok":true,"request_id":"current","result":{"items":[],"next_cursor":null}}"""
            .encodeToByteArray()
        assertEquals(emptyList<MemoryRecord>(), memoryPage(envelope(200, body, "current")).records)
        assertThrows(ProtocolFailure::class.java) { envelope(200, body, "previous") }
    }

    @Test
    fun checksMemoryErrorRequestIdBeforeApplyingTheDeviceError() {
        val current = "10000000-0000-4000-8000-000000000001"
        val other = "10000000-0000-4000-8000-000000000002"
        fun conflict(id: String): String {
            val body = """{"protocol_version":1,"ok":false,"request_id":$id,"error":{"code":"CONFLICT"}}"""
            return assertThrows(ProtocolFailure::class.java) {
                envelope(409, body.encodeToByteArray(), current)
            }.code
        }
        assertEquals("CONFLICT", conflict("\"$current\""))
        assertEquals("INVALID_RESPONSE", conflict("\"$other\""))
        assertEquals("INVALID_RESPONSE", conflict("null"))
        assertEquals("INVALID_RESPONSE", conflict("12"))

        val beforeParsing = """{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}"""
        val failure = assertThrows(ProtocolFailure::class.java) {
            envelope(403, beforeParsing.encodeToByteArray(), current)
        }
        assertEquals("REVOKED", failure.code)
    }

    @Test
    fun rejectsAnInconsistentMemoryPageOrInvalidRecord() {
        val rows = (1..10).map { index ->
            val id = "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
            """{"memory_id":"$id","source_id":"$id","source_kind":"device","content":"sample","created_at":1234,"updated_at":1240,"revision":2}"""
        }
        val cursor = "opaque-next-page"
        fun page(items: List<String>, next: String?) = JsonParser.parseString(
            """{"items":[${items.joinToString()}],"next_cursor":${next?.let { "\"$it\"" } ?: "null"}}""",
        ).asJsonObject

        val valid = memoryPage(page(rows, cursor))
        assertEquals(cursor, valid.next)
        assertEquals(2, valid.records.last().revision)
        assertThrows(ProtocolFailure::class.java) { memoryPage(page(emptyList(), cursor)) }
        assertThrows(ProtocolFailure::class.java) { memoryPage(page(rows, "")) }
        assertThrows(ProtocolFailure::class.java) { memoryPage(page(rows.take(9) + rows.first(), null)) }
        assertThrows(ProtocolFailure::class.java) { memoryPage(page(rows + rows.last(), null)) }
        assertThrows(ProtocolFailure::class.java) {
            memoryPage(page(listOf(rows.last().replace("\"revision\":2", "\"revision\":0")), null))
        }
    }

    @Test
    fun mutationDraftRequiresValidUtf8AndFitsTheWireLimit() {
        assertEquals("sample", validMemoryDraft(" sample "))
        assertEquals("\u754c".repeat(1365), validMemoryDraft("\u754c".repeat(1365)))
        for (draft in listOf(" ", "\u754c".repeat(1366), "\uD800", "\u0001".repeat(4096))) {
            assertNull(validMemoryDraft(draft))
        }
    }

    @Test
    fun validatesReceiptsAndBindsDeleteToItsTarget() {
        val id = "00000000-0000-4000-8000-000000000001"
        val result = JsonParser.parseString(
            """{"memory_id":"$id","revision":2,"committed_at":1234,"state":"deleted"}""",
        ).asJsonObject
        val receipt = mutationReceipt(result, MemoryMutation.Delete(id))
        assertEquals(id, receipt.id)
        assertEquals(2, receipt.revision)
        assertEquals(true, receipt.deleted)
        assertEquals(true, mutationReceipt(result, MemoryMutation.Create("originally saved")).deleted)
        assertThrows(ProtocolFailure::class.java) {
            mutationReceipt(result, MemoryMutation.Delete("00000000-0000-4000-8000-000000000002"))
        }
        result.addProperty("state", "present")
        assertThrows(ProtocolFailure::class.java) { mutationReceipt(result, MemoryMutation.Delete(id)) }
    }

    @Test
    fun parsesSourceSearchCapabilityFlagOnMemoryPage() {
        val id = "00000000-0000-4000-8000-000000000001"
        val row = """{"memory_id":"$id","source_id":"$id","source_kind":"device","content":"sample","created_at":1234,"updated_at":1240,"revision":1}"""
        val enabled = memoryPage(JsonParser.parseString(
            """{"items":[$row],"next_cursor":null,"supports_search":true,"supports_source_search":true}""",
        ).asJsonObject)
        assertTrue(enabled.supportsSearch)
        assertTrue(enabled.supportsSourceSearch)

        val omitted = memoryPage(JsonParser.parseString(
            """{"items":[$row],"next_cursor":null,"supports_search":true}""",
        ).asJsonObject)
        assertTrue(omitted.supportsSearch)
        assertFalse(omitted.supportsSourceSearch)

        val malformedFlag = memoryPage(JsonParser.parseString(
            """{"items":[$row],"next_cursor":null,"supports_source_search":"yes"}""",
        ).asJsonObject)
        assertFalse(malformedFlag.supportsSourceSearch)
    }

    @Test
    fun validatesTaskSourcePagesAndRejectsMalformedCandidatesOrOffsets() {
        val rows = (1..10).map { index ->
            val id = "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
            """{"memory_id":"$id","revision":$index,"excerpt":"…snippet$index","related":${index > 2}}"""
        }
        val first = taskSourcePage(JsonParser.parseString(
            """{"items":[${rows.joinToString()}],"next_offset":10}""",
        ).asJsonObject, expectedOffset = 0, maxLimit = 10)
        assertEquals(10, first.items.size)
        assertEquals(10, first.nextOffset)
        assertFalse(first.items.first().related)
        assertTrue(first.items.last().related)

        val terminal = taskSourcePage(JsonParser.parseString(
            """{"items":[${rows.first()}],"next_offset":null}""",
        ).asJsonObject, expectedOffset = 10, maxLimit = 10)
        assertNull(terminal.nextOffset)
        assertEquals(1, terminal.items.size)

        val invalidPayloads = listOf(
            // Missing next_offset
            """{"items":[${rows.first()}]}""",
            // next_offset set on a partial page
            """{"items":[${rows.first()}],"next_offset":11}""",
            // next_offset does not equal expectedOffset + items.size
            """{"items":[${rows.joinToString()}],"next_offset":11}""",
            // Duplicate memory_id
            """{"items":[${rows.first()},${rows.first()}],"next_offset":null}""",
            // More items than maxLimit (11 items)
            """{"items":[${(rows + rows.first()).joinToString()}],"next_offset":null}""",
            // Non-boolean related
            """{"items":[${rows.first().replace("\"related\":false", "\"related\":0")}],"next_offset":null}""",
            // Blank excerpt
            """{"items":[${rows.first().replace("\"…snippet1\"", "\"   \"")}],"next_offset":null}""",
            // Invalid revision
            """{"items":[${rows.first().replace("\"revision\":1", "\"revision\":0")}],"next_offset":null}""",
        )
        for (payload in invalidPayloads) {
            assertThrows(payload, ProtocolFailure::class.java) {
                taskSourcePage(JsonParser.parseString(payload).asJsonObject, expectedOffset = 0, maxLimit = 10)
            }
        }
    }
}
