// Copyright (c) 2026 PaddlePaddle Authors. All Rights Reserved.
// Licensed under the Apache License, Version 2.0.
package com.paddle.ocr.postprocess

import android.graphics.PointF
import com.paddle.ocr.model.OCRBox
import com.paddle.ocr.util.MathUtils

object DBPostProcessor {
    private const val MIN_SIZE_BEFORE_UNCLIP=3f
    private const val MIN_SIZE_AFTER_UNCLIP=5f

    fun process(pred:FloatArray,predShape:LongArray,thresh:Float,boxThresh:Float,unclipRatio:Float,maxCandidates:Int,useDilation:Boolean,scoreMode:String,boxType:String,originalH:Int,originalW:Int):List<OCRBox>{
        require(boxType=="quad")
        val h=predShape[2].toInt();val w=predShape[3].toInt();val sx=originalW.toDouble()/w;val sy=originalH.toDouble()/h
        val mask=BooleanArray(h*w){pred[it]>thresh};if(useDilation){val copy=mask.copyOf();for(y in 1 until h-1)for(x in 1 until w-1){val i=y*w+x;if(!copy[i]&&(copy[i-w]||copy[i+w]||copy[i-1]||copy[i+1]))mask[i]=true}}
        val seen=BooleanArray(mask.size);val boxes=mutableListOf<OCRBox>();val queue=IntArray(mask.size)
        for(start in mask.indices){if(!mask[start]||seen[start])continue;var head=0;var tail=0;queue[tail++]=start;seen[start]=true;var minX=w;var minY=h;var maxX=0;var maxY=0;val component=ArrayList<Int>()
            while(head<tail){val i=queue[head++];component.add(i);val x=i%w;val y=i/w;minX=minOf(minX,x);maxX=maxOf(maxX,x);minY=minOf(minY,y);maxY=maxOf(maxY,y)
                val ns=intArrayOf(if(x>0)i-1 else -1,if(x+1<w)i+1 else -1,if(y>0)i-w else -1,if(y+1<h)i+w else -1)
                for(n in ns)if(n>=0&&mask[n]&&!seen[n]){seen[n]=true;queue[tail++]=n}
            }
            if(boxes.size>=maxCandidates)break
            // Drop isolated threshold noise; connected text strokes form multi-pixel components.
            if(component.size < 9) continue
            val boundary=component.filter{i->val x=i%w;val y=i/w;x==0||y==0||x==w-1||y==h-1||!mask.getOrElse(i-1){false}||!mask.getOrElse(i+1){false}||!mask.getOrElse(i-w){false}||!mask.getOrElse(i+w){false}}
            val points=boundary.map{PointF((it%w).toFloat(),(it/w).toFloat())}
            val rect=QuadGeometry.minAreaRect(points);val rw=dist(rect[0],rect[1]);val rh=dist(rect[1],rect[2]);if(minOf(rw,rh)<MIN_SIZE_BEFORE_UNCLIP)continue
            val score=component.map{pred[it].toDouble()}.average().toFloat()
            if(score<boxThresh)continue
            val expanded=PolygonUnclip.unclip(rect,unclipRatio);val expandedRect=QuadGeometry.minAreaRect(expanded);val ew=dist(expandedRect[0],expandedRect[1]);val eh=dist(expandedRect[1],expandedRect[2]);if(minOf(ew,eh)<MIN_SIZE_AFTER_UNCLIP)continue
            val scaled=QuadGeometry.orderMinAreaRectPoints(expandedRect.toTypedArray()).map{PointF(MathUtils.roundHalfToEven(it.x*sx).coerceIn(0,originalW).toFloat(),MathUtils.roundHalfToEven(it.y*sy).coerceIn(0,originalH).toFloat())}
            if(dist(scaled[0],scaled[1])>3&&dist(scaled[0],scaled[3])>3)boxes+=OCRBox(scaled)
        }
        return boxes
    }
    private fun dist(a:PointF,b:PointF)=kotlin.math.hypot((a.x-b.x).toDouble(),(a.y-b.y).toDouble()).toFloat()
}
