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
    @Test fun customAudioGroupsPreserveOrderedBytesAndUniqueNames() = kotlinx.coroutines.runBlocking {
        assumeTrue(Build.VERSION.SDK_INT>=29)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val storage=DownloadStorage(context,SettingsRepository(context))
        val resolver=context.contentResolver
        val dir=File(context.cacheDir,"audio-names-"+UUID.randomUUID()).apply { mkdir() }
        val files=(1..2).map { i->File(dir,"0"+i+".mp3").apply { writeBytes(byteArrayOf(i.toByte())) } }
        val cover=File(dir,"cover.jpg").apply { writeBytes(byteArrayOf(1,2)) }
        val metadata=File(dir,"metadata.json").apply { writeText("{}") }
        val rootName="BookFetch-audio-fixture-"+UUID.randomUUID()
        val snapshot=ExportJobSnapshot(null,ExportRule(custom=true,folders="{author}/A/B/{title}",name="{title}",
            chapterName="{chapter_title}"),mapOf("author" to rootName,"title" to "Книга"))
        val outputs=mutableListOf<SavedEpub>()
        try {
            for(i in 0..1) {
                val id="audio-fixture-"+i
                val result=storage.withExportSnapshot(id,snapshot) {
                    storage.saveAudioFolder(null,listOf("Old","Book"),files,cover,metadata,
                        jobId=id,chapterTitles=listOf("Глава","Глава")) {}
                }
                outputs.add(result)
                val entries=AudioOutput.decode(result.uri,result.bytes)
                assertEquals(4,entries.size)
                val expected=listOf("Глава.mp3","Глава (1).mp3","cover.jpg","metadata.json")
                val expectedPath="Download/"+rootName+"/A/B/Книга"+(if(i==0)"" else " (1)")+"/"
                for((n,entry) in entries.withIndex()) {
                    val uri=Uri.parse(entry.reference)
                    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,
                        android.provider.MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)!!.use {
                        assertTrue(it.moveToFirst())
                        assertEquals(expected[n],it.getString(0))
                        assertEquals(expectedPath,it.getString(1))
                    }
                    val source=(files+listOf(cover,metadata))[n]
                    assertArrayEquals(source.readBytes(),resolver.openInputStream(uri)!!.use { it.readBytes() })
                }
                assertEquals(listOf("01.mp3","02.mp3"),files.map { it.name })
            }
            storage.deleteSavedOutput(outputs.first().uri,outputs.first().bytes)
            val remaining=AudioOutput.decode(outputs.last().uri,outputs.last().bytes)
            assertArrayEquals(byteArrayOf(1),resolver.openInputStream(Uri.parse(remaining.first().reference))!!.use { it.readBytes() })
        } finally {
            for(output in outputs.asReversed()) runCatching { storage.deleteSavedOutput(output.uri,output.bytes) }
            dir.deleteRecursively()
        }
    }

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
