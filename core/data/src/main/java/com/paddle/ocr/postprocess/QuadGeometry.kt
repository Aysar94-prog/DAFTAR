// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.postprocess

import android.graphics.PointF

internal object QuadGeometry {
    fun orderMinAreaRectPoints(points:Array<PointF>):List<PointF>{
        val sorted=points.sortedWith(compareBy<PointF>{it.y}.thenBy{it.x})
        val top=sorted.take(2).sortedBy{it.x};val bottom=sorted.takeLast(2).sortedByDescending{it.x}
        return listOf(top[0],top[1],bottom[0],bottom[1])
    }
    fun minAreaRect(points:List<PointF>):List<PointF>{
        if(points.size<3)return rectangle(points)
        var best=Double.POSITIVE_INFINITY;var result:List<PointF>?=null
        for(i in points.indices){val a=points[i];val b=points[(i+1)%points.size];if(a.x==b.x&&a.y==b.y)continue;val angle=kotlin.math.atan2((b.y-a.y).toDouble(),(b.x-a.x).toDouble());val c=kotlin.math.cos(angle);val s=kotlin.math.sin(angle)
            val u=points.map{it.x*c+it.y*s};val v=points.map{-it.x*s+it.y*c};val minU=u.min();val maxU=u.max();val minV=v.min();val maxV=v.max();val area=(maxU-minU)*(maxV-minV)
            if(area<best){best=area;result=listOf(PointF((minU*c-minV*s).toFloat(),(minU*s+minV*c).toFloat()),PointF((maxU*c-minV*s).toFloat(),(maxU*s+minV*c).toFloat()),PointF((maxU*c-maxV*s).toFloat(),(maxU*s+maxV*c).toFloat()),PointF((minU*c-maxV*s).toFloat(),(minU*s+maxV*c).toFloat()))}
        }
        return result?:rectangle(points)
    }
    private fun rectangle(p:List<PointF>):List<PointF>{val l=p.minOf{it.x};val r=p.maxOf{it.x};val t=p.minOf{it.y};val b=p.maxOf{it.y};return listOf(PointF(l,t),PointF(r,t),PointF(r,b),PointF(l,b))}
}
