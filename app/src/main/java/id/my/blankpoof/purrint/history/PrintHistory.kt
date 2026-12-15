package id.my.blankpoof.purrint.history

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.edit
import id.my.blankpoof.purrint.print.TextAlign
import id.my.blankpoof.purrint.print.TextSize
import id.my.blankpoof.purrint.print.TextStyle
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** One print as it was sent: its text, how the text was styled, and the image if there was one. */
data class HistoryEntry(
    val id: String,
    val text: String,
    val printedAt: Long,
    val style: TextStyle = TextStyle(),
    val cut: Boolean = false,
    /** File name of the saved source image under the history folder, or null for text only. */
    val image: String? = null,
    val imageWidthPercent: Int = 100,
    val dither: Boolean = false,
    val imageDarkness: Int = 0,
    val imageRotation: Int = 0,
    val qrText: String = "",
) {
    /** Whether reprinting [other] would put the same thing on paper; the time and id do not count. */
    fun sameContentAs(other: HistoryEntry): Boolean =
        text == other.text && style == other.style && cut == other.cut &&
            image == other.image && imageWidthPercent == other.imageWidthPercent &&
            dither == other.dither && imageDarkness == other.imageDarkness &&
            imageRotation == other.imageRotation && qrText == other.qrText
}

/**
 * Prints that have been made, newest first.
 *
 * Only a successful print is recorded - see MainActivity - so everything here is known to have come
 * out of the printer. The list is one JSON array in SharedPreferences. Images are PNG files in the
 * app's private storage, named by a hash of their content, so printing the same logo fifty times
 * stores it once; a file is deleted when no entry uses it any more.
 *
 * The **source** image is kept, not the one-bit result, so a restored entry can still have its width
 * or dither changed before printing again.
 */
class PrintHistory(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val imageDir = File(context.applicationContext.filesDir, IMAGE_DIR)

    fun all(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        // A corrupt store costs the history, not the app.
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { i -> fromJson(array.getJSONObject(i)) }
        }.getOrDefault(emptyList())
    }

    fun find(id: String): HistoryEntry? = all().firstOrNull { it.id == id }

    /**
     * Records a print. Writes the image file, so call it off the main thread.
     */
    fun add(
        text: String,
        style: TextStyle,
        cut: Boolean,
        image: Bitmap?,
        imageWidthPercent: Int,
        dither: Boolean,
        imageDarkness: Int = 0,
        imageRotation: Int = 0,
        qrText: String = "",
        now: Long = System.currentTimeMillis(),
    ) {
        val entry = HistoryEntry(
            id = UUID.randomUUID().toString(),
            text = text,
            printedAt = now,
            style = style,
            cut = cut,
            image = image?.let(::storeImage),
            imageWidthPercent = imageWidthPercent,
            dither = dither,
            imageDarkness = imageDarkness,
            imageRotation = imageRotation,
            qrText = qrText,
        )
        save(prepend(all(), entry))
    }

    fun remove(entry: HistoryEntry) {
        save(all().filterNot { it.id == entry.id })
    }

    fun clear() {
        save(emptyList())
    }

    /** The saved source image, full size, as a software bitmap `getPixels` can read. */
    fun loadImage(entry: HistoryEntry): Bitmap? {
        val file = entry.image?.let { File(imageDir, it) }?.takeIf { it.exists() } ?: return null
        return BitmapFactory.decodeFile(file.path)
    }

    /** A small copy for the list, decoded at a fraction of the size rather than scaled after. */
    fun thumbnail(entry: HistoryEntry, maxPx: Int): Bitmap? {
        val file = entry.image?.let { File(imageDir, it) }?.takeIf { it.exists() } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** Writes [bitmap] as PNG under its content hash, unless that exact image is already stored. */
    private fun storeImage(bitmap: Bitmap): String {
        val bytes = ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(32)
        val name = "$hash.png"
        imageDir.mkdirs()
        val file = File(imageDir, name)
        if (!file.exists()) file.writeBytes(bytes)
        return name
    }

    private fun save(entries: List<HistoryEntry>) {
        val array = JSONArray()
        entries.forEach { array.put(toJson(it)) }
        prefs.edit { putString(KEY_ENTRIES, array.toString()) }

        // Images no entry refers to any more: removed, cleared, or fallen off the end of the list.
        val used = entries.mapNotNull { it.image }.toSet()
        imageDir.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    private fun toJson(entry: HistoryEntry) = JSONObject()
        .put("id", entry.id)
        .put("text", entry.text)
        .put("printedAt", entry.printedAt)
        .put("align", entry.style.align.name)
        .put("size", entry.style.size.name)
        .put("bold", entry.style.bold)
        .put("cut", entry.cut)
        .put("image", entry.image ?: JSONObject.NULL)
        .put("imageWidth", entry.imageWidthPercent)
        .put("dither", entry.dither)
        .put("imageDarkness", entry.imageDarkness)
        .put("imageRotation", entry.imageRotation)
        .put("qrText", entry.qrText)

    /** Every field but the text is optional, so entries saved before styles were recorded still load. */
    private fun fromJson(item: JSONObject) = HistoryEntry(
        id = item.optString("id").ifEmpty { "legacy-${item.optLong("printedAt")}" },
        text = item.optString("text"),
        printedAt = item.optLong("printedAt"),
        style = TextStyle(
            align = enumOr(item.optString("align"), TextAlign.LEFT),
            bold = item.optBoolean("bold"),
            size = enumOr(item.optString("size"), TextSize.NORMAL),
        ),
        cut = item.optBoolean("cut"),
        image = if (item.isNull("image")) null else item.optString("image").ifEmpty { null },
        imageWidthPercent = item.optInt("imageWidth", 100),
        dither = item.optBoolean("dither"),
        imageDarkness = item.optInt("imageDarkness", 0),
        imageRotation = item.optInt("imageRotation", 0),
        qrText = item.optString("qrText", ""),
    )

    private inline fun <reified T : Enum<T>> enumOr(name: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    companion object {
        const val MAX_ENTRIES = 50

        private const val PREFS_NAME = "purrint_history"
        private const val KEY_ENTRIES = "entries"
        private const val IMAGE_DIR = "history_images"

        /**
         * [entry] on top of [entries]. Printing the same thing again moves it up rather than listing
         * it twice, and the oldest fall off past [max].
         */
        fun prepend(
            entries: List<HistoryEntry>,
            entry: HistoryEntry,
            max: Int = MAX_ENTRIES,
        ): List<HistoryEntry> =
            (listOf(entry) + entries.filterNot { it.sameContentAs(entry) }).take(max)
    }
}
