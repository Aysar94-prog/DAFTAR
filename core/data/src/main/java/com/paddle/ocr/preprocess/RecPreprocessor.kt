// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.preprocess

import android.graphics.Bitmap
import kotlin.math.ceil

data class RecPreprocessResult(val tensorData: FloatArray, val shape: LongArray)

object RecPreprocessor {
    private const val HEIGHT = 48
    private const val MAX_WIDTH = 3200

    fun preprocessBatch(crops: List<Bitmap>): RecPreprocessResult {
        require(crops.isNotEmpty())
        val widths = crops.map { ceil(HEIGHT * it.width.toDouble() / it.height).toInt().coerceIn(1, MAX_WIDTH) }
        val maxWidth = widths.maxOrNull() ?: 1
        val channelSize = HEIGHT * maxWidth
        val output = FloatArray(crops.size * 3 * channelSize)
        crops.forEachIndexed { index, crop ->
            val resized = Bitmap.createScaledBitmap(crop, widths[index], HEIGHT, true)
            val pixels = IntArray(widths[index] * HEIGHT)
            resized.getPixels(pixels, 0, widths[index], 0, 0, widths[index], HEIGHT)
            if (resized !== crop) resized.recycle()
            val base = index * 3 * channelSize
            for (y in 0 until HEIGHT) for (x in 0 until widths[index]) {
                val px = pixels[y * widths[index] + x]
                val i = y * maxWidth + x
                // Match the demo's BGR-to-RGB, then planar channel normalization.
                output[base + i] = ((((px shr 16) and 255) / 127.5) - 1.0).toFloat()
                output[base + channelSize + i] = ((((px shr 8) and 255) / 127.5) - 1.0).toFloat()
                output[base + 2 * channelSize + i] = (((px and 255) / 127.5) - 1.0).toFloat()
            }
        }
        return RecPreprocessResult(output, longArrayOf(crops.size.toLong(), 3, HEIGHT.toLong(), maxWidth.toLong()))
    }
}
