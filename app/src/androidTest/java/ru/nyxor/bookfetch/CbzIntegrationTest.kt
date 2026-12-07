package ru.nyxor.bookfetch

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CbzIntegrationTest {
    private fun page(): ByteArray {
        val bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().also {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
        }.toByteArray() } finally { bitmap.recycle() }
    }

    private fun fixture(entries: List<Pair<String,ByteArray>>): File {
        val root=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        return File.createTempFile("comic-test-",".zip",root).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for((name,bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }
    }

    @Test fun preservesPagesAndAddsComicInfo() {
        val bytes=page()
        val names=listOf("pages/002.png","pages/001.png")
        val original=fixture(names.map { it to bytes })
        var prepared: File?=null
        try {
            assertEquals(2,CbzArchive.validate(original))
            val output=CbzArchive.prepare(original,EpubDetails("Synthetic",listOf("Author")),
                "https://books.yandex.ru/comicbooks/abc","Fallback") {}
            prepared=output.file
            assertEquals(2,CbzArchive.validate(output.file))
            ZipFile(output.file).use { zip ->
                assertEquals(names+listOf("ComicInfo.xml"),zip.entries().asSequence().map { it.name }.toList())
                for(name in names) assertArrayEquals(bytes,zip.getInputStream(zip.getEntry(name)).use { it.readBytes() })
                val root=EpubArchive.xml(zip,"ComicInfo.xml")
                assertEquals("Synthetic",root.getElementsByTagName("Title").item(0).textContent)
                assertEquals("Author",root.getElementsByTagName("Writer").item(0).textContent)
                assertEquals("2",root.getElementsByTagName("PageCount").item(0).textContent)
            }
        } finally { prepared?.delete(); original.delete() }
    }

    private fun jpeg(w: Int,h: Int): ByteArray {
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().also {
            bitmap.eraseColor(android.graphics.Color.RED)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it))
        }.toByteArray() } finally { bitmap.recycle() }
    }

    @Test fun removesOnlyMatchedSmallerPreviewsAndPreservesOriginalBytes() {
        val large=jpeg(80,120)
        val small=jpeg(40,60)
        val entries=listOf(
            "preview/page00000000_preview.jpeg" to small,
            "page00000000.jpeg" to large,
            "page00000001.jpeg" to large, // intentional identical original
            "preview/page00000001_preview.jpeg" to small,
            "preview/page00000002_preview.jpeg" to small, // no original
            "page00000003.jpeg" to large,
            "preview/page00000003_preview.jpeg" to jpeg(40,40), // different aspect
            "page00000004.jpeg" to large,
            "preview/page00000004_preview.jpeg" to large, // not smaller
            "preview/unrelated.jpeg" to small
        )
        val expected=entries.filterNot { it.first in setOf("preview/page00000000_preview.jpeg","preview/page00000001_preview.jpeg") }
        val original=fixture(entries)
        var prepared: File?=null
        try {
            assertEquals(expected.size,CbzArchive.validate(original))
            val output=CbzArchive.prepare(original,EpubDetails("Synthetic"),"","Fallback") {}
            prepared=output.file
            assertEquals(expected.size,CbzArchive.validate(output.file))
            ZipFile(output.file).use { zip ->
                assertEquals(expected.map { it.first }+"ComicInfo.xml",zip.entries().asSequence().map { it.name }.toList())
                for((name,bytes) in expected)
                    assertArrayEquals(bytes,zip.getInputStream(zip.getEntry(name)).use { it.readBytes() })
                assertEquals(expected.size.toString(),EpubArchive.xml(zip,"ComicInfo.xml").getElementsByTagName("PageCount").item(0).textContent)
            }
        } finally { prepared?.delete(); original.delete() }
    }

    @Test fun invalidMatchedPreviewStillFailsValidation() {
        val original=fixture(listOf("page00000000.jpeg" to jpeg(80,120),
            "preview/page00000000_preview.jpeg" to byteArrayOf(1,2,3)))
        try { assertThrows(EpubFailure::class.java) { CbzArchive.validate(original) } }
        finally { original.delete() }
    }

    @Test fun rejectsUnsafeProtectedAndInvalidPages() {
        val image=page()
        val cases=listOf(listOf("../page.png" to image),
            listOf("page.png" to image,"rights.xml" to byteArrayOf(1)),
            listOf("page.png" to byteArrayOf(1,2,3)),
            listOf("ComicInfo.xml" to "<ComicInfo/>".toByteArray()),
            listOf("page.png" to image,"PAGE.PNG" to image))
        for(entries in cases) {
            val file=fixture(entries)
            try { assertThrows(EpubFailure::class.java) { CbzArchive.validate(file) } }
            finally { file.delete() }
        }
    }
}
