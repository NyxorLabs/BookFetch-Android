package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class QueueStatesTest {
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
        for (stage in listOf("audio_cover","audio_metadata","audio_merge","audio_merge_finalize","audio_merge_verify")) {
            val processing = job(QueueStates.RUNNING,stage).copy(bookId = "AudioBook:book")
            assertFalse(QueueStates.canPause(processing))
            assertTrue(QueueStates.canCancel(processing))
            assertEquals(QueueStates.QUEUED,interruptedTransferState(processing,true))
        }
        assertFalse(QueueStates.canPause(job(QueueStates.RUNNING, "save")))
        assertTrue(QueueStates.canResume(QueueStates.PAUSED))
        assertTrue(QueueStates.canResume(QueueStates.INTERRUPTED))
        assertFalse(QueueStates.canResume(QueueStates.PAUSING))
        assertFalse(QueueStates.canResume(QueueStates.COMPLETED))
    }

    @Test fun retryRetainsM4bOutputChoice() {
        val original = job(QueueStates.FAILED).copy(bookId="AudioBook:book",mergeAudio=true,audioContainer="m4b")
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
