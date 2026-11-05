// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.postprocess

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal object PolygonUnclip {
    private const val EPS=1e-6
    fun unclip(points: List<PointF>, ratio: Float): List<PointF> {
        if(points.size<3)return points
        val area=abs(signedArea(points)); val perimeter=points.indices.sumOf{ i -> val a=points[i]; val b=points[(i+1)%points.size]; hypot((b.x-a.x).toDouble(),(b.y-a.y).toDouble()) }
        val distance=area*ratio/perimeter
        if(!distance.isFinite()||distance<=EPS)return points
        val clockwise=signedArea(points)>0
        val normals=points.indices.map { i -> val a=points[i];val b=points[(i+1)%points.size];val dx=b.x-a.x;val dy=b.y-a.y;val len=hypot(dx.toDouble(),dy.toDouble()); if(len<=EPS)return points; if(clockwise) PointF((dy/len).toFloat(),(-dx/len).toFloat()) else PointF((-dy/len).toFloat(),(dx/len).toFloat()) }
        val result=mutableListOf<PointF>()
        points.indices.forEach { i ->
            var start=atan2(normals[(i-1+normals.size)%normals.size].y.toDouble(),normals[(i-1+normals.size)%normals.size].x.toDouble())
            var end=atan2(normals[i].y.toDouble(),normals[i].x.toDouble())
            if(clockwise)while(end<start)end+=2*PI else while(end>start)end-=2*PI
            val stepAngle=2*acos((1-.25/distance).coerceIn(-1.0,1.0)).takeIf{it.isFinite()&&it>EPS}!!
            val steps=ceil(abs(end-start)/stepAngle).toInt().coerceAtLeast(1); val center=points[i]
            for(s in 0..steps){val a=start+(end-start)*s/steps;result.add(PointF((center.x+cos(a)*distance).toFloat(),(center.y+sin(a)*distance).toFloat()))}
        }
        return if(result.size>=3)result else points
    }
    private fun signedArea(p:List<PointF>):Double=p.indices.sumOf{i->val a=p[i];val b=p[(i+1)%p.size];a.x.toDouble()*b.y-b.x.toDouble()*a.y}/2
}
