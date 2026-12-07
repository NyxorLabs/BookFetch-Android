package ru.nyxor.bookfetch

import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SingleFileStorageTest {
    @Test fun duplicateMediaStoreBooksKeepExtensionAndOriginalContents() {
        assumeTrue(Build.VERSION.SDK_INT>=29)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val storage=DownloadStorage(context,SettingsRepository(context))
        val resolver=context.contentResolver
        val first=File.createTempFile("storage-first-",".bin",context.cacheDir)
        val second=File.createTempFile("storage-second-",".bin",context.cacheDir)
        val originals=byteArrayOf(1,2,3)
        val copies=byteArrayOf(4,5,6,7)
        first.writeBytes(originals)
        second.writeBytes(copies)
        val created=mutableListOf<Uri>()
        val stem="BookFetch-storage-test-"+UUID.randomUUID()
        try {
            for(ext in listOf("cbz","pdf","epub")) {
                fun save(file: File): Uri {
                    val result=when(ext) {
                        "cbz" -> storage.saveCbz(null,stem,file) {}
                        "pdf" -> storage.savePdf(null,stem,file) {}
                        else -> storage.saveEpub(null,stem,file) {}
                    }
                    return Uri.parse(result.uri).also { created.add(it) }
                }
                val a=save(first)
                val b=save(second)
                assertNotEquals(a,b)
                fun name(uri: Uri): String? =
                    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        assertTrue(it.moveToFirst())
                        it.getString(0)
                    }
                assertEquals("$stem.$ext",name(a))
                assertEquals("$stem (1).$ext",name(b))
                assertArrayEquals(originals,resolver.openInputStream(a)!!.use { it.readBytes() })
                assertArrayEquals(copies,resolver.openInputStream(b)!!.use { it.readBytes() })
            }
        } finally {
            for(uri in created.asReversed()) resolver.delete(uri,null,null)
            first.delete()
            second.delete()
        }
    }
}
