package com.android.systemui.alaicapsule

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import java.util.WeakHashMap
import kotlin.math.max

/** A cover with the blurred backdrop and the light accent taken from it. */
class Art private constructor(val cover: Bitmap, val backdrop: Bitmap, val accent: Int) {

    companion object {
        private const val SIZE = 40
        private val cache = WeakHashMap<Bitmap, Art>()

        fun of(source: Bitmap): Art? {
            if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
            synchronized(cache) {
                cache[source]?.let { cached ->
                    if (!cached.cover.isRecycled && !cached.backdrop.isRecycled) return cached
                }
            }
            val built = runCatching {
                // Hardware bitmaps cannot be read back pixel by pixel.
                val readable =
                    if (source.config == Bitmap.Config.HARDWARE) {
                        source.copy(Bitmap.Config.ARGB_8888, false) ?: return@runCatching null
                    } else {
                        source
                    }
                if (readable.isRecycled || readable.width <= 0 || readable.height <= 0) {
                    return@runCatching null
                }
                val longest = max(readable.width, readable.height)
                val cover = if (longest > 640) {
                    val k = 640f / longest
                    Bitmap.createScaledBitmap(readable, max(1, (readable.width * k).toInt()), max(1, (readable.height * k).toInt()), true)
                } else readable

                val scaled = Bitmap.createScaledBitmap(cover, SIZE, SIZE, true)
                val small = scaled.copy(Bitmap.Config.ARGB_8888, true) ?: return@runCatching null
                if (scaled !== cover && scaled !== small && !scaled.isRecycled) scaled.recycle()
                val pixels = IntArray(SIZE * SIZE)
                small.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
                val accent = pickAccent(pixels)
                var blurred = pixels
                repeat(3) { blurred = blur(blurred, 5) }
                small.setPixels(blurred, 0, SIZE, 0, 0, SIZE, SIZE)
                Art(cover, small, accent)
            }.getOrNull() ?: return null
            synchronized(cache) { cache[source] = built }
            return built
        }

        /** Average of the pixels weighted by saturation, lifted until it reads on a dark card. */
        private fun pickAccent(pixels: IntArray): Int {
            val hsv = FloatArray(3)
            var r = 0f; var g = 0f; var b = 0f; var total = 0.001f
            for (p in pixels) {
                Color.colorToHSV(p, hsv)
                val w = hsv[1] * hsv[1] * hsv[2] + 0.01f
                r += Color.red(p) * w; g += Color.green(p) * w; b += Color.blue(p) * w; total += w
            }
            Color.colorToHSV(Color.rgb((r / total).toInt(), (g / total).toInt(), (b / total).toInt()), hsv)
            hsv[1] = hsv[1].coerceAtMost(0.45f)
            hsv[2] = 1f
            return Color.HSVToColor(hsv)
        }

        /** Separable box blur with clamped edges. */
        private fun blur(src: IntArray, radius: Int): IntArray {
            fun pass(input: IntArray, dx: Int, dy: Int) = IntArray(input.size) { i ->
                val x = i % SIZE; val y = i / SIZE
                var r = 0; var g = 0; var b = 0
                for (k in -radius..radius) {
                    val p = input[(y + k * dy).coerceIn(0, SIZE - 1) * SIZE + (x + k * dx).coerceIn(0, SIZE - 1)]
                    r += Color.red(p); g += Color.green(p); b += Color.blue(p)
                }
                val n = radius * 2 + 1
                Color.rgb(r / n, g / n, b / n)
            }
            return pass(pass(src, 1, 0), 0, 1)
        }
    }
}

fun Drawable.toBitmap(size: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val old = copyBounds()
    setBounds(0, 0, size, size)
    draw(Canvas(bitmap))
    bounds = old
    return bitmap
}
