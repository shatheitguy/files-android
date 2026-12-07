package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Image info and clean-up: read metadata (camera, date, location…), remove it, compress, resize and convert.
 * Removing metadata from JPEG and PNG is lossless (the picture data is copied untouched).
 */
object ImageTools {
    enum class Format(val label: String, val ext: String, val mime: String) {
        Jpg("JPG", "jpg", "image/jpeg"), Png("PNG", "png", "image/png"), Webp("WEBP", "webp", "image/webp"),
    }

    class Info(val rows: List<Pair<String, String>>, val width: Int, val height: Int, val hasMetadata: Boolean, val hasLocation: Boolean)

    class Output(val bytes: ByteArray, val format: Format)

    /** Kinds of image these tools can work on. */
    fun supports(mime: String, ext: String): Boolean =
        mime in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif") ||
            ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif")

    fun formatOf(mime: String, ext: String): Format? = when {
        mime == "image/jpeg" || ext == "jpg" || ext == "jpeg" -> Format.Jpg
        mime == "image/png" || ext == "png" -> Format.Png
        mime == "image/webp" || ext == "webp" -> Format.Webp
        else -> null
    }

    private fun bytes(ctx: Context, uri: Uri): ByteArray =
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Couldn't read the image.")

    // ---------- Reading ----------

    fun info(ctx: Context, uri: Uri): Info {
        val data = bytes(ctx, uri)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        val exif = runCatching { ExifInterface(data.inputStream()) }.getOrNull()
        val rows = ArrayList<Pair<String, String>>()
        var w = o.outWidth
        var h = o.outHeight
        if (exif != null) {
            if (w <= 0) w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            if (h <= 0) h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        }
        fun add(label: String, v: String?) { if (!v.isNullOrBlank()) rows += label to v.trim() }
        var hasLoc = false
        if (exif != null) {
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
            add("Camera", listOfNotNull(make, model?.removePrefix(make ?: "")?.trim()).filter { it.isNotEmpty() }.joinToString(" "))
            if (Build.VERSION.SDK_INT >= 24) add("Lens", exif.getAttribute("LensModel"))
            val taken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            add("Taken", taken?.let { t ->
                runCatching {
                    val d = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(t)!!
                    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(d)
                }.getOrDefault(t)
            })
            exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { add("Aperture", "ƒ/" + fmt(it)) }
            exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let {
                add("Shutter", if (it < 1) "1/${(1 / it).roundToInt()} s" else "${fmt(it)} s")
            }
            (exif.getAttribute("PhotographicSensitivity") ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS))?.let { add("ISO", it) }
            exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { add("Focal Length", "${fmt(it)} mm") }
            exif.getAttribute(ExifInterface.TAG_FLASH)?.toIntOrNull()?.let { add("Flash", if (it and 1 == 1) "Fired" else "Off") }
            exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE)?.toIntOrNull()?.let { add("White Balance", if (it == 0) "Auto" else "Manual") }
            val ll = FloatArray(2)
            @Suppress("DEPRECATION")
            if (exif.getLatLong(ll)) {
                hasLoc = true
                add("Location", "%.5f, %.5f".format(Locale.US, ll[0], ll[1]))
                exif.getAltitude(Double.NaN).takeIf { !it.isNaN() }?.let { add("Altitude", "${it.roundToInt()} m") }
            }
            add("Software", exif.getAttribute(ExifInterface.TAG_SOFTWARE))
            add("Artist", exif.getAttribute(ExifInterface.TAG_ARTIST))
            add("Copyright", exif.getAttribute(ExifInterface.TAG_COPYRIGHT))
            add("Description", exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
            exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0).takeIf { it > 1 }?.let { add("Orientation", orientationName(it)) }
        }
        val any = rows.isNotEmpty() || hasExtraMetadata(data)
        val head = ArrayList<Pair<String, String>>()
        if (w > 0 && h > 0) {
            head += "Dimensions" to "$w × $h"
            head += "Megapixels" to fmt(w.toDouble() * h / 1_000_000.0) + " MP"
        }
        return Info(head + rows, w, h, any, hasLoc)
    }

    private fun orientationName(o: Int) = when (o) {
        3 -> "Rotated 180°"; 6 -> "Rotated 90°"; 8 -> "Rotated 270°"; 2, 4, 5, 7 -> "Mirrored"; else -> "Normal"
    }

    private fun fmt(d: Double): String = if (d == d.toLong().toDouble()) d.toLong().toString() else "%.1f".format(Locale.US, d)

    /** Text chunks in PNGs, XMP or comments in JPEGs: metadata that ExifInterface doesn't list. */
    private fun hasExtraMetadata(b: ByteArray): Boolean = when {
        isJpeg(b) -> jpegSegments(b).any { (m, _) -> m in 0xE1..0xEF && m != 0xE2 || m == 0xFE }
        isPng(b) -> pngChunks(b).any { it in dropPng }
        else -> false
    }

    // ---------- Removing metadata ----------

    /**
     * The same picture with no metadata. JPEG and PNG keep every pixel as it was; a rotated JPEG is turned
     * upright first so it still shows the right way round. Other kinds are re-saved (HEIC becomes JPG).
     */
    fun clean(ctx: Context, uri: Uri, mime: String, ext: String): Output {
        val data = bytes(ctx, uri)
        if (isJpeg(data)) {
            val orient = runCatching { ExifInterface(data.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
            if (orient <= 1) stripJpeg(data)?.let { return Output(it, Format.Jpg) }
            return Output(encode(decode(ctx, uri, null), Format.Jpg, 95), Format.Jpg)
        }
        if (isPng(data)) stripPng(data)?.let { return Output(it, Format.Png) }
        val f = formatOf(mime, ext) ?: Format.Jpg
        return Output(encode(decode(ctx, uri, null), f, 95), f)
    }

    // ---------- Compress / resize / convert ----------

    /** Re-saves the image. [longEdge] shrinks it so its longer side is at most that many pixels. Never keeps metadata. */
    fun export(ctx: Context, uri: Uri, format: Format, quality: Int, longEdge: Int?): Output =
        Output(encode(decode(ctx, uri, longEdge), format, quality), format)

    private fun decode(ctx: Context, uri: Uri, longEdge: Int?): Bitmap {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        return ImageDecoder.decodeBitmap(src) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = false
            val w = info.size.width
            val h = info.size.height
            val big = max(w, h)
            if (longEdge != null && big > longEdge) {
                val s = longEdge.toFloat() / big
                d.setTargetSize(max(1, (w * s).roundToInt()), max(1, (h * s).roundToInt()))
            }
        }
    }

    private fun encode(bmp: Bitmap, f: Format, quality: Int): ByteArray {
        // JPEG has no transparency: put transparent pixels on white instead of black.
        val src = if (f == Format.Jpg && bmp.hasAlpha()) {
            Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).also { out ->
                android.graphics.Canvas(out).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
            }
        } else bmp
        val fmt = when (f) {
            Format.Jpg -> Bitmap.CompressFormat.JPEG
            Format.Png -> Bitmap.CompressFormat.PNG
            @Suppress("DEPRECATION")
            Format.Webp -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        }
        val out = ByteArrayOutputStream()
        check(src.compress(fmt, quality.coerceIn(1, 100), out)) { "Couldn't save the image." }
        if (src !== bmp) src.recycle()
        bmp.recycle()
        return out.toByteArray()
    }

    // ---------- JPEG / PNG structure ----------

    private fun isJpeg(b: ByteArray) = b.size > 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
    private val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private fun isPng(b: ByteArray) = b.size > 8 && (0 until 8).all { b[it] == pngSig[it] }

    /** (marker, start offset) of each JPEG header segment before the picture data. */
    private fun jpegSegments(b: ByteArray): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 2
        while (i + 3 < b.size) {
            if (b[i] != 0xFF.toByte()) break
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xDA || m == 0xD9) break
            if (m in 0xD0..0xD7 || m == 0x01) { i += 2; continue }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (len < 2) break
            out += m to i
            i += 2 + len
        }
        return out
    }

    private fun isIcc(b: ByteArray, at: Int): Boolean {
        val tag = "ICC_PROFILE".toByteArray()
        return at + 4 + tag.size <= b.size && tag.indices.all { b[at + 4 + it] == tag[it] }
    }

    /** Copies the JPEG without EXIF, XMP, maker notes and comments. The colour profile and picture stay. */
    private fun stripJpeg(b: ByteArray): ByteArray? = runCatching {
        val out = ByteArrayOutputStream(b.size)
        out.write(0xFF); out.write(0xD8)
        var i = 2
        while (i + 3 < b.size) {
            if (b[i] != 0xFF.toByte()) return null
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xDA) { out.write(b, i, b.size - i); return out.toByteArray() }
            if (m == 0xD9) { out.write(b, i, 2); return out.toByteArray() }
            if (m in 0xD0..0xD7 || m == 0x01) { out.write(b, i, 2); i += 2; continue }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > b.size) return null
            val drop = (m in 0xE1..0xEF && !(m == 0xE2 && isIcc(b, i))) || m == 0xFE
            if (!drop) out.write(b, i, 2 + len)
            i += 2 + len
        }
        null
    }.getOrNull()

    private val dropPng = setOf("tEXt", "zTXt", "iTXt", "eXIf", "tIME")

    private fun pngChunks(b: ByteArray): List<String> {
        val out = ArrayList<String>()
        var i = 8
        while (i + 8 <= b.size) {
            val len = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            val type = String(b, i + 4, 4, Charsets.US_ASCII)
            out += type
            if (len < 0) break
            i += 12 + len
            if (type == "IEND") break
        }
        return out
    }

    /** Copies the PNG without its text, date and EXIF chunks. */
    private fun stripPng(b: ByteArray): ByteArray? = runCatching {
        val out = ByteArrayOutputStream(b.size)
        out.write(b, 0, 8)
        var i = 8
        while (i + 12 <= b.size) {
            val len = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (len < 0 || i + 12 + len > b.size) return null
            val type = String(b, i + 4, 4, Charsets.US_ASCII)
            if (type !in dropPng) out.write(b, i, 12 + len)
            i += 12 + len
            if (type == "IEND") return out.toByteArray()
        }
        null
    }.getOrNull()
}
