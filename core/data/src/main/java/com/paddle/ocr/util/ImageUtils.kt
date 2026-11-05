// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.util

import android.graphics.Bitmap
import kotlin.math.roundToInt

object ImageUtils {
    fun resizeToMultipleOf32(src: Bitmap, limitSideLen: Int, limitType: String, maxSideLimit: Int): Bitmap {
        val h = src.height; val w = src.width
        var ratio = when (limitType.lowercase()) {
            "max" -> if (maxOf(h, w) > limitSideLen) limitSideLen.toDouble() / maxOf(h, w) else 1.0
            "min" -> if (minOf(h, w) < limitSideLen) limitSideLen.toDouble() / minOf(h, w) else 1.0
            "resize_long" -> limitSideLen.toDouble() / maxOf(h, w)
            else -> error("Unsupported detector limit type")
        }
        var nh = (h * ratio).toInt(); var nw = (w * ratio).toInt()
        if (maxOf(nh, nw) > maxSideLimit) { ratio = maxSideLimit.toDouble() / maxOf(nh, nw); nh = (nh * ratio).toInt(); nw = (nw * ratio).toInt() }
        nh = maxOf((nh / 32.0).roundToInt() * 32, 32); nw = maxOf((nw / 32.0).roundToInt() * 32, 32)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
