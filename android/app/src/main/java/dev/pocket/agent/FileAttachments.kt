package dev.pocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale

/** One file the owner picked, ready to travel with a message. */
data class PendingAttachment(
    val name: String,
    val mime: String,
    val kind: String,
    val bytes: ByteArray
)

/**
 * Reading, shrinking and naming the files the owner attaches to a bot message.
 *
 * A phone camera image is many megabytes; a model reads a smaller one just as well. Images are
 * therefore turned into a JPEG of at most 1024 pixels on the long side, at quality 80. Video and
 * audio are not changed, so they have a limit and a clear message instead.
 */
object FileAttachments {
    const val MAX_IMAGE_BYTES = 10L * 1024 * 1024
    const val MAX_VIDEO_BYTES = 25L * 1024 * 1024
    const val MAX_AUDIO_BYTES = 15L * 1024 * 1024
    const val MAX_DOCUMENT_BYTES = 15L * 1024 * 1024
    const val MAX_TEXT_BYTES = 4L * 1024 * 1024
    const val MAX_FILES = 10
    const val IMAGE_EDGE = 1024
    const val IMAGE_QUALITY = 80

    /** The MIME types the picker shows. */
    @JvmStatic
    fun pickerTypes(): Array<String> = arrayOf(
        "image/*",
        "video/*",
        "audio/*",
        "application/pdf",
        "text/*",
        "application/rtf",
        "application/msword",
        "application/vnd.ms-excel",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/zip"
    )

    /** What a file is, from its MIME type and then from its name. */
    @JvmStatic
    fun kindOf(name: String, mime: String): String {
        val type = mime.lowercase(Locale.ROOT)
        val lower = name.lowercase(Locale.ROOT)
        if (type.startsWith("image/")) return "image"
        if (type.startsWith("video/")) return "video"
        if (type.startsWith("audio/")) return "audio"
        if (type == "application/pdf" || lower.endsWith(".pdf")) return "pdf"
        if (type.startsWith("text/") || TEXT_EXTENSIONS.any { lower.endsWith(it) }) return "text"
        return "document"
    }

    private val TEXT_EXTENSIONS = listOf(
        ".txt", ".md", ".markdown", ".json", ".yml", ".yaml", ".toml", ".ini", ".csv", ".tsv",
        ".js", ".mjs", ".jsx", ".ts", ".tsx", ".java", ".kt", ".kts", ".py", ".rb", ".go", ".rs",
        ".c", ".h", ".cpp", ".hpp", ".cs", ".php", ".swift", ".sh", ".sql", ".html", ".css",
        ".scss", ".xml", ".svg", ".vue", ".svelte", ".gradle", ".properties", ".log", ".diff", ".patch"
    )

    /** The name a resolver reports, or the last part of the URI. */
    @JvmStatic
    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) {
                    val value = cursor.getString(index)
                    if (!value.isNullOrBlank()) return value
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
    }

    /** The size a resolver reports, or -1 when it does not say. */
    private fun declaredSize(context: Context, uri: Uri): Long {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) return cursor.getLong(index)
            }
        } catch (_: Exception) {
        }
        return -1
    }

    /**
     * Reads one picked file and prepares it for a message.
     *
     * A file that is too large is refused here, with the reason in the message, before anything
     * is sent. The limits are the same ones the backend enforces.
     */
    @JvmStatic
    fun read(context: Context, uri: Uri): PendingAttachment {
        val name = displayName(context, uri)
        val mime = context.contentResolver.getType(uri) ?: ""
        val kind = kindOf(name, mime)
        val limit = when (kind) {
            "image" -> MAX_IMAGE_BYTES
            "video" -> MAX_VIDEO_BYTES
            "audio" -> MAX_AUDIO_BYTES
            "text" -> MAX_TEXT_BYTES
            else -> MAX_DOCUMENT_BYTES
        }
        val declared = declaredSize(context, uri)
        if (declared > limit) throw IllegalArgumentException(tooLarge(kind, limit))
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(chunk)
                if (read <= 0) break
                total += read
                if (total > limit) throw IllegalArgumentException(tooLarge(kind, limit))
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: throw IllegalArgumentException("This file could not be read")
        if (raw.isEmpty()) throw IllegalArgumentException("This file is empty")
        if (kind != "image") return PendingAttachment(name, mime.ifEmpty { mimeFor(kind, name) }, kind, raw)
        // An image is shrunk to what a model reads well, and a format every model accepts.
        val shrunk = compressImage(raw)
            ?: return PendingAttachment(name, mime.ifEmpty { "image/jpeg" }, kind, raw)
        val base = name.substringBeforeLast('.', name).ifBlank { "image" }
        return PendingAttachment("$base.jpg", "image/jpeg", "image", shrunk)
    }

    private fun tooLarge(kind: String, limit: Long): String {
        val megabytes = limit / (1024 * 1024)
        return when (kind) {
            "video" -> "This video is larger than $megabytes MB. Pick a shorter clip, or send a link to it."
            "audio" -> "This audio file is larger than $megabytes MB. Pick a shorter recording."
            "image" -> "This image is larger than $megabytes MB."
            else -> "This file is larger than $megabytes MB."
        }
    }

    private fun mimeFor(kind: String, name: String): String = when (kind) {
        "image" -> "image/jpeg"
        "video" -> "video/mp4"
        "audio" -> "audio/mpeg"
        "pdf" -> "application/pdf"
        "text" -> "text/plain"
        else -> "application/octet-stream"
    }

    /** A JPEG of at most [IMAGE_EDGE] pixels on its long side, at [IMAGE_QUALITY]. */
    @JvmStatic
    fun compressImage(raw: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > IMAGE_EDGE * 2 || bounds.outHeight / sample > IMAGE_EDGE * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        val scaled = if (longest <= IMAGE_EDGE) decoded else {
            val ratio = IMAGE_EDGE.toFloat() / longest
            Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).toInt().coerceAtLeast(1), (decoded.height * ratio).toInt().coerceAtLeast(1), true)
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, IMAGE_QUALITY, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    /**
     * A captured screen as a message attachment.
     *
     * It takes the same JPEG path as a picked picture: [compressImage] does the scaling and the
     * compression, so a screenshot and a photo reach the bot in one shape.
     */
    @JvmStatic
    @JvmOverloads
    fun fromBitmap(bitmap: Bitmap, name: String = "screenshot"): PendingAttachment? {
        val raw = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, raw)) return null
        val bytes = compressImage(raw.toByteArray()) ?: return null
        return PendingAttachment("$name.jpg", "image/jpeg", "image", bytes)
    }

    /** The attachments of a message, in the shape the backend reads. */
    @JvmStatic
    fun toJson(files: List<PendingAttachment>): JSONArray {
        val list = JSONArray()
        for (file in files) {
            val item = JSONObject()
            item.put("name", file.name)
            item.put("mime", file.mime)
            item.put("kind", file.kind)
            item.put("size", file.bytes.size)
            item.put("data", Base64.encodeToString(file.bytes, Base64.NO_WRAP))
            list.put(item)
        }
        return list
    }
}
