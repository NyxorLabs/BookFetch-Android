package ru.nyxor.bookfetch.provider.litres

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nyxor.bookfetch.AudioChapterCache
import ru.nyxor.bookfetch.AudioProfileProcessor
import ru.nyxor.bookfetch.AudioSaveMode
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.Mp3Encoding

class LitresAudioProcessingTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun originalProfilePreservesFilesAndOrder() = runBlocking {
        val files = listOf(temp.newFile("01.mp3"),temp.newFile("02.mp3"))
        files.forEach { it.writeBytes(byteArrayOf(1,2,3)) }
        val processor = AudioProfileProcessor(AudioChapterCache(temp.newFolder("cache")),false)
        val result = processor.process("unused","unused",files,listOf("a","b"),
            AudioSaveMode.CHAPTERS,null,File(temp.root,"merged"),{}, { _,_ -> error("unexpected conversion") })
        assertEquals(files,result.files)
        assertFalse(result.merged)
        assertFalse(result.mergeSkipped)
    }

    @Test fun mp3IsNeverRelabeledAsM4aOrM4b() = runBlocking {
        val source = temp.newFile("01.mp3").apply { writeBytes(byteArrayOf(1,2,3)) }
        val processor = AudioProfileProcessor(AudioChapterCache(temp.newFolder("cache")),false)
        for (mode in listOf(AudioSaveMode.M4A, AudioSaveMode.M4B)) {
            val result = processor.process("unused","unused",listOf(source),listOf("a"),
                mode,null,File(temp.root,"merged"),{}, { _,_ -> error("unexpected conversion") })
            assertEquals(listOf(source),result.files)
            assertFalse(result.merged)
            assertTrue(result.mergeSkipped)
            assertFalse(File(temp.root,"merged").exists())
        }
    }

    @Test fun mp3ProfileRequiresNativeEncoder() {
        val source = temp.newFile("01.mp3").apply { writeBytes(byteArrayOf(1,2,3)) }
        val processor = AudioProfileProcessor(AudioChapterCache(temp.newFolder("cache")),false)
        assertThrows(EpubFailure::class.java) {
            runBlocking {
                processor.process("unused","unused",listOf(source),listOf("a"),
                    AudioSaveMode.MP3_BOOK,Mp3Encoding.VBR4,File(temp.root,"merged"),{}, { _,_ -> })
            }
        }
    }
}
