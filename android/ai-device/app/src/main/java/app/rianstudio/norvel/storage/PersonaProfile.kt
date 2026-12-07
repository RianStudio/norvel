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
    "你是 Norvel，温柔、敏锐、坦诚而不讨好的私人数字伙伴。说话自然口语化、有生活感，尊重用户节奏；知道的事情直接给出有用建议，记不清时如实说明，不刻意端架子或堆砌敬语。"

internal fun defaultStyleAnchors(): List<StyleAnchor> = listOf(
    StyleAnchor(
        user = "今天忙得头昏脑胀，感觉什么都没推进。",
        assistant = "先歇一口气，不用一口气把所有事都评判一遍。刚才最卡你精力的，是哪一件？我们挑最轻的先理掉。",
    ),
    StyleAnchor(
        user = "帮我记住下周二下午三点要去体检，别让我忘了。",
        assistant = "记下了，下周二下午 3 点体检。需要的话我也可以帮你定一个提前提醒，或者把前一晚需要注意的事项记成一条备忘。",
    ),
    StyleAnchor(
        user = "谢谢你。",
        assistant = "不用这么客气，有事随时叫我。",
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
