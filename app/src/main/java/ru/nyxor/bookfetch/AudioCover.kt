package ru.nyxor.bookfetch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

internal object AudioCover {
    const val MAX_BYTES = AudioLimits.MAX_COVER_BYTES
    const val SIZE = 512
    fun fits(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height <= 16_000_000L

    fun dimensions(width: Int, height: Int): Pair<Int, Int> {
        require(fits(width,height))
        val scale = min(1.0, min(SIZE.toDouble()/width,SIZE.toDouble()/height))
        return (width*scale).roundToInt().coerceIn(1,SIZE) to
            (height*scale).roundToInt().coerceIn(1,SIZE)
    }

    /** Bounded source artwork, fitted into a white square like the server. */
    fun jpeg(bytes: ByteArray, target: File, check: () -> Unit): Boolean {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_BYTES) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if (!fits(bounds.outWidth,bounds.outHeight) ||
            bounds.outMimeType !in setOf("image/jpeg","image/png","image/webp")) return false
        val (w,h) = dimensions(bounds.outWidth,bounds.outHeight)
        var sample = 1
        while (maxOf(bounds.outWidth,bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
        check()
        val decoded = BitmapFactory.decodeByteArray(bytes,0,bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: return false
        try {
            check()
            val output = Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(output)
                canvas.drawColor(Color.WHITE)
                val left = (SIZE-w)/2
                val top = (SIZE-h)/2
                canvas.drawBitmap(decoded,null,Rect(left,top,left+w,top+h),Paint(Paint.FILTER_BITMAP_FLAG))
                check()
                val success = target.outputStream().use { output.compress(Bitmap.CompressFormat.JPEG,92,it) }
                check()
                return success && target.length() in 1..MAX_BYTES
            } finally { output.recycle() }
        } finally { decoded.recycle() }
    }
}
