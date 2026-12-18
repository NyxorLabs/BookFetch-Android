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
    @Test fun customSingleFilePathsPreserveBytesAndCollisionSuffix() = kotlinx.coroutines.runBlocking {
        assumeTrue(Build.VERSION.SDK_INT>=29)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val storage=DownloadStorage(context,SettingsRepository(context))
        val resolver=context.contentResolver
        val fixture=File.createTempFile("storage-custom-",".bin",context.cacheDir)
        val bytes=byteArrayOf(11,22,33)
        fixture.writeBytes(bytes)
        val folder="BookFetch-fixture-"+UUID.randomUUID()
        val created=mutableListOf<Uri>()
        try {
            val snapshot=ExportJobSnapshot(null,ExportRule(custom=true,folders="{author}/{series}",name="{title}"),
                mapOf("author" to folder,"series" to "Серия","title" to "Книга"))
            for((index,stem) in listOf("Книга","Книга (1)").withIndex()) {
                val id="fixture-"+index
                val output=storage.withExportSnapshot(id,snapshot) {
                    storage.saveEpub(null,"Legacy name",fixture,id) {}
                }
                val uri=Uri.parse(output.uri)
                created.add(uri)
                resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(stem+".epub",it.getString(0))
                    assertEquals("Download/"+folder+"/Серия/",it.getString(1))
                }
                assertArrayEquals(bytes,resolver.openInputStream(uri)!!.use { it.readBytes() })
            }
            // Same ID outside the scope must not inherit the previous plan.
            val legacy=storage.saveEpub(null,folder+"-legacy",fixture,"fixture-0") {}
            val uri=Uri.parse(legacy.uri)
            created.add(uri)
            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(folder+"-legacy.epub",it.getString(0))
            }
        } finally {
            for(uri in created.asReversed()) resolver.delete(uri,null,null)
            fixture.delete()
        }
    }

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
