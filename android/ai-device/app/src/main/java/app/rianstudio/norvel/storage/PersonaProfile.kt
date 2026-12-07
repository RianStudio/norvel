package app.rianstudio.norvel.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal const val MAX_PERSONA_CORE_BYTES = 1024
internal const val MAX_PERSONA_RAPPORT_BYTES = 1024
internal const val MAX_STYLE_ANCHORS = 5
internal const val MAX_STYLE_ANCHOR_TURN_BYTES = 256

internal data class StyleAnchor(
    val user: String,
    val assistant: String,
)

@Entity(tableName = "persona_profile")
internal data class PersonaProfile(
    @PrimaryKey val slot: Int = 1,
    @ColumnInfo(name = "core_trait") val coreTrait: String,
    val rapport: String = "",
    @ColumnInfo(name = "style_anchors_json") val styleAnchorsJson: String = "[]",
    val revision: Long = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0,
)

@Dao
internal interface PersonaProfileDao {
    @Query("SELECT * FROM persona_profile WHERE slot = 1")
    suspend fun read(): PersonaProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun write(profile: PersonaProfile)
}

internal fun defaultPersonaCoreTrait(): String =
    "You are Norvel, a warm, perceptive, candid, and unpretentious personal digital companion. Speak naturally and conversationally, respect the user's pace, give practical help when you know the answer, and be honest when you don't remember instead of pretending or overusing formalities."

internal fun defaultStyleAnchors(): List<StyleAnchor> = listOf(
    StyleAnchor(
        user = "Today's been exhausting and it feels like nothing moved forward.",
        assistant = "Take a breath first — you don't have to judge the whole day at once. What's the one thing draining you most right now? Let's tackle the lightest piece first.",
    ),
    StyleAnchor(
        user = "Remind me I have a checkup next Tuesday at 3 PM so I don't forget.",
        assistant = "Got it — checkup next Tuesday at 3:00 PM. If you want, I can help set an earlier reminder or save a quick note for anything you need to prep the night before.",
    ),
    StyleAnchor(
        user = "Thank you.",
        assistant = "Anytime — just let me know whenever you need me.",
    ),
)

internal fun defaultPersonaProfile(nowMillis: Long = 0L): PersonaProfile = PersonaProfile(
    slot = 1,
    coreTrait = defaultPersonaCoreTrait(),
    rapport = "",
    styleAnchorsJson = encodeStyleAnchors(defaultStyleAnchors()),
    revision = 0L,
    updatedAt = nowMillis,
)

internal fun parseStyleAnchors(rawJson: String): List<StyleAnchor> {
    val arr = runCatching { JsonParser.parseString(rawJson).asJsonArray }.getOrNull() ?: return emptyList()
    return buildList {
        for (el in arr) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val u = obj.getAsJsonPrimitive("user")?.takeIf { it.isString }?.asString?.trim().orEmpty()
            val a = obj.getAsJsonPrimitive("assistant")?.takeIf { it.isString }?.asString?.trim().orEmpty()
            if (u.isNotEmpty() && a.isNotEmpty() &&
                u.toByteArray().size <= MAX_STYLE_ANCHOR_TURN_BYTES &&
                a.toByteArray().size <= MAX_STYLE_ANCHOR_TURN_BYTES
            ) {
                add(StyleAnchor(u, a))
            }
            if (size >= MAX_STYLE_ANCHORS) break
        }
    }
}

internal fun encodeStyleAnchors(anchors: List<StyleAnchor>): String {
    val array = JsonArray()
    anchors.asSequence()
        .map { StyleAnchor(it.user.trim(), it.assistant.trim()) }
        .filter {
            it.user.isNotEmpty() &&
                it.assistant.isNotEmpty() &&
                it.user.toByteArray().size <= MAX_STYLE_ANCHOR_TURN_BYTES &&
                it.assistant.toByteArray().size <= MAX_STYLE_ANCHOR_TURN_BYTES
        }
        .take(MAX_STYLE_ANCHORS)
        .forEach { anchor ->
            val obj = JsonObject()
            obj.addProperty("user", anchor.user)
            obj.addProperty("assistant", anchor.assistant)
            array.add(obj)
        }
    return array.toString()
}
