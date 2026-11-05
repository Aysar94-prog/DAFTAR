package app.daftar.data.attachment

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DocumentEntity
import java.io.File
import java.util.UUID

/** No plaintext thumbnail cache. PDF random access uses a scoped file, deleted even on failure. */
class DocumentFiles(private val store:PrivateFileStore, private val cache:File) {
    fun copyVerified(doc:DocumentEntity,target:File) {
        check(store.verifyStored(doc.privateFileId,doc.sizeBytes,doc.sha256) is StoreResult.Ok)
        try {
            val stream=(store.openForRead(doc.privateFileId) as StoreResult.Ok).value
            stream.use { input -> target.outputStream().use { input.copyTo(it) } }
        } catch(e:Exception) { target.delete(); throw e }
    }
    fun image(doc:DocumentEntity,page:Int=0,max:Int=2048):Bitmap {
        check(store.verifyStored(doc.privateFileId,doc.sizeBytes,doc.sha256) is StoreResult.Ok)
        if(doc.mediaType=="application/pdf") {
            val dir=File(cache,"render").also { it.mkdirs() }
            val file=File(dir,"${UUID.randomUUID()}.pdf")
            try {
                copyVerified(doc,file)
                ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { renderer -> renderer.openPage(page.coerceIn(0,renderer.pageCount-1)).use { p ->
                        val ratio=minOf(1f,max.toFloat()/maxOf(p.width,p.height))
                        val bitmap=Bitmap.createBitmap(maxOf(1,(p.width*ratio).toInt()),maxOf(1,(p.height*ratio).toInt()),Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        p.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return bitmap
                    } }
                }
            } finally { file.delete() }
        }
        fun input()=(store.openForRead(doc.privateFileId) as StoreResult.Ok).value
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        input().use { BitmapFactory.decodeStream(it,null,bounds) }
        check(bounds.outWidth>0 && bounds.outHeight>0)
        val options=BitmapFactory.Options().apply { var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>max)sample*=2;inSampleSize=sample }
        return input().use { BitmapFactory.decodeStream(it,null,options) } ?: error("CORRUPT")
    }
    /** Only paths created by this component; committed unlinked documents are never orphans. */
    suspend fun maintain(db:AppDatabase,now:Long,startup:Boolean=false) {
        for(name in listOf("share","render")) File(cache,name).listFiles().orEmpty().filter { startup || now-it.lastModified()>=3_600_000L }.forEach { it.delete() }
        val activeStaging=db.importJobDao().unfinished().mapNotNull {it.stagingFileName}.toSet()
        store.stagingDir.listFiles().orEmpty().filter {it.name !in activeStaging && now-it.lastModified()>86_400_000L}.forEach {it.delete()}
        val owned=db.documentDao().allPrivateFileIds().toSet()+db.importJobDao().unfinished().mapNotNull { it.privateFileId }
        store.storeDir.listFiles().orEmpty().filter { it.name.substringBeforeLast('.') !in owned && now-it.lastModified()>86_400_000L }.forEach { store.delete(it.name) }
        db.documentDao().deleted().filter { db.documentDao().referenceCount(it.id)==0 }.forEach { store.delete(it.privateFileId) }
        db.importJobDao().deleteFinishedBefore(now-7*86_400_000L)
        store.captureDir.listFiles().orEmpty().filter { now-it.lastModified()>600_000L }.forEach { it.delete() }
    }
}
