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
    @Test fun pdfUsesReadOnlyContentIntent() {
        val uri=Uri.parse("content://media/external/downloads/43")
        val intent=SavedBookAccess.viewIntent(SavedBookMember(uri,"comic.pdf","application/pdf",100))
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertEquals("application/pdf",intent.type)
        assertEquals(uri,intent.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
    }
    @Test fun rawFileUriCannotBePassedToViewer() {
        assertThrows(IllegalArgumentException::class.java) {
            SavedBookAccess.viewIntent(SavedBookMember(Uri.parse("file:///Download/book.epub"),"book.epub","application/epub+zip",100))
        }
    }
}
