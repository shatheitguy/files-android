package com.files.shatheitguy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** Signatures the user drew once and can reuse, like iPhone Markup. */
object Signatures {
    private fun dir(ctx: Context) = File(ctx.filesDir, "signatures").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.extension == "png" }?.sortedBy { it.name } ?: emptyList()

    fun load(f: File): Bitmap? = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()

    fun add(ctx: Context, bmp: Bitmap): File {
        val f = File(dir(ctx), "${System.currentTimeMillis()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    fun remove(f: File) { f.delete() }
}

enum class Stamp(val label: String, val color: Int, val dated: Boolean = false) {
    Approved("APPROVED", 0xFF1E9E4A.toInt()),
    Rejected("REJECTED", 0xFFD93025.toInt()),
    Draft("DRAFT", 0xFF6E6E73.toInt()),
    Confidential("CONFIDENTIAL", 0xFFD93025.toInt()),
    Paid("PAID", 0xFF1E9E4A.toInt()),
    Final("FINAL", 0xFF0A6CFF.toInt()),
    Received("RECEIVED", 0xFF0A6CFF.toInt(), dated = true),
    Reviewed("REVIEWED", 0xFF0A6CFF.toInt(), dated = true),
    Signed("SIGNED", 0xFF1E9E4A.toInt(), dated = true),
    Today("", 0xFF0A6CFF.toInt(), dated = true);

    /** Draws the stamp as a bordered rubber-stamp style image. */
    fun bitmap(): Bitmap {
        val date = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date()).uppercase(Locale.getDefault())
        val main = if (this == Today) date else label
        val sub = if (dated && this != Today) date else null
        val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = this@Stamp.color; typeface = bold; textSize = 96f; letterSpacing = 0.08f; textAlign = Paint.Align.CENTER
        }
        val small = Paint(big).apply { textSize = 44f; letterSpacing = 0.05f }
        val padX = 52f
        val padY = 34f
        val stroke = 10f
        val textW = max(big.measureText(main), sub?.let { small.measureText(it) } ?: 0f)
        val mainBase = padY + 96f * 0.73f
        val subBase = mainBase + 26f + 44f * 0.73f
        val w = (textW + padX * 2).toInt()
        val h = ((if (sub != null) subBase else mainBase) + padY).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@Stamp.color; style = Paint.Style.STROKE; strokeWidth = stroke }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@Stamp.color; alpha = 22 }
        val r = RectF(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2)
        cv.drawRoundRect(r, 26f, 26f, fill)
        cv.drawRoundRect(r, 26f, 26f, border)
        cv.drawText(main, w / 2f, mainBase, big)
        if (sub != null) cv.drawText(sub, w / 2f, subBase, small)
        return bmp
    }
}
