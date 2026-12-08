package com.instantshare.app

import android.graphics.*
import android.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns one camera file into a finished, shareable JPEG plus a thumbnail. */
object PhotoEditor {

    class Options(
        val edit: Edit,
        val maxSize: Int,
        val quality: Int,
        val watermarkText: String,
        val logo: Bitmap?,
    )

    fun process(src: File, out: File, thumb: File, o: Options) {
        // 1. Decode at roughly the size we need (saves memory with 24+ MP files).
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0) throw IllegalArgumentException("Not a readable image")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= o.maxSize) sample *= 2
        val decoded = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw IllegalArgumentException("Could not decode image")

        // 2. Camera orientation + final size in one step.
        val m = Matrix()
        when (runCatching { ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
        }
        val scale = min(1f, o.maxSize.toFloat() / max(decoded.width, decoded.height))
        if (scale < 1f) m.postScale(scale, scale)
        val oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        if (oriented !== decoded) decoded.recycle()
        val w = oriented.width
        val h = oriented.height

        // 3. Colour edit with one colour matrix.
        val e = o.edit
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawBitmap(oriented, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(colorMatrix(e))
        })
        oriented.recycle()

        if (e.sharpen > 0f) sharpen(result, e.sharpen.coerceIn(0f, 3f))

        // 4. Overlays.
        if (e.vignette > 0f) {
            val a = (e.vignette.coerceIn(0f, 1f) * 0.85f * 255).roundToInt()
            val radius = 0.75f * kotlin.math.hypot(w.toFloat(), h.toFloat()) / kotlin.math.sqrt(2f)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
                shader = RadialGradient(w / 2f, h / 2f, radius,
                    intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(a, 0, 0, 0)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            })
        }
        o.logo?.let { logo ->
            val lw = (w * 0.16f)
            val lh = lw * logo.height / logo.width
            val pad = w * 0.025f
            canvas.drawBitmap(logo, null, RectF(pad, pad, pad + lw, pad + lh), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        if (o.watermarkText.isNotBlank()) {
            val size = max(18f, w * 0.028f)
            val pad = size * 0.9f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(230, 255, 255, 255)
                textSize = size
                textAlign = Paint.Align.RIGHT
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                setShadowLayer(size * 0.12f, 2f, 2f, Color.argb(110, 0, 0, 0))
            }
            canvas.drawText(o.watermarkText, w - pad, h - pad, paint)
        }

        // 5. Save.
        FileOutputStream(out).use { result.compress(Bitmap.CompressFormat.JPEG, o.quality, it) }
        val ts = 480f / max(w, h)
        val t = Bitmap.createScaledBitmap(result, (w * ts).roundToInt(), (h * ts).roundToInt(), true)
        FileOutputStream(thumb).use { t.compress(Bitmap.CompressFormat.JPEG, 78, it) }
        t.recycle()
        result.recycle()
    }

    private fun colorMatrix(e: Edit): ColorMatrix {
        val cm = ColorMatrix().apply { setSaturation(if (e.grayscale) 0f else e.saturation.coerceIn(0f, 3f)) }
        val b = e.brightness.coerceIn(0.3f, 2f)
        cm.postConcat(ColorMatrix().apply { setScale(b, b, b, 1f) })
        val c = e.contrast.coerceIn(0.5f, 2f)
        val warm = if (e.grayscale) 0f else e.warmth.coerceIn(-50f, 50f) / 250f
        val off = 128f * (1 - c)
        cm.postConcat(ColorMatrix(floatArrayOf(
            c * (1 + warm), 0f, 0f, 0f, off,
            0f, c, 0f, 0f, off,
            0f, 0f, c * (1 - warm), 0f, off,
            0f, 0f, 0f, 1f, 0f,
        )))
        return cm
    }

    /** Unsharp mask with a 3x3 box blur, done in place. */
    private fun sharpen(bmp: Bitmap, amount: Float) {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = px.copyOf()
        val k = (amount * 0.6f)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                var r = 0; var g = 0; var b = 0
                for (dy in -w..w step w) for (dx in -1..1) {
                    val p = px[i + dy + dx]
                    r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
                val p = px[i]
                val pr = (p shr 16) and 0xFF; val pg = (p shr 8) and 0xFF; val pb = p and 0xFF
                val nr = (pr + k * (pr - r / 9f)).roundToInt().coerceIn(0, 255)
                val ng = (pg + k * (pg - g / 9f)).roundToInt().coerceIn(0, 255)
                val nb = (pb + k * (pb - b / 9f)).roundToInt().coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        bmp.setPixels(out, 0, w, 0, 0, w, h)
    }
}
