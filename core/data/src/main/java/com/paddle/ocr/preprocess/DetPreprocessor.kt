// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.preprocess

import android.graphics.Bitmap
import kotlin.math.roundToInt

data class DetPreprocessResult(val tensorData: FloatArray, val shape: LongArray, val originalH: Int, val originalW: Int)

object DetPreprocessor {
    private val mean = doubleArrayOf(0.485, 0.456, 0.406)
    private val std = doubleArrayOf(0.229, 0.224, 0.225)

    fun preprocess(bitmap: Bitmap, limitSideLen: Int, limitType: String, maxSideLimit: Int, imgMode: String): DetPreprocessResult {
        val h = bitmap.height
        val w = bitmap.width
        var ratio = when (limitType.lowercase()) {
            "max" -> if (maxOf(h, w) > limitSideLen) limitSideLen.toDouble() / maxOf(h, w) else 1.0
            "min" -> if (minOf(h, w) < limitSideLen) limitSideLen.toDouble() / minOf(h, w) else 1.0
            "resize_long" -> limitSideLen.toDouble() / maxOf(h, w)
            else -> error("Unsupported detector limit type")
        }
        var outH = (h * ratio).toInt()
        var outW = (w * ratio).toInt()
        if (maxOf(outH, outW) > maxSideLimit) {
            ratio = maxSideLimit.toDouble() / maxOf(outH, outW)
            outH = (outH * ratio).toInt(); outW = (outW * ratio).toInt()
        }
        fun round32(v: Int) = maxOf(((v / 32.0).roundToInt() * 32), 32)
        outH = round32(outH); outW = round32(outW)
        val scaled = Bitmap.createScaledBitmap(bitmap, outW, outH, true)
        val pixels = IntArray(outW * outH)
        scaled.getPixels(pixels, 0, outW, 0, 0, outW, outH)
        if (scaled !== bitmap) scaled.recycle()
        val channelSize = outH * outW
        val tensor = FloatArray(3 * channelSize)
        val rgb = imgMode.uppercase() == "RGB"
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = ((px shr 16) and 255) / 255.0
            val g = ((px shr 8) and 255) / 255.0
            val b = (px and 255) / 255.0
            val c0 = if (rgb) r else b
            val c2 = if (rgb) b else r
            tensor[i] = ((c0 - mean[0]) / std[0]).toFloat()
            tensor[channelSize + i] = ((g - mean[1]) / std[1]).toFloat()
            tensor[2 * channelSize + i] = ((c2 - mean[2]) / std[2]).toFloat()
        }
        return DetPreprocessResult(tensor, longArrayOf(1, 3, outH.toLong(), outW.toLong()), h, w)
    }
}
