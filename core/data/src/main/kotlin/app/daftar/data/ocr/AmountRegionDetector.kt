package app.daftar.data.ocr

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class AmountRegion(val left: Int, val top: Int, val width: Int, val height: Int)

/** Finds the long cyan amount boxes used on common cheque layouts; callers retain full-page OCR as fallback. */
internal object AmountRegionDetector {
    fun detect(bitmap: Bitmap): AmountRegion? {
        if (bitmap.width < 120 || bitmap.height < 80) return null
        val scale = max(1, ceil(max(bitmap.width, bitmap.height) / 1280.0).toInt())
        val width = max(1, bitmap.width / scale)
        val height = max(1, bitmap.height / scale)
        val small = if (scale == 1) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, true)
        try {
            val pixels = IntArray(width * height)
            small.getPixels(pixels, 0, width, 0, 0, width, height)
            val mask = BooleanArray(pixels.size)
            for (i in pixels.indices) mask[i] = isCyanField(pixels[i])

            val queue = IntArray(mask.size)
            var best: AmountRegion? = null
            var bestArea = 0
            for (start in mask.indices) {
                if (!mask[start]) continue
                var head = 0
                var tail = 0
                queue[tail++] = start
                mask[start] = false
                var minX = start % width; var maxX = minX
                var minY = start / width; var maxY = minY
                while (head < tail) {
                    val index = queue[head++]
                    val x = index % width; val y = index / width
                    minX = min(minX, x); maxX = max(maxX, x)
                    minY = min(minY, y); maxY = max(maxY, y)
                    for (dy in -1..1) for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx; val ny = y + dy
                        if (nx !in 0 until width || ny !in 0 until height) continue
                        val next = ny * width + nx
                        if (mask[next]) { mask[next] = false; queue[tail++] = next }
                    }
                }
                val boxWidth = maxX - minX + 1
                val boxHeight = maxY - minY + 1
                val short = min(boxWidth, boxHeight)
                val long = max(boxWidth, boxHeight)
                val boxArea = boxWidth * boxHeight
                val ratio = long.toFloat() / short.coerceAtLeast(1)
                if (long >= 170 && short >= 34 && boxArea >= 6_500 && ratio in 3f..6f && boxArea > bestArea) {
                    bestArea = boxArea
                    val left = (minX * scale - 4).coerceAtLeast(0)
                    val top = (minY * scale - 4).coerceAtLeast(0)
                    val right = ((maxX + 1) * scale + 4).coerceAtMost(bitmap.width)
                    val bottom = ((maxY + 1) * scale + 4).coerceAtMost(bitmap.height)
                    best = AmountRegion(left, top, right - left, bottom - top)
                }
            }
            return best
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    private fun isCyanField(pixel: Int): Boolean {
        val red = Color.red(pixel); val green = Color.green(pixel); val blue = Color.blue(pixel)
        val max = max(red, max(green, blue)); val min = min(red, min(green, blue))
        if (max < 100 || max == min || max - min < 24) return false
        var hue = when (max) {
            red -> 60f * ((green - blue).toFloat() / (max - min))
            green -> 60f * ((blue - red).toFloat() / (max - min) + 2f)
            else -> 60f * ((red - green).toFloat() / (max - min) + 4f)
        }
        if (hue < 0f) hue += 360f
        return hue in 144f..224f
    }
}
