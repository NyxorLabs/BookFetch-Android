package ru.nyxor.bookfetch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException

/** Local conversion of an ordinary, validated archive. No network, external tools or image extraction.
 * JPEG DCT streams are copied byte for byte; PNG pixels are encoded as lossless Flate RGB on white.
 * The ZIP's page order is preserved. Output remains private until structural readback succeeds. */
object ComicPdf {
    private const val MAX_PNG_PIXELS = 8_000_000L
    private data class ImageSpec(val width: Int, val height: Int, val colors: Int, val jpeg: Boolean, val orientation: Int = 1)

    private fun jpegSpec(zip: ZipFile, entry: ZipEntry): ImageSpec {
        val spec = DataInputStream(zip.getInputStream(entry).buffered()).use { input ->
            if(input.readUnsignedShort()!=0xffd8) throw EpubFailure("pdf_unsupported")
            while(true) {
                if(input.readUnsignedByte()!=0xff) throw EpubFailure("pdf_unsupported")
                var marker=input.readUnsignedByte()
                while(marker==0xff) marker=input.readUnsignedByte()
                if(marker==0xda || marker==0xd9 || marker==0x00) throw EpubFailure("pdf_unsupported")
                val len=input.readUnsignedShort()
                if(len<2) throw EpubFailure("pdf_unsupported")
                if(marker in setOf(0xc0,0xc1,0xc2)) {
                    if(len<8 || input.readUnsignedByte()!=8) throw EpubFailure("pdf_unsupported")
                    val h=input.readUnsignedShort()
                    val w=input.readUnsignedShort()
                    val c=input.readUnsignedByte()
                    if(w<=0 || h<=0 || c !in setOf(1,3) || w.toLong()*h>32_000_000L || len!=8+3*c)
                        throw EpubFailure("pdf_unsupported")
                    return@use ImageSpec(w,h,c,true)
                }
                var remaining=len-2
                while(remaining>0) {
                    val skipped=input.skipBytes(remaining)
                    if(skipped<=0) throw EpubFailure("pdf_unsupported")
                    remaining-=skipped
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw EpubFailure("pdf_unsupported")
        }
        val orientation=zip.getInputStream(entry).use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL)
        }.let { if(it in 1..8) it else 1 }
        return spec.copy(orientation=orientation)
    }

    private fun spec(zip: ZipFile, entry: ZipEntry): ImageSpec {
        if(entry.name.substringAfterLast('.').lowercase(Locale.ROOT) in setOf("jpg","jpeg")) return jpegSpec(zip,entry)
        if(!entry.name.endsWith(".png",true)) throw EpubFailure("pdf_unsupported")
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it,null,opts) }
        if(opts.outWidth !in 1..32768 || opts.outHeight !in 1..32768 || opts.outWidth.toLong()*opts.outHeight>MAX_PNG_PIXELS)
            throw EpubFailure("pdf_unsupported")
        return ImageSpec(opts.outWidth,opts.outHeight,3,false)
    }

    private fun number(x: Double): String = String.format(Locale.ROOT,"%.4f",x)
    private fun hexText(s: String): String = "<FEFF"+s.take(4000).toByteArray(Charsets.UTF_16BE)
        .joinToString("") { "%02X".format(Locale.ROOT,it.toInt() and 255) }+">"

    private class Writer(private val out: RandomAccessFile, count: Int) {
        private val offsets=LongArray(count+1)
        // No arbitrary output size quota. Classic PDF xref rows below
        // have a 10-digit offset field; refuse unrepresentable offsets.
        fun ascii(s: String) { out.writeBytes(s) }
        fun bytes(b: ByteArray, off: Int=0, size: Int=b.size) { out.write(b,off,size) }
        fun pos()=out.filePointer
        fun begin(id: Int) {
            check(id in 1 until offsets.size && offsets[id]==0L)
            offsets[id]=pos()
            ascii("$id 0 obj\n")
        }
        fun end()=ascii("\nendobj\n")
        fun obj(id: Int, value: String) { begin(id); ascii(value); end() }
        fun finish() {
            val xref=pos()
            ascii("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
            for(i in 1 until offsets.size) {
                if(offsets[i] !in 1..9_999_999_999L) throw EpubFailure("pdf_unsupported")
                ascii(String.format(Locale.ROOT,"%010d 00000 n \n",offsets[i]))
            }
            ascii("trailer\n<< /Size ${offsets.size} /Root 1 0 R /Info 3 0 R >>\nstartxref\n$xref\n%%EOF\n")
        }
    }

    private fun writePng(zip: ZipFile, entry: ZipEntry, spec: ImageSpec, writer: Writer, check: ()->Unit) {
        val opts=BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888; inScaled=false }
        val bitmap=zip.getInputStream(entry).use { BitmapFactory.decodeStream(it,null,opts) }
            ?: throw EpubFailure("pdf_invalid")
        try {
            if(bitmap.width!=spec.width || bitmap.height!=spec.height) throw EpubFailure("pdf_invalid")
            val pixels=IntArray(spec.width)
            val row=ByteArray(spec.width*3)
            val deflater=Deflater(6)
            try {
                DeflaterOutputStream(object: OutputStream() {
                    override fun write(b: Int) { writer.bytes(byteArrayOf(b.toByte())) }
                    override fun write(b: ByteArray, off: Int, len: Int) { writer.bytes(b,off,len) }
                },deflater,32768).use { stream ->
                    for(y in 0 until spec.height) {
                        check()
                        bitmap.getPixels(pixels,0,spec.width,0,y,spec.width,1)
                        for(x in pixels.indices) {
                            val p=pixels[x]
                            val a=p ushr 24
                            for(c in 0..2) {
                                val v=(p ushr (16-8*c)) and 255
                                row[x*3+c]=((v*a+255*(255-a)+127)/255).toByte()
                            }
                        }
                        stream.write(row)
                    }
                }
            } finally { deflater.end() }
        } finally { bitmap.recycle() }
    }

    suspend fun prepare(file: File, details: EpubDetails, fallbackTitle: String,
        check: ()->Unit, progress: suspend (Int,Int)->Unit, verify: suspend ()->Unit = {}): PreparedBook {
        val output=File(file.parentFile,file.name+".pdf.part")
        var success=false
        try {
            if(output.exists() && !output.delete()) throw EpubFailure("pdf_invalid")
            val expected=CbzArchive.validate(file,check)
            ZipFile(file).use { zip ->
                val pages=CbzArchive.pageEntries(zip,check)
                if(pages.size!=expected) throw EpubFailure("pdf_invalid")
                val title=details.title.ifBlank { fallbackTitle }
                val authors=details.authors.joinToString(", ")
                RandomAccessFile(output,"rw").use { raw ->
                    raw.setLength(0)
                    val w=Writer(raw,3+4*pages.size)
                    w.ascii("%PDF-1.4\n")
                    w.bytes(byteArrayOf(37,0xe2.toByte(),0xe3.toByte(),0xcf.toByte(),0xd3.toByte(),10))
                    w.obj(1,"<< /Type /Catalog /Pages 2 0 R >>")
                    w.obj(2,"<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${4+it*4} 0 R" }}] >>")
                    w.obj(3,"<< /Title ${hexText(title)} /Author ${hexText(authors)} /Subject ${hexText(details.annotation)} /Creator (BookFetch) >>")
                    progress(0,pages.size)
                    for((i,entry) in pages.withIndex()) {
                        check()
                        val s=spec(zip,entry)
                        val scale=minOf(1.0,1440.0/maxOf(s.width,s.height))
                        val x=s.width*scale
                        val y=s.height*scale
                        val rotated=s.orientation in 5..8
                        val pageW=if(rotated) y else x
                        val pageH=if(rotated) x else y
                        val matrix=when(s.orientation) {
                            2 -> doubleArrayOf(-x,0.0,0.0,y,x,0.0)
                            3 -> doubleArrayOf(-x,0.0,0.0,-y,x,y)
                            4 -> doubleArrayOf(x,0.0,0.0,-y,0.0,y)
                            5 -> doubleArrayOf(0.0,-x,-y,0.0,y,x)
                            6 -> doubleArrayOf(0.0,-x,y,0.0,0.0,x)
                            7 -> doubleArrayOf(0.0,x,y,0.0,0.0,0.0)
                            8 -> doubleArrayOf(0.0,x,-y,0.0,y,0.0)
                            else -> doubleArrayOf(x,0.0,0.0,y,0.0,0.0)
                        }
                        val p=4+i*4
                        w.obj(p,"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${number(pageW)} ${number(pageH)}] /Resources << /XObject << /Im0 ${p+1} 0 R >> >> /Contents ${p+2} 0 R >>")
                        w.begin(p+1)
                        w.ascii("<< /Type /XObject /Subtype /Image /Width ${s.width} /Height ${s.height} /ColorSpace ${if(s.colors==1) "/DeviceGray" else "/DeviceRGB"} /BitsPerComponent 8 /Filter ${if(s.jpeg) "/DCTDecode" else "/FlateDecode"} /Length ${p+3} 0 R >>\nstream\n")
                        val start=w.pos()
                        if(s.jpeg) {
                            zip.getInputStream(entry).use { input ->
                                val buffer=ByteArray(65536)
                                while(true) {
                                    check()
                                    val n=input.read(buffer)
                                    if(n<0) break
                                    w.bytes(buffer,0,n)
                                }
                            }
                            if(w.pos()-start!=entry.size) throw EpubFailure("pdf_invalid")
                        } else writePng(zip,entry,s,w,check)
                        val length=w.pos()-start
                        w.ascii("\nendstream"); w.end()
                        w.obj(p+3,length.toString())
                        val commands="q\n${matrix.joinToString(" ") { number(it) }} cm\n/Im0 Do\nQ\n"
                        w.obj(p+2,"<< /Length ${commands.length} >>\nstream\n${commands}endstream")
                        progress(i+1,pages.size)
                    }
                    w.finish()
                }
                verify()
                check()
                ParcelFileDescriptor.open(output,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { reader ->
                        if(reader.pageCount!=expected) throw EpubFailure("pdf_invalid")
                        for(i in 0 until expected) {
                            check()
                            reader.openPage(i).use { if(it.width<=0 || it.height<=0) throw EpubFailure("pdf_invalid") }
                        }
                    }
                }
                success=true
                return PreparedBook(output,EpubMetadata.fileStem(title,details.authors))
            }
        } catch(e: EpubFailure) { throw e }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { throw EpubFailure("pdf_invalid") }
        finally { if(!success) output.delete() }
    }
}
