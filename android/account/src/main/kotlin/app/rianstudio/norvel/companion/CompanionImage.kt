package app.rianstudio.norvel.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

internal const val MAX_COMPANION_IMAGE_RAW_BYTES = 320 * 1024
internal const val MAX_COMPANION_IMAGE_DIMENSION = 1_024
internal const val MAX_COMPANION_IMAGE_BASE64_CHARS = 450_000
internal const val DEFAULT_IMAGE_PROMPT = "Please take a look at this image."

internal data class CompanionImageAttachment(
    val mimeType: String,
    val base64Data: String,
    val width: Int,
    val height: Int,
    val rawBytes: Int,
)

private val ALLOWED_IMAGE_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")

internal fun validCompanionImagePayload(mimeType: String, base64Data: String): ByteArray? {
    if (mimeType !in ALLOWED_IMAGE_MIME_TYPES) return null
    if (base64Data.isBlank() || base64Data.length > MAX_COMPANION_IMAGE_BASE64_CHARS) return null
    val decoded = runCatching { Base64.getDecoder().decode(base64Data) }.getOrNull() ?: return null
    if (decoded.isEmpty() || decoded.size > MAX_COMPANION_IMAGE_RAW_BYTES) return null
    return decoded
}

internal fun formatStoredImageQuestion(question: String): String {
    val trimmed = question.trim()
    if (trimmed.isEmpty() || trimmed == DEFAULT_IMAGE_PROMPT) return "[Image]"
    val candidate = "[Image] $trimmed"
    if (candidate.toByteArray(Charsets.UTF_8).size <= MAX_COMPANION_PROMPT_BYTES) return candidate
    val prefix = "[Image] "
    val budget = MAX_COMPANION_PROMPT_BYTES - prefix.toByteArray(Charsets.UTF_8).size
    var used = 0
    var endIndex = 0
    while (endIndex < trimmed.length) {
        val codePoint = trimmed.codePointAt(endIndex)
        val charCount = Character.charCount(codePoint)
        val bytes = trimmed.substring(endIndex, endIndex + charCount).toByteArray(Charsets.UTF_8).size
        if (used + bytes > budget) break
        used += bytes
        endIndex += charCount
    }
    return if (endIndex > 0) prefix + trimmed.substring(0, endIndex) else "[Image]"
}

internal fun decodeCompanionImageThumbnail(attachment: CompanionImageAttachment): ImageBitmap? {
    val bytes = validCompanionImagePayload(attachment.mimeType, attachment.base64Data) ?: return null
    return try {
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    } finally {
        bytes.fill(0)
    }
}

private fun calculateSampleSize(width: Int, height: Int, maxDim: Int): Int {
    var sample = 1
    while (max(width / sample, height / sample) > maxDim * 2) {
        sample *= 2
    }
    return sample
}

private fun scaleWithinMaxDimension(source: Bitmap, maxDim: Int): Bitmap {
    val w = source.width
    val h = source.height
    if (w <= maxDim && h <= maxDim) return source
    val scale = maxDim.toFloat() / max(w, h).toFloat()
    val targetW = max(1, (w * scale).roundToInt())
    val targetH = max(1, (h * scale).roundToInt())
    return Bitmap.createScaledBitmap(source, targetW, targetH, true)
}

internal fun loadCompanionImage(context: Context, uri: Uri): CompanionImageAttachment? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, MAX_COMPANION_IMAGE_DIMENSION)
    }
    val decoded = resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, decodeOpts)
    } ?: return null

    var working: Bitmap = scaleWithinMaxDimension(decoded, MAX_COMPANION_IMAGE_DIMENSION)
    if (working !== decoded) decoded.recycle()

    val out = ByteArrayOutputStream()
    try {
        for (quality in intArrayOf(82, 68, 54, 42)) {
            out.reset()
            if (working.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= MAX_COMPANION_IMAGE_RAW_BYTES) {
                val bytes = out.toByteArray()
                val encoded = Base64.getEncoder().encodeToString(bytes)
                val w = working.width
                val h = working.height
                val size = bytes.size
                bytes.fill(0)
                return CompanionImageAttachment("image/jpeg", encoded, w, h, size)
            }
        }
        val smaller = scaleWithinMaxDimension(working, (MAX_COMPANION_IMAGE_DIMENSION * 0.75f).roundToInt())
        if (smaller !== working) {
            working.recycle()
            working = smaller
        }
        for (quality in intArrayOf(60, 45)) {
            out.reset()
            if (working.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= MAX_COMPANION_IMAGE_RAW_BYTES) {
                val bytes = out.toByteArray()
                val encoded = Base64.getEncoder().encodeToString(bytes)
                val w = working.width
                val h = working.height
                val size = bytes.size
                bytes.fill(0)
                return CompanionImageAttachment("image/jpeg", encoded, w, h, size)
            }
        }
        return null
    } finally {
        working.recycle()
    }
}
