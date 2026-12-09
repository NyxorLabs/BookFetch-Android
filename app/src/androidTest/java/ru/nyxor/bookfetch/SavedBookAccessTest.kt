package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedBookAccessTest {
    @Test fun viewerReceivesOnlyRecordedContentUriAndReadPermission() {
        val uri=Uri.parse("content://media/external/downloads/42")
        val intent=SavedBookAccess.viewIntent(SavedBookMember(uri,"book.epub","application/epub+zip",100))
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertEquals(uri,intent.data)
        assertEquals("application/epub+zip",intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
        assertEquals(uri,intent.clipData!!.getItemAt(0).uri)
    }
    @Test fun originalZipUsesReadOnlyContentIntent() {
        val uri=Uri.parse("content://media/external/downloads/44")
        val intent=SavedBookAccess.viewIntent(SavedBookMember(uri,"book.zip","application/zip",100,originalAudioZip=true))
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertEquals("application/zip",intent.type)
        assertEquals(uri,intent.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
        assertThrows(IllegalArgumentException::class.java) {
            SavedBookAccess.viewIntent(SavedBookMember(uri,"book.mp3","application/zip",100,originalAudioZip=true))
        }
        for (member in listOf(
            SavedBookMember(uri,"book.zip","application/zip",100),
            SavedBookMember(uri,"book.fb2.zip","application/zip",100,originalAudioZip=true),
            SavedBookMember(uri,"book.mp3","audio/mpeg",100,originalAudioZip=true)
        )) {
            assertThrows(IllegalArgumentException::class.java) { SavedBookAccess.viewIntent(member) }
            assertThrows(IllegalArgumentException::class.java) { SavedBookAccess.shareIntent(member) }
        }
    }

    @Test fun pdfUsesReadOnlyContentIntent() {
        val uri=Uri.parse("content://media/external/downloads/43")
        val intent=SavedBookAccess.viewIntent(SavedBookMember(uri,"comic.pdf","application/pdf",100))
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertEquals("application/pdf",intent.type)
        assertEquals(uri,intent.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
    }
    @Suppress("DEPRECATION")
    @Test fun shareChooserGrantsOnlyOneRecordedContentUriForSupportedTypes() {
        val uri=Uri.parse("content://media/external/downloads/42")
        for((name,mime) in listOf(
            "book.epub" to "application/epub+zip",
            "comic.cbz" to "application/vnd.comicbook+zip",
            "comic.pdf" to "application/pdf",
            "chapter.mp3" to "audio/mpeg",
            "book.m4a" to "audio/mp4",
            "book.m4b" to "audio/mp4",
            "book.zip" to "application/zip"
        )) {
            val chooser=SavedBookAccess.shareIntent(SavedBookMember(uri,name,mime,100,originalAudioZip=name=="book.zip"))
            assertEquals(Intent.ACTION_CHOOSER,chooser.action)
            val send=requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_SEND,send.action)
            assertEquals(mime,send.type)
            assertEquals(uri,send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertNull(send.data)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,send.flags)
            assertEquals(1,send.clipData!!.itemCount)
            assertEquals(uri,send.clipData!!.getItemAt(0).uri)
            assertEquals(0,chooser.flags and (Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
            assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(uri,chooser.clipData!!.getItemAt(0).uri)
        }
    }
    @Test fun shareRejectsRawUrisAndUnsupportedTypes() {
        for(member in listOf(
            SavedBookMember(Uri.parse("file:///Download/book.epub"),"book.epub","application/epub+zip",100),
            SavedBookMember(Uri.parse("https://example.org/book.epub"),"book.epub","application/epub+zip",100),
            SavedBookMember(Uri.parse("content://media/external/downloads/42"),"metadata.json","application/json",100)
        )) {
            assertThrows(IllegalArgumentException::class.java) { SavedBookAccess.shareIntent(member) }
        }
    }
    @Test fun rawFileUriCannotBePassedToViewer() {
        assertThrows(IllegalArgumentException::class.java) {
            SavedBookAccess.viewIntent(SavedBookMember(Uri.parse("file:///Download/book.epub"),"book.epub","application/epub+zip",100))
        }
    }
}
