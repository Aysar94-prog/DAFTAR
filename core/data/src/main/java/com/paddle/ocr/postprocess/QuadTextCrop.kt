// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.postprocess

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import com.paddle.ocr.model.OCRBox
import kotlin.math.hypot
import kotlin.math.max

object QuadTextCrop {
    private const val VERTICAL_CROP_RATIO = 1.5
    fun crop(src: Bitmap, box: OCRBox): Bitmap {
        val p = box.points
        val topLeft = p.minBy { it.x + it.y }
        val bottomRight = p.maxBy { it.x + it.y }
        val topRight = p.minBy { it.y - it.x }
        val bottomLeft = p.maxBy { it.y - it.x }
        val width = max(hypot((topRight.x-topLeft.x).toDouble(), (topRight.y-topLeft.y).toDouble()), hypot((bottomRight.x-bottomLeft.x).toDouble(), (bottomRight.y-bottomLeft.y).toDouble())).toInt().coerceAtLeast(1)
        val height = max(hypot((bottomLeft.x-topLeft.x).toDouble(), (bottomLeft.y-topLeft.y).toDouble()), hypot((bottomRight.x-topRight.x).toDouble(), (bottomRight.y-topRight.y).toDouble())).toInt().coerceAtLeast(1)
        val crop = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val matrix = Matrix()
        val srcPts = floatArrayOf(topLeft.x,topLeft.y, topRight.x,topRight.y, bottomRight.x,bottomRight.y, bottomLeft.x,bottomLeft.y)
        val dstPts = floatArrayOf(0f,0f, width.toFloat(),0f, width.toFloat(),height.toFloat(), 0f,height.toFloat())
        matrix.setPolyToPoly(srcPts,0,dstPts,0,4)
        Canvas(crop).drawBitmap(src,matrix,Paint(Paint.FILTER_BITMAP_FLAG))
        if (height.toDouble()/width >= VERTICAL_CROP_RATIO) {
            val rotated=Bitmap.createBitmap(crop,0,0,crop.width,crop.height,Matrix().apply{postRotate(270f)},true)
            crop.recycle()
            return rotated
        }
        return crop
    }
}
