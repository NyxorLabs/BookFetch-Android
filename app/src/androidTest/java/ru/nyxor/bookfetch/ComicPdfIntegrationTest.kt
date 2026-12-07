package ru.nyxor.bookfetch

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComicPdfIntegrationTest {
    private fun image(format: Bitmap.CompressFormat, color: Int, w: Int, h: Int): ByteArray {
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(format,95,it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun fixture(entries: List<Pair<String,ByteArray>>): File {
        val root=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        return File.createTempFile("pdf-fixture-",".zip",root).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for((name,bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }
    }

    @Test fun jpegAndPngPreserveOrderAndJpegStream() = runBlocking {
        val jpg=image(Bitmap.CompressFormat.JPEG,Color.RED,32,64)
        val png=image(Bitmap.CompressFormat.PNG,Color.BLUE,64,32)
        val thumb=image(Bitmap.CompressFormat.JPEG,Color.RED,16,32)
        val file=fixture(listOf("page00000000.jpeg" to jpg,"preview/page00000000_preview.jpeg" to thumb,"001.png" to png))
        val expected=File(file.parentFile,file.name+".pdf.part")
        try {
            val steps=mutableListOf<Pair<Int,Int>>()
            val out=ComicPdf.prepare(file,EpubDetails("Тест",listOf("Author")),"Fallback",{}, {done,total -> steps.add(done to total)})
            assertEquals(expected,out.file)
            assertEquals(listOf(0 to 2,1 to 2,2 to 2),steps)
            val bytes=out.file.readBytes()
            assertTrue(bytes.toString(Charsets.ISO_8859_1).contains(jpg.toString(Charsets.ISO_8859_1)))
            assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(thumb.toString(Charsets.ISO_8859_1)))
            ParcelFileDescriptor.open(out.file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { pdf ->
                    assertEquals(2,pdf.pageCount)
                    for(i in 0..1) pdf.openPage(i).use { page ->
                        assertEquals(if(i==0) 32 else 64,page.width)
                        assertEquals(if(i==0) 64 else 32,page.height)
                        val bitmap=Bitmap.createBitmap(page.width,page.height,Bitmap.Config.ARGB_8888)
                        try {
                            page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val pixel=bitmap.getPixel(page.width/2,page.height/2)
                            if(i==0) assertTrue(Color.red(pixel)>220 && Color.blue(pixel)<30)
                            else assertTrue(Color.blue(pixel)>220 && Color.red(pixel)<30)
                        } finally { bitmap.recycle() }
                    }
                }
            }
        } finally { expected.delete(); file.delete() }
        Unit
    }

    @Test fun rejectionAndCancellationNeverLeavePdf() = runBlocking {
        val png=image(Bitmap.CompressFormat.PNG,Color.RED,4,4)
        val protected=fixture(listOf("1.png" to png,"rights.xml" to byteArrayOf(1)))
        val normal=fixture(listOf("1.png" to png))
        @Suppress("DEPRECATION")
        val unsupported=fixture(listOf("1.webp" to image(Bitmap.CompressFormat.WEBP,Color.BLUE,8,8)))
        try {
            try { ComicPdf.prepare(protected,EpubDetails(),"Test",{},{_,_->}); fail("protected archive") }
            catch(e: EpubFailure) { assertEquals("protected",e.code) }
            try { ComicPdf.prepare(normal,EpubDetails(),"Test",{},{done,_->if(done==1) throw CancellationException()}); fail("cancellation") }
            catch(_: CancellationException) {}
            try { ComicPdf.prepare(unsupported,EpubDetails(),"Test",{},{_,_->}); fail("unsupported format") }
            catch(e: EpubFailure) { assertEquals("pdf_unsupported",e.code) }
            assertFalse(File(unsupported.parentFile,unsupported.name+".pdf.part").exists())
            assertFalse(File(protected.parentFile,protected.name+".pdf.part").exists())
            assertFalse(File(normal.parentFile,normal.name+".pdf.part").exists())
        } finally { protected.delete(); normal.delete(); unsupported.delete() }
        Unit
    }
}
