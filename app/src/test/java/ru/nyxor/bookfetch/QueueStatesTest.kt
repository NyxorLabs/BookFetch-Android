package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class QueueStatesTest {
    @Test fun yandexDefaultBookAndComicRetainOnlyRecoverableTransferFailures() {
        val base = DownloadJobEntity("job","yandex","TextBook:fixture","Fixture",
            state=QueueStates.FAILED,createdAt=1,bytesDownloaded=10,exportAuthorized=true)
        val variants = listOf(base,
            base.copy(bookId="ComicBook:fixture",bookKind="ComicBook",comicFormat="cbz"),
            base.copy(bookId="ComicBook:fixture",bookKind="ComicBook",comicFormat="pdf"))
        for (row in variants) {
            for (code in listOf("network","rate","storage_full")) {
                assertTrue(code,QueueStates.canResume(row.copy(errorCode=code)))
            }
            for (code in listOf("books_403","denied","protected","invalid","publication_uncertain")) {
                assertFalse(code,QueueStates.canResume(row.copy(errorCode=code)))
            }
            assertFalse(QueueStates.canResume(row.copy(errorCode="network",bytesDownloaded=0)))
        }
    }

    @Test fun originalEbookMayResumeTransientFailureButNotDenial() {
        val row=DownloadJobEntity("job","fixture","book","Fixture",createdAt=1,
            state=QueueStates.FAILED,bookKind=ru.nyxor.bookfetch.provider.BookKind.TEXT,
            ebookFormat="fb2",bytesDownloaded=10,exportAuthorized=true,errorCode="network")
        assertTrue(QueueStates.canResume(row))
        assertTrue(QueueStates.retainsEbookCache(row,"rate"))
        assertFalse(QueueStates.canResume(row.copy(errorCode="books_403")))
        assertFalse(QueueStates.canResume(row.copy(errorCode="ebook_invalid")))
        assertFalse(QueueStates.canResume(row.copy(ebookFormat=null)))
        assertFalse(QueueStates.canResume(row.copy(bytesDownloaded=0)))
    }

    private fun job(state: String, stage: String? = null) =
        DownloadJobEntity("id", "yandex", "TextBook:book", "Title", state,
            500, 1000, 123, stage, "network", "content://example/book")

    @Test fun cancelIsAllowedExceptWhenSavingOrTerminal() {
        assertTrue(QueueStates.canCancel(job(QueueStates.QUEUED)))
        assertTrue(QueueStates.canCancel(job(QueueStates.RUNNING, "download")))
        assertFalse(QueueStates.canCancel(job(QueueStates.RUNNING, "save")))
        assertFalse(QueueStates.canCancel(job(QueueStates.COMPLETED)))
        assertFalse(QueueStates.canCancel(job(QueueStates.CANCELLING)))
    }
    @Test fun retryAndRemovalAreRestricted() {
        for (state in listOf(QueueStates.FAILED, QueueStates.CANCELED, QueueStates.INTERRUPTED)) {
            assertTrue(QueueStates.canRetry(state))
            assertTrue(QueueStates.canRemove(state))
        }
        assertFalse(QueueStates.canRetry(QueueStates.COMPLETED))
        assertTrue(QueueStates.canRemove(QueueStates.COMPLETED))
        assertFalse(QueueStates.canRemove(QueueStates.RUNNING))
        assertFalse(QueueStates.canRetry(QueueStates.QUEUED))
    }
    @Test fun onlyCompletedJobsWithSavedOutputCanDeleteFiles() {
        assertTrue(QueueStates.canDeleteFile(job(QueueStates.COMPLETED)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.COMPLETED).copy(outputUri = null)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.COMPLETED).copy(outputUri = "")))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.FAILED)))
        assertFalse(QueueStates.canDeleteFile(job(QueueStates.RUNNING)))
    }

    @Test fun pauseAndResumeAreRestrictedToSafeStates() {
        assertTrue(QueueStates.canPause(job(QueueStates.QUEUED)))
        assertTrue(QueueStates.canPause(job(QueueStates.RUNNING, "download")))
        assertFalse(QueueStates.canPause(job(QueueStates.RUNNING, "prepare")))
        for (stage in listOf("audio_cover","audio_metadata","audio_merge","audio_merge_finalize","audio_merge_verify","audio_transcode")) {
            val processing = job(QueueStates.RUNNING,stage).copy(bookId = "AudioBook:book",bookKind="AudioBook")
            assertFalse(QueueStates.canPause(processing))
            assertTrue(QueueStates.canCancel(processing))
            assertEquals(QueueStates.QUEUED,interruptedTransferState(processing,true))
        }
        val separateMp3 = job(QueueStates.RUNNING,"audio_transcode").copy(bookId="AudioBook:book",bookKind="AudioBook",audioContainer="mp3",audioEncoding="vbr4")
        assertTrue(QueueStates.canPause(separateMp3))
        assertFalse(QueueStates.canPause(separateMp3.copy(mergeAudio=true)))
        assertFalse(QueueStates.canPause(job(QueueStates.RUNNING, "save")))
        assertTrue(QueueStates.canResume(QueueStates.PAUSED))
        assertTrue(QueueStates.canResume(QueueStates.INTERRUPTED))
        assertFalse(QueueStates.canResume(QueueStates.PAUSING))
        assertFalse(QueueStates.canResume(QueueStates.COMPLETED))
    }

    @Test fun comicRequestStagesArePausableAndReschedulable() {
        for(stage in listOf("comic_resource","comic_archive_metadata","comic_archive_connect")) {
            val row=job(QueueStates.RUNNING,stage).copy(bookId="ComicBook:book",bookKind="ComicBook")
            assertTrue(QueueStates.canPause(row))
            assertTrue(QueueStates.canCancel(row))
            assertEquals(QueueStates.QUEUED,interruptedTransferState(row,true))
            assertEquals(QueueStates.INTERRUPTED,interruptedTransferState(row,false))
        }
    }

    @Test fun mp3ProfileSnapshotSurvivesRetryAndProcessingFailure() {
        val original = job(QueueStates.FAILED).copy(bookId="AudioBook:book",bookKind="AudioBook",
            mergeAudio=true,audioContainer="mp3",audioEncoding="vbr4")
        val reset = QueueStates.reset(original)
        assertEquals(AudioSaveMode.MP3_BOOK,AudioSaveMode.fromStored(reset.mergeAudio,reset.audioContainer))
        assertEquals(Mp3Encoding.VBR4,Mp3Encoding.fromStored(reset.audioEncoding))
        assertTrue(QueueStates.retainsAudioCache("audio_transcode"))
        assertTrue(QueueStates.retainsAudioCache("audio_transcode_limit"))
    }

    @Test fun retryRetainsM4bOutputChoice() {
        val original = job(QueueStates.FAILED).copy(bookId="AudioBook:book",bookKind="AudioBook",mergeAudio=true,audioContainer="m4b")
        val reset = QueueStates.reset(original)
        assertEquals(AudioSaveMode.M4B,AudioSaveMode.fromStored(reset.mergeAudio,reset.audioContainer))
    }

    @Test fun retryClearsTransferDataButKeepsIdentity() {
        val old = job(QueueStates.FAILED)
        val reset = QueueStates.reset(old)
        assertEquals(old.id, reset.id)
        assertEquals(old.bookId, reset.bookId)
        assertEquals(QueueStates.QUEUED, reset.state)
        assertEquals(0L, reset.bytesDownloaded)
        assertNull(reset.totalBytes)
        assertNull(reset.errorCode)
        assertNull(reset.outputUri)
        assertNull(reset.stage)
    }
}
